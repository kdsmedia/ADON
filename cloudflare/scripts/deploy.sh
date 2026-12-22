#!/usr/bin/env bash
# One-shot deploy: bucket, CORS, worker secrets, worker. Idempotent - safe to re-run.
# Needs CLOUDFLARE_API_TOKEN and CLOUDFLARE_ACCOUNT_ID in the environment, plus
# R2_ACCESS_KEY_ID, R2_SECRET_ACCESS_KEY and FIREBASE_API_KEY for the worker secrets.
# Prints status codes and the worker URL; never echoes a secret.
set -uo pipefail

: "${CLOUDFLARE_API_TOKEN:?CLOUDFLARE_API_TOKEN belum ada}"

cd "$(dirname "$0")/.."
BUCKET=$(grep -oP 'R2_BUCKET\s*=\s*"\K[^"]+' wrangler.toml)
BUCKET=${BUCKET:-adon-media}
# Account ID and the Firebase web API key are not secrets: both already live in the repo.
ACCOUNT_ID=${CLOUDFLARE_ACCOUNT_ID:-$(grep -oP 'R2_ACCOUNT_ID\s*=\s*"\K[^"]+' wrangler.toml)}
FIREBASE_API_KEY=${FIREBASE_API_KEY:-$(grep -ohP 'apiKey:\s*"\K[^"]+' ../panel/panel-core.js ../admin.html 2>/dev/null | head -1)}
[ -n "$ACCOUNT_ID" ] || { echo "CLOUDFLARE_ACCOUNT_ID tidak ketemu"; exit 1; }
[ -n "$FIREBASE_API_KEY" ] || { echo "FIREBASE_API_KEY tidak ketemu"; exit 1; }
export CLOUDFLARE_ACCOUNT_ID=$ACCOUNT_ID
echo "== akun: $ACCOUNT_ID · bucket: $BUCKET"
API=https://api.cloudflare.com/client/v4
AUTH=(-H "Authorization: Bearer $CLOUDFLARE_API_TOKEN")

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

# Cloudflare documents that an API token doubles as an R2 S3 credential:
# Access Key ID = the token id, Secret Access Key = SHA-256 of the token value.
if [ -z "${R2_ACCESS_KEY_ID:-}" ] || [ -z "${R2_SECRET_ACCESS_KEY:-}" ]; then
  echo "== menurunkan kunci S3 dari token API"
  VERIFY=$(curl -s -H "Authorization: Bearer $CLOUDFLARE_API_TOKEN" "$API/user/tokens/verify")
  TOKEN_ID=$(printf '%s' "$VERIFY" | python3 -c "import json,sys
try:
    d = json.load(sys.stdin)
    print((d.get('result') or {}).get('id') or '')
except Exception:
    print('')")
  if [ -n "$TOKEN_ID" ]; then
    R2_ACCESS_KEY_ID=$TOKEN_ID
    R2_SECRET_ACCESS_KEY=$(printf '%s' "$CLOUDFLARE_API_TOKEN" | sha256sum | awk '{print $1}')
    echo "   Access Key ID : ${TOKEN_ID:0:8}… (sisanya disembunyikan)"
    echo "   Secret        : sha256(token) - tidak ditampilkan"
  else
    echo "   token tidak bisa diverifikasi, lewati (isi R2_ACCESS_KEY_ID/SECRET manual bila perlu)"
  fi
fi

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
