#!/usr/bin/env bash
# Verifies the vendored stickerText.v1 vector and bundled canonical sticker pack
# assets (raft.otters@1 WebPs, manifest.json, published.json; #proj-mobile:#702)
# against their pinned digests from botiverse/slock.
#
# Provenance: byte-exact copies of github.com/botiverse/slock
#   @ WEB_HEAD : packages/shared/src/stickerText.v1.vector.json (+ .sha256)
#   and packages/shared/stickers/{published.json,packs/raft.otters/1/*}.
# Content at a pinned commit is immutable, so the check is fully local — no
# network fetch or cross-repo token. To update: vendor the updated files from
# botiverse/slock and bump WEB_HEAD + EXPECTED_VECTOR_SHA256 together.
set -euo pipefail

readonly WEB_REPOSITORY="botiverse/slock"
readonly WEB_HEAD="f25afd079392ac32ee6135e415d236d96676a2c0"
readonly WEB_VECTOR_PATH="packages/shared/src/stickerText.v1.vector.json"
readonly EXPECTED_VECTOR_SHA256="f1fd14826d93a087697f77db8a0380338f72be472668aeca319e108845e861bb"
readonly VENDORED_VECTOR_PATH="compose/shared/src/androidUnitTest/resources/stickers/stickerText.v1.vector.json"
readonly VENDORED_VECTOR_DIGEST_PATH="compose/shared/src/androidUnitTest/resources/stickers/stickerText.v1.vector.sha256"
readonly BUNDLED_STICKERS_DIR="compose/shared-data/src/commonMain/composeResources/files/stickers"

sha256_file() {
  if command -v sha256sum >/dev/null 2>&1; then
    sha256sum "$1" | awk '{print $1}'
  else
    shasum -a 256 "$1" | awk '{print $1}'
  fi
}

for path in "$VENDORED_VECTOR_PATH" "$VENDORED_VECTOR_DIGEST_PATH" "$BUNDLED_STICKERS_DIR/published.json"; do
  if [[ ! -f "$path" ]]; then
    echo "Missing vendored sticker contract file: $path" >&2
    exit 1
  fi
done

actual_vector_sha256="$(sha256_file "$VENDORED_VECTOR_PATH")"
if [[ "$actual_vector_sha256" != "$EXPECTED_VECTOR_SHA256" ]]; then
  echo "Vendored stickerText.v1 vector drifted from ${WEB_REPOSITORY}@${WEB_HEAD}:${WEB_VECTOR_PATH}" >&2
  echo "expected $EXPECTED_VECTOR_SHA256, got $actual_vector_sha256" >&2
  exit 1
fi

vector_digest="$(awk '{print $1}' "$VENDORED_VECTOR_DIGEST_PATH")"
if [[ "$vector_digest" != "$EXPECTED_VECTOR_SHA256" ]]; then
  echo "Vendored ${VENDORED_VECTOR_DIGEST_PATH} ($vector_digest) disagrees with EXPECTED_VECTOR_SHA256 ($EXPECTED_VECTOR_SHA256)" >&2
  exit 1
fi

python3 - "$BUNDLED_STICKERS_DIR" <<'PY'
import hashlib, json, os, sys

root = sys.argv[1]
published = json.load(open(os.path.join(root, "published.json"), encoding="utf-8"))
if not published:
    sys.exit("published.json is empty")

checked_files = 0
for entry in published:
    pack_id = entry["packId"]
    version = entry["version"]
    manifest_path = os.path.join(root, "packs", pack_id, str(version), "manifest.json")
    if not os.path.isfile(manifest_path):
        sys.exit(f"Missing bundled manifest: {manifest_path}")
    manifest = json.load(open(manifest_path, encoding="utf-8"))
    if manifest["packId"] != pack_id or manifest["version"] != version:
        sys.exit(f"Manifest identity mismatch in {manifest_path}")
    pub_by_id = {item["id"]: item["sha256"] for item in entry["items"]}
    man_items = manifest["items"]
    if len(pub_by_id) != len(man_items):
        sys.exit(f"Item count mismatch between published.json and {manifest_path}")
    for item in man_items:
        item_id = item["id"]
        if item_id not in pub_by_id or pub_by_id[item_id] != item["sha256"]:
            sys.exit(f"Digest mismatch between published.json and manifest.json for {pack_id}@{version}/{item_id}")
        webp_path = os.path.join(root, item["file"])
        if not os.path.isfile(webp_path):
            sys.exit(f"Missing canonical WebP file: {webp_path}")
        raw = open(webp_path, "rb").read()
        if len(raw) != item["bytes"]:
            sys.exit(f"Byte length mismatch for {webp_path}: expected {item['bytes']}, got {len(raw)}")
        digest = hashlib.sha256(raw).hexdigest()
        if digest != item["sha256"]:
            sys.exit(f"SHA-256 mismatch for {webp_path}: expected {item['sha256']}, got {digest}")
        checked_files += 1

print(f"sticker pack v1 verified: {len(published)} pack(s), {checked_files} canonical WebP(s)")
PY

echo "stickerText.v1 vector verified: $EXPECTED_VECTOR_SHA256"
