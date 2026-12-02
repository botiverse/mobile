#!/usr/bin/env node
// Secret-input masking for the acceptance agent's recorder (session.jsonl, steps.jsonl and the
// model transcript in it). The evidence gate (secure_evidence.mjs) stays as defence in depth; this
// keeps a typed secret out of the record in the first place.
//
// The agent runs without the QA credentials (the workflow strips them with `env -u`), so a plain
// "does the text contain the password" check inside the agent has nothing to compare against. The
// step that still holds them hands the agent a keyed digest instead (QA_SECRET_MASK, built by
// `node scripts/qa/secret_input_mask.mjs env`): a random per-run HMAC key plus, per secret, its
// length and HMAC. The agent can then recognise a secret in any text without ever holding it.
//
// Masked text reads "[redacted:secret-input len=<class>]": a fixed placeholder plus a coarse length
// class, never the value or its exact length.
//
// A text action is masked when its target field is a password field, or its value contains a known
// secret (plain values still in the environment, or the digests).
import { createHmac, randomBytes } from "node:crypto";
import fs from "node:fs";
import { pathToFileURL } from "node:url";

export const MASK_ENV = "QA_SECRET_MASK";
export const PLACEHOLDER = "[redacted:secret-input]";
// The secrets the evidence gate and login_phase.mjs know (same names, same 4-character minimum).
export const SECRET_ENV_NAMES = ["QA_TEST_PASSWORD", "QA_TEST_EMAIL", "QA_LOGIN_ACCEPTANCE_PASSWORD", "QA_LOGIN_ACCEPTANCE_EMAIL", "QA_LOGIN_PASSWORD", "QA_LOGIN_EMAIL"];
const MIN_SECRET = 4;

export function lengthClass(n) {
  return n < 8 ? "1-7" : n < 16 ? "8-15" : n < 32 ? "16-31" : "32+";
}

export function placeholder(length) {
  return `[redacted:secret-input len=${lengthClass(length)}]`;
}

export const plainSecrets = (env = process.env) =>
  [...new Set(SECRET_ENV_NAMES.map((k) => env[k]).filter((v) => typeof v === "string" && v.length >= MIN_SECRET))];

const mac = (key, value) => createHmac("sha256", key).update(value, "utf8").digest("hex");

// The QA_SECRET_MASK value for these secrets: a fresh random key per call, so the digests of one
// run say nothing about another run's.
export function encodeSecretMask(secrets) {
  const key = randomBytes(32);
  const entries = [...new Set(secrets.filter((v) => typeof v === "string" && v.length >= MIN_SECRET))]
    .map((v) => ({ len: v.length, mac: mac(key, v) }));
  return JSON.stringify({ v: 1, key: key.toString("base64"), entries });
}

// One mask, or a JSON array of masks (merged from several steps, each with its own key), as
// [{ key, len, mac }]. Anything malformed is skipped.
export function decodeSecretMask(text) {
  if (!text) return [];
  let parsed;
  try { parsed = JSON.parse(text); } catch { return []; }
  return (Array.isArray(parsed) ? parsed : [parsed]).flatMap((m) => {
    if (m?.v !== 1 || typeof m.key !== "string" || !Array.isArray(m.entries)) return [];
    const key = Buffer.from(m.key, "base64");
    if (key.length < 16) return [];
    return m.entries.filter((e) => Number.isInteger(e?.len) && e.len >= MIN_SECRET && /^[0-9a-f]{64}$/.test(e?.mac))
      .map((e) => ({ key, len: e.len, mac: e.mac }));
  });
}

// Several QA_SECRET_MASK values as one.
export function mergeSecretMasks(texts) {
  const masks = texts.flatMap((t) => {
    try { const p = JSON.parse(t); return Array.isArray(p) ? p : [p]; } catch { return []; }
  }).filter((m) => m?.v === 1 && Array.isArray(m.entries) && m.entries.length);
  return JSON.stringify(masks);
}

// matcher.find(text) -> [[start, end], ...] (merged, sorted); matcher.mask(text) -> masked text;
// matcher.matches(text) -> boolean. Plain secrets come from env; digests from env.QA_SECRET_MASK.
export function createSecretMatcher(env = process.env) {
  const plain = plainSecrets(env);
  const byLength = new Map();
  for (const e of decodeSecretMask(env[MASK_ENV])) {
    if (!byLength.has(e.len)) byLength.set(e.len, []);
    byLength.get(e.len).push(e);
  }
  const lengths = [...byLength.keys()].sort((a, b) => b - a);

  function find(text) {
    const s = String(text ?? "");
    const spans = [];
    for (const v of plain) for (let i = s.indexOf(v); i >= 0; i = s.indexOf(v, i + 1)) spans.push([i, i + v.length]);
    if (lengths.length) {
      // Secrets are printable ASCII without spaces (login_phase.mjs refuses anything else), so only
      // whitespace-free runs at least as long as a secret can hold one.
      for (const run of s.matchAll(/\S+/g)) {
        const token = run[0];
        for (const len of lengths) {
          if (token.length < len) continue;
          for (let i = 0; i + len <= token.length; i++) {
            const window = token.slice(i, i + len);
            if (byLength.get(len).some((e) => mac(e.key, window) === e.mac)) spans.push([run.index + i, run.index + i + len]);
          }
        }
      }
    }
    spans.sort((a, b) => a[0] - b[0] || b[1] - a[1]);
    const merged = [];
    for (const span of spans) {
      const last = merged[merged.length - 1];
      if (last && span[0] <= last[1]) last[1] = Math.max(last[1], span[1]);
      else merged.push([...span]);
    }
    return merged;
  }

  function mask(text) {
    const s = String(text ?? "");
    const spans = find(s);
    if (!spans.length) return s;
    let out = "", at = 0;
    for (const [a, b] of spans) { out += s.slice(at, a) + placeholder(b - a); at = b; }
    return out + s.slice(at);
  }

  return { find, mask, matches: (text) => find(text).length > 0, active: plain.length > 0 || lengths.length > 0 };
}

// Masks every string inside a JSON-like value (keys included), for records built before they are
// serialised: a secret holding a quote or backslash would otherwise be escaped by JSON.stringify
// and slip past a match on the serialised line.
export function maskDeep(value, matcher) {
  if (typeof value === "string") return matcher.mask(value);
  if (Array.isArray(value)) return value.map((v) => maskDeep(v, matcher));
  if (value && typeof value === "object") {
    return Object.fromEntries(Object.entries(value).map(([k, v]) => [matcher.mask(k), maskDeep(v, matcher)]));
  }
  return value;
}

// Whether a text action's value must not be recorded: its target is a password field, or the value
// holds a known secret.
export function isSecretInput(action, { passwordField = false, matcher } = {}) {
  if (action?.action !== "text") return false;
  const value = String(action.value ?? "");
  if (!value) return false;
  return passwordField === true || Boolean(matcher?.matches(value));
}

// The action as it may be recorded: a secret input's value becomes the placeholder.
export function maskTextAction(action, opts = {}) {
  if (!isSecretInput(action, opts)) return action;
  return { ...action, value: placeholder(String(action.value).length) };
}

// The model's raw reply as it may be recorded: when its action is a secret input, the value is
// replaced wherever it appears (raw or JSON-escaped), then known secrets are masked as anywhere else.
export function maskReply(reply, action, opts = {}) {
  let out = String(reply ?? "");
  if (isSecretInput(action, opts)) {
    const value = String(action.value);
    const escaped = JSON.stringify(value).slice(1, -1);
    for (const form of new Set([escaped, value])) out = out.split(form).join(placeholder(value.length));
  }
  return opts.matcher ? opts.matcher.mask(out) : out;
}

// A focused password field in a uiautomator node list (parseUiNodes / the agent's uiNodes) or an
// iOS describe tree (secure text field roles). Without focus information on iOS, any secure field
// on screen counts: the agent types into whatever has focus.
export function focusedPasswordField(nodes) {
  const list = Array.isArray(nodes) ? nodes : [];
  const secure = (n) => n?.password === true || /secure/i.test(String(n?.role ?? n?.type ?? ""));
  const focused = list.filter((n) => n?.focused === true);
  return focused.length ? focused.some(secure) : list.some(secure);
}

if (import.meta.url === pathToFileURL(process.argv[1] || "").href) {
  // `node scripts/qa/secret_input_mask.mjs env [--merge <file>]`: prints the QA_SECRET_MASK value
  // for the secrets in this environment, merged with a mask saved earlier by a step that held other
  // secrets (a missing file adds nothing). Digests only; capture it with $(...).
  const argv = process.argv.slice(2);
  if (argv[0] !== "env") { console.error("usage: secret_input_mask.mjs env [--merge <file>]"); process.exit(64); }
  const i = argv.indexOf("--merge");
  let saved = "";
  if (i >= 0) { try { saved = fs.readFileSync(argv[i + 1], "utf8"); } catch {} }
  process.stdout.write(mergeSecretMasks([encodeSecretMask(plainSecrets(process.env)), saved]));
}
