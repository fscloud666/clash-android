#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
CORE_DIR="${ROOT_DIR}/core"
OUT_DIR="${ROOT_DIR}/app/libs"
OUT_AAR="${OUT_DIR}/clash-core.aar"

echo "==> Checking Go & gomobile..."
if ! command -v go >/dev/null 2>&1; then
  echo "Error: Go is not installed. Please install Go 1.23+ first." >&2
  exit 1
fi

if [ -z "${ANDROID_HOME:-}" ] && [ -z "${ANDROID_SDK_ROOT:-}" ]; then
  echo "Error: ANDROID_HOME or ANDROID_SDK_ROOT must be set (with NDK installed)." >&2
  exit 1
fi

if ! command -v gomobile >/dev/null 2>&1; then
  echo "==> Installing gomobile..."
  go install golang.org/x/mobile/cmd/gomobile@latest
  go install golang.org/x/mobile/cmd/gobind@latest
  export PATH="$(go env GOPATH)/bin:${PATH}"
fi

mkdir -p "${OUT_DIR}"
cd "${CORE_DIR}"

echo "==> Tidying Go modules (fetching mihomo & gomobile bind)..."
go mod tidy
go get golang.org/x/mobile/bind@latest
gomobile init

echo "==> Compiling mihomo Android AAR (with_gvisor,cmfa) -> ${OUT_AAR}"
gomobile bind \
  -v \
  -tags=with_gvisor,cmfa \
  -target=android/arm64,android/arm,android/amd64 \
  -androidapi 26 \
  -javapkg=com.clash \
  -ldflags="-s -w" \
  -o "${OUT_AAR}" \
  .

echo "==> Done! Built ${OUT_AAR}"
