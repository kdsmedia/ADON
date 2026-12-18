#!/usr/bin/env bash
# One-shot deploy: bucket, CORS, worker secrets, worker. Idempotent - safe to re-run.
# Needs CLOUDFLARE_API_TOKEN and CLOUDFLARE_ACCOUNT_ID in the environment, plus
# R2_ACCESS_KEY_ID, R2_SECRET_ACCESS_KEY and FIREBASE_API_KEY for the worker secrets.
# Prints status codes and the worker URL; never echoes a secret.
set -uo pipefail

: "${CLOUDFLARE_API_TOKEN:?CLOUDFLARE_API_TOKEN belum ada}"
: "${CLOUDFLARE_ACCOUNT_ID:?CLOUDFLARE_ACCOUNT_ID belum ada}"

cd "$(dirname "$0")/.."
BUCKET=$(grep -oP 'R2_BUCKET\s*=\s*"\K[^"]+' wrangler.toml)
BUCKET=${BUCKET:-adon-media}
API=https://api.cloudflare.com/client/v4
AUTH=(-H "Authorization: Bearer $CLOUDFLARE_API_TOKEN")

echo "== bucket: $BUCKET"
curl -s -o /tmp/adon-r2-bucket.json -w '   buat bucket  -> HTTP %{http_code}\n' \
  -X PUT "${AUTH[@]}" "$API/accounts/$CLOUDFLARE_ACCOUNT_ID/r2/buckets/$BUCKET"
python3 - <<'PY'
import json
try:
    d = json.load(open('/tmp/adon-r2-bucket.json'))
    if not d.get('success'):
        for e in d.get('errors', []):
            print('   catatan:', e.get('code'), e.get('message'))
except Exception:
    pass
PY

echo "== CORS (agar panel bisa mengunduh dari browser)"
curl -s -o /tmp/adon-r2-cors.json -w '   pasang CORS  -> HTTP %{http_code}\n' \
  -X PUT "${AUTH[@]}" -H 'Content-Type: application/json' \
  --data @cors.json "$API/accounts/$CLOUDFLARE_ACCOUNT_ID/r2/buckets/$BUCKET/cors"

echo "== secret worker"
for name in R2_ACCESS_KEY_ID R2_SECRET_ACCESS_KEY FIREBASE_API_KEY; do
  value="${!name:-}"
  if [ -n "$value" ]; then
    if printf '%s' "$value" | npx --yes wrangler secret put "$name" >/tmp/adon-secret.log 2>&1; then
      echo "   $name -> terpasang"
    else
      echo "   $name -> GAGAL"; tail -3 /tmp/adon-secret.log
    fi
  else
    echo "   $name -> kosong, dilewati"
  fi
done

echo "== deploy worker"
npx --yes wrangler deploy 2>&1 | tail -6
