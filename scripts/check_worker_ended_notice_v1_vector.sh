#!/usr/bin/env bash
# Verifies the vendored worker-ended.v1 vector (a Worker's ended / undelegated record,
# `actionMetadata.kind: "worker-ended"`) against its pinned digest.
#
# Provenance: byte-exact copy of github.com/botiverse/slock
#   @ WEB_HEAD : WEB_PATH (and its .sha256 sibling), below.
set -euo pipefail

readonly WEB_REPOSITORY="botiverse/slock"
readonly WEB_HEAD="d4a7b9eb937cf08cd054520943538db2a3ae9796"
readonly WEB_PATH="packages/shared/src/workerEndedNotice.v1.vector.json"
readonly EXPECTED_SHA256="38a3ac6ff290e08f09d13b4aef92d379844740e35d48843fa3f362eca81e2255"
readonly VENDORED_PATH="compose/shared/src/androidUnitTest/resources/workerendednotice/workerEndedNotice.v1.vector.json"
readonly VENDORED_DIGEST_PATH="compose/shared/src/androidUnitTest/resources/workerendednotice/workerEndedNotice.v1.vector.sha256"

for path in "$VENDORED_PATH" "$VENDORED_DIGEST_PATH"; do
  if [[ ! -f "$path" ]]; then
    echo "Missing vendored worker-ended.v1 vector file: $path" >&2
    exit 1
  fi
done

if command -v sha256sum >/dev/null 2>&1; then
  actual_sha256="$(sha256sum "$VENDORED_PATH" | awk '{print $1}')"
else
  actual_sha256="$(shasum -a 256 "$VENDORED_PATH" | awk '{print $1}')"
fi

if [[ "$actual_sha256" != "$EXPECTED_SHA256" ]]; then
  echo "Vendored worker-ended.v1 vector drifted from ${WEB_REPOSITORY}@${WEB_HEAD}:${WEB_PATH}" >&2
  echo "expected $EXPECTED_SHA256, got $actual_sha256" >&2
  exit 1
fi

web_digest="$(awk '{print $1}' "$VENDORED_DIGEST_PATH")"
if [[ "$web_digest" != "$EXPECTED_SHA256" ]]; then
  echo "Vendored ${VENDORED_DIGEST_PATH} ($web_digest) disagrees with EXPECTED_SHA256 ($EXPECTED_SHA256)" >&2
  exit 1
fi

echo "worker-ended.v1 vector verified: $actual_sha256"
