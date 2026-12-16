#!/usr/bin/env bash
# Verifies the vendored canonical-action-metadata.v7 vector (opaque schema-v7
# `fact.actionMetadata`, #raft-architecture:#79) against its pinned digest.
#
# Provenance: byte-exact copy of github.com/botiverse/slock
#   @ WEB_HEAD : WEB_PATH (and its .sha256 sibling), below.
# Content at a pinned commit is immutable, so the check is fully local — no
# network fetch or cross-repo token. To update the vector: fetch the new Web
# files, vendored-copy both, and bump WEB_HEAD + EXPECTED_SHA256 together.
set -euo pipefail

readonly WEB_REPOSITORY="botiverse/slock"
readonly WEB_HEAD="fbfdbdecd65cfc40c5be1633722e57f0f60f3364"
readonly WEB_PATH="packages/shared/src/canonicalActionMetadata.v7.vector.json"
readonly EXPECTED_SHA256="e33b76c5f563d5eb9e47f093c32e094c47fc1b8089d7d0c503ef045791069714"
readonly VENDORED_PATH="compose/shared/src/androidUnitTest/resources/sync/canonicalActionMetadata.v7.vector.json"
readonly VENDORED_DIGEST_PATH="compose/shared/src/androidUnitTest/resources/sync/canonicalActionMetadata.v7.vector.sha256"

for path in "$VENDORED_PATH" "$VENDORED_DIGEST_PATH"; do
  if [[ ! -f "$path" ]]; then
    echo "Missing vendored canonical-action-metadata.v7 vector file: $path" >&2
    exit 1
  fi
done

if command -v sha256sum >/dev/null 2>&1; then
  actual_sha256="$(sha256sum "$VENDORED_PATH" | awk '{print $1}')"
else
  actual_sha256="$(shasum -a 256 "$VENDORED_PATH" | awk '{print $1}')"
fi

if [[ "$actual_sha256" != "$EXPECTED_SHA256" ]]; then
  echo "Vendored canonical-action-metadata.v7 vector drifted from ${WEB_REPOSITORY}@${WEB_HEAD}:${WEB_PATH}" >&2
  echo "expected $EXPECTED_SHA256, got $actual_sha256" >&2
  exit 1
fi

web_digest="$(awk '{print $1}' "$VENDORED_DIGEST_PATH")"
if [[ "$web_digest" != "$EXPECTED_SHA256" ]]; then
  echo "Vendored ${VENDORED_DIGEST_PATH} ($web_digest) disagrees with EXPECTED_SHA256 ($EXPECTED_SHA256)" >&2
  exit 1
fi

echo "canonical-action-metadata.v7 vector verified: $EXPECTED_SHA256"
