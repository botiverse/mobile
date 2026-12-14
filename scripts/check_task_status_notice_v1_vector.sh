#!/usr/bin/env bash
# Verifies the vendored task-status.v1 vector (the task status line notice,
# `actionMetadata.kind: "task-status"`) against its pinned digest.
#
# Provenance: byte-exact copy of github.com/botiverse/slock
#   @ WEB_HEAD : WEB_PATH (and its .sha256 sibling), below.
# Content at a pinned commit is immutable, so the check is fully local — no
# network fetch or cross-repo token. To update the vector: fetch the new Web
# files, vendored-copy both, and bump WEB_HEAD + EXPECTED_SHA256 together.
set -euo pipefail

readonly WEB_REPOSITORY="botiverse/slock"
readonly WEB_HEAD="2916eba4febd3744338e6f193afcf6c6636b3603"
readonly WEB_PATH="packages/shared/src/taskStatusNotice.v1.vector.json"
readonly EXPECTED_SHA256="7ec69f24c685ec0501dd576ace76f23f28a65cb0ceffd006855ff4c0a72f8af3"
readonly VENDORED_PATH="compose/shared/src/androidUnitTest/resources/taskstatusnotice/taskStatusNotice.v1.vector.json"
readonly VENDORED_DIGEST_PATH="compose/shared/src/androidUnitTest/resources/taskstatusnotice/taskStatusNotice.v1.vector.sha256"

for path in "$VENDORED_PATH" "$VENDORED_DIGEST_PATH"; do
  if [[ ! -f "$path" ]]; then
    echo "Missing vendored task-status.v1 vector file: $path" >&2
    exit 1
  fi
done

if command -v sha256sum >/dev/null 2>&1; then
  actual_sha256="$(sha256sum "$VENDORED_PATH" | awk '{print $1}')"
else
  actual_sha256="$(shasum -a 256 "$VENDORED_PATH" | awk '{print $1}')"
fi

if [[ "$actual_sha256" != "$EXPECTED_SHA256" ]]; then
  echo "Vendored task-status.v1 vector drifted from ${WEB_REPOSITORY}@${WEB_HEAD}:${WEB_PATH}" >&2
  echo "expected $EXPECTED_SHA256, got $actual_sha256" >&2
  exit 1
fi

# The Web side pins the same digest in its own .sha256 file; both copies must agree.
web_digest="$(awk '{print $1}' "$VENDORED_DIGEST_PATH")"
if [[ "$web_digest" != "$EXPECTED_SHA256" ]]; then
  echo "Vendored ${VENDORED_DIGEST_PATH} ($web_digest) disagrees with EXPECTED_SHA256 ($EXPECTED_SHA256)" >&2
  exit 1
fi

echo "task-status.v1 vector verified: $EXPECTED_SHA256"
