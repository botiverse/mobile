#!/usr/bin/env bash
# Verifies the vendored channel-rename.v1 vector (the channel rename line notice,
# `actionMetadata.kind: "channel-rename"`) against its pinned digest.
#
# Provenance: byte-exact copy of github.com/botiverse/slock
#   @ WEB_HEAD : WEB_PATH (and its .sha256 sibling), below.
set -euo pipefail

readonly WEB_REPOSITORY="botiverse/slock"
readonly WEB_HEAD="55fa41ded707a030a887ed55dc0cea05a7ae95bc"
readonly WEB_PATH="packages/shared/src/channelRenameNotice.v1.vector.json"
readonly EXPECTED_SHA256="dc769e6ca6b7e361b4ff045b690296de0a9ee1c3992a254ad954098d90610031"
readonly VENDORED_PATH="compose/shared/src/androidUnitTest/resources/channelrenamenotice/channelRenameNotice.v1.vector.json"
readonly VENDORED_DIGEST_PATH="compose/shared/src/androidUnitTest/resources/channelrenamenotice/channelRenameNotice.v1.vector.sha256"

for path in "$VENDORED_PATH" "$VENDORED_DIGEST_PATH"; do
  if [[ ! -f "$path" ]]; then
    echo "Missing vendored channel-rename.v1 vector file: $path" >&2
    exit 1
  fi
done

if command -v sha256sum >/dev/null 2>&1; then
  actual_sha256="$(sha256sum "$VENDORED_PATH" | awk '{print $1}')"
else
  actual_sha256="$(shasum -a 256 "$VENDORED_PATH" | awk '{print $1}')"
fi

if [[ "$actual_sha256" != "$EXPECTED_SHA256" ]]; then
  echo "Vendored channel-rename.v1 vector drifted from ${WEB_REPOSITORY}@${WEB_HEAD}:${WEB_PATH}" >&2
  echo "expected $EXPECTED_SHA256, got $actual_sha256" >&2
  exit 1
fi

web_digest="$(awk '{print $1}' "$VENDORED_DIGEST_PATH")"
if [[ "$web_digest" != "$EXPECTED_SHA256" ]]; then
  echo "Vendored ${VENDORED_DIGEST_PATH} ($web_digest) disagrees with EXPECTED_SHA256 ($EXPECTED_SHA256)" >&2
  exit 1
fi

echo "channel-rename.v1 vector verified: $EXPECTED_SHA256"
