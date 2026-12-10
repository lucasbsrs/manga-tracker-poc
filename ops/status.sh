#!/usr/bin/env bash
set -euo pipefail
source "$(dirname -- "${BASH_SOURCE[0]}")/common.sh"
require_backup_destination

bash "$root/ops/smoke.sh"
"${compose[@]}" ps
mapfile -t containers < <("${compose[@]}" ps -q)
docker stats --no-stream "${containers[@]}"
disk="$("${compose[@]}" exec -T postgres df -P /var/lib/postgresql/data)"
printf '%s\n' "$disk"
disk_used="$(awk 'END {gsub(/%/, "", $5); print $5}' <<< "$disk")"
"${compose[@]}" exec -T postgres psql -X -v ON_ERROR_STOP=1 -U manga_tracker -d manga_tracker <<'SQL'
SELECT max(finished_at) FILTER (WHERE status = 'COMPLETED') AS last_success_utc,
       now() - max(finished_at) FILTER (WHERE status = 'COMPLETED') AS last_success_age,
       count(*) FILTER (WHERE status IN ('FAILED','PARTIAL','DEFERRED')
                        AND finished_at >= now() - interval '24 hours') AS failed_partial_or_deferred_24h,
       pg_size_pretty(pg_database_size(current_database())) AS database_size
FROM sync_run;
SELECT count(*) AS due_works FROM manga WHERE tracking_enabled AND next_sync_at <= now();
SQL

latest_backup="$(ssh "${ssh_options[@]}" "$MANGA_BACKUP_HOST" "cd '$MANGA_BACKUP_DIR' && ls -1r manga-????????T??????Z.dump.age | head -1")"
if [[ ! "$latest_backup" =~ ^manga-([0-9]{4})([0-9]{2})([0-9]{2})T([0-9]{2})([0-9]{2})([0-9]{2})Z\.dump\.age$ ]]; then
  echo 'Backup diário ausente.' >&2
  exit 1
fi
backup_time="$(date -ud "${BASH_REMATCH[1]}-${BASH_REMATCH[2]}-${BASH_REMATCH[3]} ${BASH_REMATCH[4]}:${BASH_REMATCH[5]}:${BASH_REMATCH[6]}" +%s)"
backup_age=$(( $(date -u +%s) - backup_time ))
printf 'Backup %s, idade %s segundos\n' "$latest_backup" "$backup_age"
if (( backup_age < 0 || backup_age > 86400 )); then
  echo 'Último backup fora da meta de 24 horas.' >&2
  exit 1
fi
if (( disk_used >= 80 )); then
  echo 'A partição do PostgreSQL atingiu 80% de ocupação.' >&2
  exit 1
fi
