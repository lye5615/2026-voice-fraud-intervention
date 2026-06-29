#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
ASSETS_DIR="$ROOT_DIR/app/src/main/assets"
TARGET_DIR="$ASSETS_DIR/model-ko"
MODEL_NAME="vosk-model-small-ko-0.22"
MODEL_URL="https://alphacephei.com/vosk/models/${MODEL_NAME}.zip"
TMP_DIR="$(mktemp -d)"
trap 'rm -rf "$TMP_DIR"' EXIT

if [[ -f "$TARGET_DIR/conf/model.conf" ]]; then
  echo "Vosk Korean model is already installed: $TARGET_DIR"
  exit 0
fi

command -v curl >/dev/null || { echo "curl is required" >&2; exit 1; }
command -v unzip >/dev/null || { echo "unzip is required" >&2; exit 1; }
mkdir -p "$ASSETS_DIR"
echo "Downloading $MODEL_URL"
curl --fail --location --progress-bar "$MODEL_URL" --output "$TMP_DIR/model.zip"
unzip -q "$TMP_DIR/model.zip" -d "$TMP_DIR"
rm -rf "$TARGET_DIR"
mv "$TMP_DIR/$MODEL_NAME" "$TARGET_DIR"
echo "Installed Vosk Korean model at $TARGET_DIR"
