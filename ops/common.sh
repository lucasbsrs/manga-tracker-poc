#!/usr/bin/env bash

root="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
env_file="${MANGA_ENV_FILE:?Informe MANGA_ENV_FILE}"
compose=(docker compose --project-name "${MANGA_PROJECT:-manga-tracker-production}"
  --env-file "$env_file" -f "$root/compose.production.yaml")

require_backup_destination() {
  : "${MANGA_BACKUP_HOST:?Informe o destino SSH fora do servidor}"
  : "${MANGA_BACKUP_DIR:?Informe o diretório remoto dedicado}"
  if [[ ! "$MANGA_BACKUP_HOST" =~ ^[A-Za-z0-9_][A-Za-z0-9_.@-]*$ ||
        ! "$MANGA_BACKUP_DIR" =~ ^/[A-Za-z0-9_][A-Za-z0-9_/-]*$ ||
        ! "${MANGA_BACKUP_PORT:-22}" =~ ^[0-9]{1,5}$ ]]; then
    echo 'Destino SSH ou diretório de backup inválido.' >&2
    return 1
  fi
  ssh_options=(-o BatchMode=yes -o StrictHostKeyChecking=yes -o "Port=${MANGA_BACKUP_PORT:-22}")
  if [[ -n "${MANGA_BACKUP_SSH_KEY:-}" ]]; then ssh_options+=(-i "$MANGA_BACKUP_SSH_KEY"); fi
  if [[ -n "${MANGA_BACKUP_KNOWN_HOSTS:-}" ]]; then
    ssh_options+=(-o "UserKnownHostsFile=$MANGA_BACKUP_KNOWN_HOSTS")
  fi
}
