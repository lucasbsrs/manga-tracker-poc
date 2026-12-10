#!/usr/bin/env bash
set -euo pipefail
source "$(dirname -- "${BASH_SOURCE[0]}")/common.sh"
require_backup_destination
: "${MANGA_BACKUP_IDENTITY:?Informe o arquivo da chave privada age}"
archive="${1:?Informe o nome do dump criptografado}"
database="${2:?Informe um banco novo com prefixo restore_}"
if [[ ! "$archive" =~ ^(manga-[0-9]{8}T[0-9]{6}Z|weekly-[0-9]{4}-W[0-9]{2})\.dump\.age$ ||
      ! "$database" =~ ^restore_[a-z0-9_]{1,50}$ ]]; then
  echo 'Nome do dump ou banco de restauração inválido.' >&2
  exit 1
fi

work="$(mktemp -d)"
trap 'rm -f -- "$work/$archive"; rmdir -- "$work"' EXIT
scp -q "${ssh_options[@]}" "$MANGA_BACKUP_HOST:$MANGA_BACKUP_DIR/$archive" "$work/$archive"
# Authenticate the full ciphertext before opening the restore transaction.
age -d -i "$MANGA_BACKUP_IDENTITY" "$work/$archive" >/dev/null
"${compose[@]}" exec -T postgres createdb -U manga_tracker "$database"
age -d -i "$MANGA_BACKUP_IDENTITY" "$work/$archive" |
  "${compose[@]}" exec -T postgres pg_restore -U manga_tracker -d "$database" --single-transaction --exit-on-error
"${compose[@]}" exec -T postgres psql -X -v ON_ERROR_STOP=1 -U manga_tracker -d "$database" \
  -c 'SELECT version, success FROM flyway_schema_history ORDER BY installed_rank DESC LIMIT 1'
