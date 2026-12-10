#!/usr/bin/env bash
set -euo pipefail
: "${MANGA_PUBLIC_URL:?Informe a URL HTTPS pública}"
[[ "$MANGA_PUBLIC_URL" == https://* ]] || exit 1
http=(curl --max-time 10)
if [[ -n "${MANGA_CA_CERT:-}" ]]; then http+=(--cacert "$MANGA_CA_CERT"); fi
"${http[@]}" -fsS "$MANGA_PUBLIC_URL/entrar" | grep -F '<app-root>'
"${http[@]}" -fsS "$MANGA_PUBLIC_URL/api/auth/csrf" >/dev/null
[[ "$("${http[@]}" -sS -o /dev/null -w '%{http_code}' "$MANGA_PUBLIC_URL/api/me")" == 401 ]]
[[ "$("${http[@]}" -sS -o /dev/null -w '%{http_code}' "$MANGA_PUBLIC_URL/actuator/health")" == 404 ]]
