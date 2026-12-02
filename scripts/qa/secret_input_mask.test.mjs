import { test } from "node:test";
import assert from "node:assert/strict";
import { spawnSync } from "node:child_process";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import {
  createSecretMatcher, decodeSecretMask, encodeSecretMask, focusedPasswordField, isSecretInput, lengthClass,
  maskDeep, maskReply, maskTextAction, mergeSecretMasks, placeholder,
} from "./secret_input_mask.mjs";

const here = path.dirname(new URL(import.meta.url).pathname);
const PASSWORD = "FAKE-pw-7Qz";
const EMAIL = "fake.qa@example.test";

test("the placeholder is fixed and carries only a coarse length class", () => {
  assert.equal(placeholder(PASSWORD.length), "[redacted:secret-input len=8-15]");
  assert.deepEqual([4, 7, 8, 15, 16, 31, 32, 99].map(lengthClass), ["1-7", "1-7", "8-15", "8-15", "16-31", "16-31", "32+", "32+"]);
});

test("a digest-only mask recognises the secret without holding it", () => {
  const mask = encodeSecretMask([PASSWORD, EMAIL]);
  assert.ok(!mask.includes(PASSWORD) && !mask.includes(EMAIL));
  const m = createSecretMatcher({ QA_SECRET_MASK: mask });
  assert.equal(m.active, true);
  assert.equal(m.matches(`typed ${PASSWORD} here`), true);
  assert.equal(m.matches("FAKE-pw-7Qy"), false);
  assert.equal(m.mask(`pw=${PASSWORD}; user ${EMAIL}.`), "pw=[redacted:secret-input len=8-15]; user [redacted:secret-input len=16-31].");
  // A fresh key each time: the same secret never yields the same digest twice.
  assert.notEqual(JSON.parse(encodeSecretMask([PASSWORD])).entries[0].mac, JSON.parse(encodeSecretMask([PASSWORD])).entries[0].mac);
});

test("plain secrets still in the environment are matched as the gate knows them", () => {
  const m = createSecretMatcher({ QA_TEST_PASSWORD: PASSWORD, QA_LOGIN_ACCEPTANCE_PASSWORD: "abc" });
  assert.equal(m.mask(`${PASSWORD}${PASSWORD}`), "[redacted:secret-input len=16-31]");
  assert.equal(m.matches("abc"), false, "below the gate's 4-character minimum");
  assert.equal(createSecretMatcher({}).active, false);
});

test("malformed or merged masks: bad parts are skipped, every good part counts", () => {
  assert.deepEqual(decodeSecretMask("{"), []);
  assert.deepEqual(decodeSecretMask(JSON.stringify({ v: 1, key: "", entries: [{ len: 11, mac: "0".repeat(64) }] })), []);
  const merged = mergeSecretMasks([encodeSecretMask([PASSWORD]), "", "not json", encodeSecretMask([EMAIL]), encodeSecretMask([])]);
  const m = createSecretMatcher({ QA_SECRET_MASK: merged });
  assert.equal(m.matches(PASSWORD) && m.matches(EMAIL), true);
  assert.equal(JSON.parse(merged).length, 2);
});

test("a text action into a password field, or carrying a secret, is recorded with the placeholder", () => {
  const matcher = createSecretMatcher({ QA_SECRET_MASK: encodeSecretMask([PASSWORD]) });
  const typed = { action: "text", value: "hunter22" };
  assert.deepEqual(maskTextAction(typed, { passwordField: true, matcher }), { action: "text", value: "[redacted:secret-input len=8-15]" });
  assert.deepEqual(maskTextAction(typed, { passwordField: false, matcher }), typed);
  assert.equal(isSecretInput({ action: "text", value: `x${PASSWORD}` }, { matcher }), true);
  assert.equal(isSecretInput({ action: "tap_text", text: PASSWORD }, { passwordField: true, matcher }), false, "only text actions type");
  // The model's own JSON echoes the value, escaped or not; prose around it keeps its secrets masked too.
  const value = 'pa"ss\\wd';
  const reply = `I will type it now ${PASSWORD} ${JSON.stringify({ action: "text", value })}`;
  const out = maskReply(reply, { action: "text", value }, { passwordField: true, matcher });
  assert.ok(!out.includes(PASSWORD) && !out.includes(JSON.stringify(value).slice(1, -1)));
  assert.match(out, /"value":"\[redacted:secret-input len=8-15\]"/);
});

test("maskDeep masks keys and nested strings before serialisation", () => {
  const matcher = createSecretMatcher({ QA_SECRET_MASK: encodeSecretMask([PASSWORD]) });
  const line = JSON.stringify(maskDeep({ kind: "x", [PASSWORD]: [{ a: `"${PASSWORD}"` }], n: 3 }, matcher));
  assert.ok(!line.includes(PASSWORD));
  assert.equal(JSON.parse(line).n, 3);
});

test("a focused password field is detected on Android and iOS trees", () => {
  assert.equal(focusedPasswordField([{ focused: true, password: true }, { focused: false }]), true);
  assert.equal(focusedPasswordField([{ focused: true, password: false }, { password: true }]), false);
  assert.equal(focusedPasswordField([{ role: "SecureTextField" }]), true, "no focus info: any secure field counts");
  assert.equal(focusedPasswordField([{ role: "TextField" }]), false);
});

test("the CLI prints digests only and merges a saved mask", () => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), "mask-"));
  try {
    const saved = path.join(dir, "mask.json");
    fs.writeFileSync(saved, encodeSecretMask([EMAIL]));
    const r = spawnSync(process.execPath, [path.join(here, "secret_input_mask.mjs"), "env", "--merge", saved], {
      env: { PATH: process.env.PATH, QA_TEST_PASSWORD: PASSWORD }, encoding: "utf8",
    });
    assert.equal(r.status, 0, r.stderr);
    assert.ok(!r.stdout.includes(PASSWORD));
    const m = createSecretMatcher({ QA_SECRET_MASK: r.stdout });
    assert.equal(m.matches(PASSWORD) && m.matches(EMAIL), true);
    const missing = spawnSync(process.execPath, [path.join(here, "secret_input_mask.mjs"), "env", "--merge", path.join(dir, "none")], { env: { PATH: process.env.PATH }, encoding: "utf8" });
    assert.equal(missing.stdout, "[]");
  } finally {
    fs.rmSync(dir, { recursive: true, force: true });
  }
});
