#!/usr/bin/env bash
# Verifies the vendored task-created-from-message.v1 vector (the created-from-message thread
# notice, `actionMetadata.kind: "task-created-from-message"`) against its pinned digest.
#
# Provenance: byte-exact copy of github.com/botiverse/slock
#   @ WEB_HEAD : WEB_PATH (and its .sha256 sibling), below.
set -euo pipefail

readonly WEB_REPOSITORY="botiverse/slock"
readonly WEB_HEAD="75955ca1312a8dbf6eca2c90da3844593ca0c25a"
readonly WEB_PATH="packages/shared/src/taskCreatedFromMessageNotice.v1.vector.json"
readonly EXPECTED_SHA256="c5ecfe51c3fcc36087a4aff3a0ac810e715f176542ab0d76a5bdafa3f2acc882"
readonly VENDORED_PATH="compose/shared/src/androidUnitTest/resources/taskcreatedfrommessagenotice/taskCreatedFromMessageNotice.v1.vector.json"
readonly VENDORED_DIGEST_PATH="compose/shared/src/androidUnitTest/resources/taskcreatedfrommessagenotice/taskCreatedFromMessageNotice.v1.vector.sha256"

for path in "$VENDORED_PATH" "$VENDORED_DIGEST_PATH"; do
  if [[ ! -f "$path" ]]; then
    echo "Missing vendored task-created-from-message.v1 vector file: $path" >&2
    exit 1
  fi
done

if command -v sha256sum >/dev/null 2>&1; then
  actual_sha256="$(sha256sum "$VENDORED_PATH" | awk '{print $1}')"
else
  actual_sha256="$(shasum -a 256 "$VENDORED_PATH" | awk '{print $1}')"
fi

if [[ "$actual_sha256" != "$EXPECTED_SHA256" ]]; then
  echo "Vendored task-created-from-message.v1 vector drifted from ${WEB_REPOSITORY}@${WEB_HEAD}:${WEB_PATH}" >&2
  echo "expected $EXPECTED_SHA256, got $actual_sha256" >&2
  exit 1
fi

web_digest="$(awk '{print $1}' "$VENDORED_DIGEST_PATH")"
if [[ "$web_digest" != "$EXPECTED_SHA256" ]]; then
  echo "Vendored ${VENDORED_DIGEST_PATH} ($web_digest) disagrees with EXPECTED_SHA256 ($EXPECTED_SHA256)" >&2
  exit 1
fi

echo "task-created-from-message.v1 vector verified: $EXPECTED_SHA256"
