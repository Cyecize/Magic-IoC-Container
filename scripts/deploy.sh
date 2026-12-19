#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"
cd "$ROOT_DIR"

EXTRA_ARGS=()
if [[ "${1:-}" == "--local" ]]; then
  shift
  EXTRA_ARGS+=("-DaltDeploymentRepository=cyecize-releases::http://127.0.0.1:8081/releases")
  EXTRA_ARGS+=("-DaltSnapshotDeploymentRepository=cyecize-snapshots::http://127.0.0.1:8081/snapshots")
fi

echo "==> Running tests and deploying Magic-IoC-Container..."
./mvnw clean test deploy "${EXTRA_ARGS[@]}" "$@"
echo "==> Done!"
