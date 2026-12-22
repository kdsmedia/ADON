# Worker R2 untuk media ADON

Worker kecil di Cloudflare yang menukar **login Firebase** menjadi URL R2 bertanda tangan.
Kunci akses R2 hanya hidup di sini — tidak pernah masuk ke APK atau panel — jadi APK yang
dibongkar pun tidak bisa menghapus atau memakai bucket Anda.

```
APK / panel  ──(token Firebase)──>  Worker  ──(URL bertanda tangan)──>  R2
```

## 1. Prasyarat

- Akun Cloudflare (gratis). R2 diminta menambahkan **metode pembayaran** saat diaktifkan;
  kuota gratisnya tetap: **10 GB simpan**, **unduhan gratis tanpa batas**, 1 juta tulis/bulan.
- Bucket R2, misal `adon-media`.

## 2. Buat bucket

Cloudflare Dashboard → **R2** → *Create bucket* → nama `adon-media` → *Create*.

## 3. Buat kunci akses

R2 → **Manage R2 API Tokens** → *Create API token* → permission **Object Read & Write** →
batasi ke bucket `adon-media` → *Create*.

Catat: **Access Key ID**, **Secret Access Key**, dan **Account ID** (ada di kanan atas dashboard R2).

## 4. CORS bucket (wajib untuk panel)

Panel mengunduh langsung dari R2 lewat browser, jadi bucket harus mengizinkan origin panel.

R2 → bucket `adon-media` → **Settings** → *CORS Policy* → tempel:

```json
[
  {
    "AllowedOrigins": ["https://kdsmedia.github.io"],
    "AllowedMethods": ["GET", "HEAD", "PUT"],
    "AllowedHeaders": ["*"],
    "ExposeHeaders": ["ETag", "Content-Length", "Content-Range"],
    "MaxAgeSeconds": 3600
  }
]
```

## 5. Deploy worker

Account ID dan nama bucket **bukan** rahasia (keduanya tampil di setiap URL R2 dan tidak berguna
tanpa token), jadi sudah ditulis di `wrangler.toml`. Yang benar-benar rahasia hanya tiga nilai.

**Cara otomatis (satu perintah, idempoten):**

```bash
cd cloudflare
npm install
export CLOUDFLARE_API_TOKEN=...        # token dari langkah 3 (Workers Scripts/R2 Edit)
export R2_ACCESS_KEY_ID=...
export R2_SECRET_ACCESS_KEY=...
bash scripts/deploy.sh                 # bucket + CORS + secret + deploy
```

Account ID dibaca dari `wrangler.toml` dan `FIREBASE_API_KEY` diambil otomatis dari `panel/panel-core.js`
(keduanya bukan rahasia).

**Cukup satu token.** Menurut dokumentasi Cloudflare, token API juga berfungsi sebagai kredensial
S3: `Access Key ID` = *id* token, `Secret Access Key` = **SHA-256 dari nilai token**. Skrip ini
menurunkannya sendiri lewat `/user/tokens/verify`, jadi Anda hanya perlu membuat satu token dengan
izin **Workers Scripts: Edit** + **Workers R2 Storage Bucket Item: Edit** dan menyimpan satu nilai:

```bash
export CLOUDFLARE_API_TOKEN=...
bash scripts/deploy.sh
```

**Cara manual, kalau lebih suka:**

```bash
cd cloudflare && npm install && npx wrangler login
printf '%s' "$R2_ACCESS_KEY_ID"     | npx wrangler secret put R2_ACCESS_KEY_ID
printf '%s' "$R2_SECRET_ACCESS_KEY" | npx wrangler secret put R2_SECRET_ACCESS_KEY
printf '%s' "$FIREBASE_API_KEY"     | npx wrangler secret put FIREBASE_API_KEY
npx wrangler deploy
```

`wrangler deploy` mencetak URL seperti `https://adon-media.nama-anda.workers.dev`.
Pengaturan non-rahasia ada di `wrangler.toml` (`R2_ACCOUNT_ID`, `R2_BUCKET`, `ALLOWED_ORIGIN`,
`ADMIN_EMAILS`, `URL_TTL_SECONDS`).

## 6. Uji

```bash
curl -s https://adon-media.nama-anda.workers.dev/health
# {"ok":true,"bucket":"set","keys":"set","adminCount":2}
```

`"bucket":"missing"` atau `"keys":"missing"` berarti ada secret yang belum terpasang.

Di panel, buka **Mode hemat & sinkronisasi** → isi **URL Worker R2** → **Tes Worker** → lalu
centang **Pakai Cloudflare R2** dan **Simpan**.

## 7. Alur setelah aktif

- APK meminta `/sign/put` → mengunggah file dengan `PUT` langsung ke R2 → menyimpan `r2:<key>`
  di database (bukan URL, karena URL bertanda tangan kedaluwarsa).
- Panel mengubah `r2:<key>` menjadi URL sementara lewat `/sign/get` tepat sebelum mengunduh,
  lalu menulisnya ke disk secara streaming (tidak masuk RAM, cocok untuk file 1 GB+).
- Batas ukuran per file naik dari 200 MB menjadi 2 GB.

## 8. Kalau mau kembali ke database

Hilangkan centang **Pakai Cloudflare R2** lalu simpan. Unggahan berikutnya memakai potongan
RTDB lagi (batas 200 MB). Objek yang sudah ada di R2 tetap bisa diunduh.

## Perintah lain

| Rute | Isi |
|---|---|
| `GET /health` | status bucket dan kunci |
| `POST /sign/put` | `{name, contentType}` → `{key, url}` |
| `POST /sign/get` | `{key}` → `{url}` |
| `POST /sign/delete` | `{key}` → `{ok}` |

Semua rute selain `/health` butuh header `Authorization: Bearer <Firebase ID token>`.
Pemilik hanya bisa menyentuh `media/<uid-nya>/…`; email di `ADMIN_EMAILS` bisa menyentuh semua.

## Uji tanpa akun Cloudflare

```bash
npm run check
```

Skrip ini meniru jawaban Google, memakai penandatanganan SigV4 asli, dan memeriksa 401/403,
penyaringan nama file, CORS, serta bentuk URL bertanda tangan.

## Cara paling cepat: tempel di dashboard (tanpa izin token)

`dist/worker.mjs` adalah bundel siap tempel (10 KB, `aws4fetch` sudah ikut di dalamnya).
Account ID, nama bucket, origin panel, daftar admin dan TTL sudah ditanam di dalam kode, jadi
hanya tiga rahasia yang perlu diisi.

1. Buka `https://kdsmedia.github.io/ADON/cloudflare/dist/worker.mjs` → **Ctrl+A**, **Ctrl+C**.
2. Dashboard → **Workers & Pages** → worker `adon-media` → **Edit code** → hapus semua isi editor
   → tempel → **Deploy**.
3. **Settings → Variables and Secrets** → tambah tiga **Secret**:
   `R2_ACCESS_KEY_ID`, `R2_SECRET_ACCESS_KEY`, `FIREBASE_API_KEY` → **Save and deploy**.
4. Cek: `curl https://adon-media.<subdomain>.workers.dev/health`
   → `{"ok":true,"bucket":"set","keys":"set","adminCount":2}`

Setelah kode ini terpasang, rute lama (`/list`, PUT/GET tanpa login) hilang total: yang tersisa
hanya `/health` dan `/sign/{put,get,delete}`, semuanya menuntut token Firebase.

Bundel dibuat ulang dengan: `node_modules/.bin/esbuild src/worker.js --bundle --format=esm --minify --outfile=dist/worker.mjs`

## Deploy tanpa wrangler (lewat API + OAuth)

Kalau `wrangler deploy` gagal karena token tidak punya izin *Workers Deployments*, skrip bisa
diunggah langsung:

```bash
curl -X PUT "https://api.cloudflare.com/client/v4/accounts/$ACC/workers/scripts/adon-media" \
  -H "Authorization: Bearer $TOKEN" \
  -F "metadata=$META;type=application/json" \
  -F "worker.mjs=@worker-standalone.js;filename=worker.mjs;type=application/javascript+module"
```

Dua jebakan yang sempat menghabiskan waktu:

- Part berkas **wajib** memakai `;filename=worker.mjs` yang sama dengan `main_module` di metadata.
  Tanpa itu API menjawab `Uncaught Error: No such module`.
- Endpoint `dash.cloudflare.com/oauth2/token` duduk di belakang WAF yang menolak klien non-browser
  dengan `403 code 1010`. Kirim header `User-Agent` peramban, `Origin`, dan `Referer`.

Secret bisa dipasang tanpa wrangler:

```bash
curl -X PUT ".../workers/scripts/adon-media/secrets" -H "Authorization: Bearer $TOKEN" \
  -H 'Content-Type: application/json' \
  -d '{"name":"R2_ACCESS_KEY_ID","text":"...","type":"secret_text"}'
```
