import { test } from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import { secretMaskValues } from "./secure_evidence.mjs";
import { encodeSecretMask, mergeSecretMasks } from "./secret_input_mask.mjs";

test("the gate blocks every mask key and digest the run handed out, from env and $RUNNER_TEMP", () => {
  const tmp = fs.mkdtempSync(path.join(os.tmpdir(), "qa-mask-"));
  try {
    const saved = encodeSecretMask(["first-secret-value"]);
    const agent = mergeSecretMasks([encodeSecretMask(["second-secret"]), saved]);
    fs.writeFileSync(path.join(tmp, "qa-secret-mask.json"), saved);
    fs.writeFileSync(path.join(tmp, "qa-secret-mask-agent.json"), agent);
    const release = encodeSecretMask(["release-lane-secret"]);
    fs.writeFileSync(path.join(tmp, "qa-secret-mask-release.json"), release);
    const values = secretMaskValues({ RUNNER_TEMP: tmp, QA_SECRET_MASK: encodeSecretMask(["third-secret"]) });
    const expected = new Set();
    for (const text of [saved, agent, release]) {
      for (const m of [JSON.parse(text)].flat()) { expected.add(m.key); for (const e of m.entries) expected.add(e.mac); }
    }
    for (const v of expected) assert.ok(values.includes(v));
    assert.ok(!values.includes("first-secret-value"));
  } finally { fs.rmSync(tmp, { recursive: true, force: true }); }
});

test("missing or malformed masks add nothing", () => {
  assert.deepEqual(secretMaskValues({}), []);
  assert.deepEqual(secretMaskValues({ QA_SECRET_MASK: "not json", RUNNER_TEMP: path.join(os.tmpdir(), "does-not-exist-qa") }), []);
});

