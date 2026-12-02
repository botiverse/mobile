import { test } from "node:test";
import assert from "node:assert/strict";
import { secretLocation } from "./secure_evidence.mjs";

const SECRET = "FAKE-pw-7Qz";

test("a secret in a JSON Lines record is located by line, kind and key, never by its value", () => {
  const lines = [
    JSON.stringify({ seq: 1, kind: "request", text: "nothing here" }),
    JSON.stringify({ seq: 2, kind: "reply", text: `the screen shows ${SECRET} in a message` }),
  ].join("\n");
  const where = secretLocation("qa-evidence/session.jsonl", Buffer.from(lines), [SECRET]);
  assert.equal(where, " (line 2, kind reply, field text)");
  assert.ok(!where.includes(SECRET));
});

test("record fields that are not plain identifiers are not echoed", () => {
  const line = JSON.stringify({ [`k${SECRET}`]: SECRET, kind: `x ${SECRET}` });
  const where = secretLocation("a.jsonl", Buffer.from(line), [SECRET]);
  assert.equal(where, " (line 1, kind ?, field ?)");
});

test("other files and unparsable lines say no more than the file name already does", () => {
  assert.equal(secretLocation("verdict.json", Buffer.from(SECRET), [SECRET]), "");
  assert.equal(secretLocation("s.jsonl", Buffer.from(`{broken ${SECRET}`), [SECRET]), " (line 1)");
});
