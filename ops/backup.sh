#!/usr/bin/env bash
set -euo pipefail
source "$(dirname -- "${BASH_SOURCE[0]}")/common.sh"
require_backup_destination
: "${MANGA_BACKUP_RECIPIENT:?Informe a chave pública age}"

archive="manga-$(date -u +%Y%m%dT%H%M%SZ).dump.age"
weekly="weekly-$(date -u +%G-W%V).dump.age"
work="$(mktemp -d)"
trap 'rm -f -- "$work/$archive"; rmdir -- "$work"' EXIT

"${compose[@]}" exec -T postgres pg_dump -U manga_tracker -d manga_tracker -Fc |
  age -r "$MANGA_BACKUP_RECIPIENT" -o "$work/$archive"

ssh "${ssh_options[@]}" "$MANGA_BACKUP_HOST" "umask 077; mkdir -p '$MANGA_BACKUP_DIR'"
scp -q "${ssh_options[@]}" "$work/$archive" "$MANGA_BACKUP_HOST:$MANGA_BACKUP_DIR/$archive.part"
ssh "${ssh_options[@]}" "$MANGA_BACKUP_HOST" sh -s -- "$MANGA_BACKUP_DIR" "$archive" "$weekly" <<'REMOTE'
set -eu
cd "$1"
mv "$2.part" "$2"
test -f "$3" || ln "$2" "$3"
ls -1r manga-????????T??????Z.dump.age | tail -n +8 | while IFS= read -r old; do rm -- "$old"; done
ls -1r weekly-????-W??.dump.age | tail -n +5 | while IFS= read -r old; do rm -- "$old"; done
REMOTE
printf '%s\n' "$archive"
