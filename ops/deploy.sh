#!/usr/bin/env bash
set -euo pipefail
source "$(dirname -- "${BASH_SOURCE[0]}")/common.sh"

mode="${1:-}"
case "$mode" in
  deploy|rollback) ;;
  *) echo 'Use deploy ou rollback com o arquivo de imagens revisado.' >&2; exit 2 ;;
esac
: "${MANGA_PUBLIC_URL:?Informe a URL HTTPS para smoke test}"

# Both directions require a recoverable checkpoint before replacing the application.
"${compose[@]}" pull backend frontend
"${compose[@]}" up -d --wait postgres
bash "$root/ops/backup.sh"
"${compose[@]}" up -d --wait --wait-timeout 180 --scale backend=1
bash "$root/ops/smoke.sh"
