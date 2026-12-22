<div align="center">

# ADON

**Lihat dan kendalikan ponsel Android Anda dari browser mana pun di jaringan lokal — dengan video H.264 latensi rendah dan sentuhan real-time.**

Tanpa root · Tanpa ADB · Tanpa aplikasi desktop · Tanpa cloud · APK ~1,4 MB

[![Platform](https://img.shields.io/badge/platform-Android%207.0%2B-3DDC84?logo=android&logoColor=white)](#kebutuhan)
[![Kotlin](https://img.shields.io/badge/Kotlin-100%25-7F52FF?logo=kotlin&logoColor=white)](app/src/main/java/com/altomedia/adon)
[![License: MIT](https://img.shields.io/badge/license-MIT-blue.svg)](LICENSE)
[![Release](https://img.shields.io/github/v/release/kdsmedia/ADON?include_prereleases)](https://github.com/kdsmedia/ADON/releases)
[![Donate](https://img.shields.io/badge/Donate-PayPal-00457C?logo=paypal&logoColor=white)](https://paypal.me/vudinhviet)

</div>

> 🌐 **English:** [README.en.md](README.en.md)

---

## Daftar isi

- [Ringkasan](#ringkasan)
- [Fitur](#fitur)
- [Cara kerja](#cara-kerja)
- [Kebutuhan](#kebutuhan)
- [Instalasi](#instalasi)
- [Penggunaan](#penggunaan)
- [Izin](#izin)
- [Performa & latensi](#performa--latensi)
- [Build dari sumber](#build-dari-sumber)
- [Struktur proyek](#struktur-proyek)
- [Protokol WebSocket](#protokol-websocket)
- [Keamanan](#keamanan)
- [Pemecahan masalah](#pemecahan-masalah)
- [Kontribusi](#kontribusi)
- [Dukung proyek](#dukung-proyek)
- [Lisensi](#lisensi)

## Ringkasan

ADON mengubah ponsel Anda menjadi server web kecil. Buka alamat yang ditampilkan di aplikasi
dari browser pada jaringan yang sama, masukkan PIN, dan Anda langsung mendapat tampilan layar
langsung yang bisa diklik, digeser, di-scroll, dan diketik, ditambah tombol perangkat keras
(power, volume, Back / Home / Recents) serta informasi perangkat yang lengkap.

Semuanya berjalan di ponsel itu sendiri: server HTTP + WebSocket yang ditulis sendiri tanpa
library pihak ketiga, Accessibility Service untuk input, dan MediaProjection + encoder video
perangkat keras untuk aliran layar.

## Fitur

| | |
|---|---|
| 🎥 **Layar langsung** | Video H.264 hasil encoder perangkat keras, hingga 60 fps, kualitas adaptif (Auto / Low / Medium / High) |
| 👆 **Sentuhan real-time** | Jari mengikuti mouse saat menyeret (Android 8+); ketuk, tahan, geser, scroll dengan roda mouse, klik kanan = Back |
| ⌨️ **Keyboard** | Ketik dari keyboard komputer langsung ke kolom yang sedang fokus di ponsel; Backspace, Enter, tempel |
| 🔘 **Tombol perangkat keras** | Power (ketuk = matikan layar / bangunkan, tahan = menu power), volume ± (tahan untuk mengulang), Back / Home / Recents |
| 📸 **Screenshot** | Tangkapan resolusi penuh (Android 11+) atau frame video saat ini |
| 📊 **Info perangkat** | Model, versi Android, baterai, RAM, penyimpanan, volume, IP, uptime, statistik stream |
| 🔒 **Aman secara bawaan** | PIN 6 digit, hanya jaringan lokal, HTTPS opsional dengan kunci per perangkat di Android Keystore |
| 🪶 **Ringan** | CPU ~0 % saat menganggur, tidak ada yang direkam bila tidak ada yang menonton, UI web ~6 KB ter-gzip |

## Cara kerja

```
 Ponsel                                                     Browser
┌──────────────────────────────────────────────┐          ┌──────────────────────────┐
│ MediaProjection → VirtualDisplay              │          │                          │
│        → MediaCodec H.264 (hardware, surface) │  biner   │ WebCodecs (HTTPS)        │
│        → penulisan ulang SPS (tanpa reorder)  │ ───────► │   atau MSE + muxer fMP4  │
│        → antrean per penonton (buang frame    │    WS    │ → <canvas>/<video>       │
│          yang basi)                           │          │                          │
│                                               │          │                          │
│ AccessibilityService                          │   teks   │ event pointer / keyboard │
│   dispatchGesture (stroke berlanjut),         │ ◄─────── │ "d:x,y" "m:x,y" "a:home" │
│   global action, ACTION_SET_TEXT              │    WS    │                          │
└──────────────────────────────────────────────┘          └──────────────────────────┘
```

## Kebutuhan

| | Minimum | Catatan |
|---|---|---|
| Android | **7.0** (API 24) | Seret real-time perlu 8.0+, screenshot resolusi penuh perlu 11+ |
| Browser | Chrome, Edge, Firefox, atau Safari modern apa pun | Browser berbasis Chromium memberi latensi paling rendah (WebCodecs) |
| Jaringan | Ponsel dan komputer di LAN / hotspot yang sama, atau USB lewat `adb forward` | |

## Instalasi

1. Unduh `ADON-x.y.z.apk` dari [Releases](https://github.com/kdsmedia/ADON/releases)
   (atau [build sendiri](#build-dari-sumber)).
2. Pasang (izinkan pemasangan dari sumber tidak dikenal bila diminta).
3. Buka **ADON** dan berikan izin yang tercantum pada bagian **Izin** di aplikasi.

> Build siap pakai ada di folder [`ALTOMEDIA/`](ALTOMEDIA): `ADON-1.8.7-release.apk`, `ADON-1.8.7-release.aab`, `ADON-1.8.7-debug.apk`, plus `SHA256SUMS.txt`.

## Akun dan panel admin

Aplikasi memakai **login Google (Firebase Auth)**. Semua akun masuk lewat form yang sama, tetapi
hanya akun admin yang mendapatkan panel kontrol:

- **Admin:** `appsidhanie@gmail.com` → panel kontrol + daftar semua pengguna.
- **Pengguna lain:** hanya melihat info perangkatnya sendiri. Server web **tidak** dijalankan untuk
  akun non-admin, jadi panel tidak bisa diakses dari akun biasa.

Daftar pengguna dibaca dari koleksi Firestore `users` (satu dokumen per akun, berisi email, nama,
model perangkat, versi Android, status online, dan waktu terakhir aktif). Admin bisa memilih
pengguna lalu **Blokir/Buka blokir** atau **Hapus**. Akun yang diblokir otomatis mematikan server
web-nya sendiri.

### Yang harus disiapkan pemilik proyek (sekali saja)

1. **Daftarkan SHA-1 aplikasi** di Firebase Console → *Project settings* → *Your apps* →
   `com.altomedia.adon` → *Add fingerprint*:
   `FF:16:8B:6B:DD:CE:EA:3A:6C:D8:44:3A:35:B4:2F:DE:5D:F9:19:A9`
   Tanpa langkah ini, login Google gagal dengan `DEVELOPER_ERROR` (kode 10).
2. **Aktifkan Firestore** (mode native) di project `cineprompt-8a29c`.
3. **Deploy aturan keamanan**: `firebase deploy --only firestore:rules` dengan
   [`firestore.rules`](firestore.rules) di repo ini. Aturan inilah yang menegakkan "hanya admin
   boleh melihat pengguna lain" — bukan hanya kode aplikasi.
4. Setelah SHA-1 didaftarkan, unduh ulang `google-services.json` dan ganti
   [`app/google-services.json`](app/google-services.json).

> Catatan: halaman web (panel yang dibuka di browser) tetap dijaga PIN. Gerbang akun ada di
> aplikasi: server hanya hidup kalau perangkat login sebagai admin. Login Google tidak bisa
> dipasang di halaman web karena Google hanya mengizinkan origin berupa domain HTTPS, bukan
> `http://IP-lokal`.

## Jembatan panel (admin.html)

Aplikasi dan panel web memakai **satu project Firebase: `adon-app-5c5c6`**, sehingga `uid` akun
Google di aplikasi sama dengan `uid` di panel. Setiap perangkat menulis dirinya ke
`phoneset/users/<uid>/devices/<deviceId>/` — struktur yang dibaca `admin.html`.

| Node | Isi |
|---|---|
| `info` | model, brand, Android, baterai, IP, port, `lastSeen` (tiap 30 detik) |
| `contacts` / `sms` / `calls` | kontak, SMS per thread, log panggilan |
| `gallery` / `files/<folder>` | media dan file perangkat (URL muncul setelah diunggah) |
| `location` | lat, lng, akurasi, timestamp |
| `screenshots` / `camera_results` | hasil screenshot dan foto kamera |
| `commands/<id>` | perintah dari panel; perangkat menulis `status: done` + `result` |

Perintah yang dijalankan: `backup`, `screen` (on/off/lock/screenshot), `ringtone`, `ring_mode`,
`get_location`, `lock_app`, `send_sms`, `add/update/delete_contact`, `delete_sms`, `delete_call`,
`sync_files`, `request_file`, `delete_file`, `upload_gallery`, `delete_gallery`,
`camera` (foto dan **video** depan/belakang), `wipe`.

Rekaman video berdurasi 10 detik, ikut bersuara bila izin mikrofon diberikan, lalu dibagikan sebagai
tautan media dan dicatat di `camera_results` sekaligus `gallery` (supaya panel bisa memutarnya dengan
player video). Satu rekaman pada satu waktu.

Belum didukung: `wipe` pada perangkat yang bukan *device owner*.

### Yang harus disiapkan (sekali)

> **Satu sumber kebenaran:** project Firebase ditulis di `Firebase.kt` (aplikasi) dan `admin.html`
> (panel). `app/google-services.json` disimpan sebagai rujukan, dan unit test
> `FirebaseConfigTest` akan **gagal** kalau isinya berbeda dengan `Firebase.kt` — jadi keduanya
> tidak bisa diam-diam tidak sinkron.

1. Firebase Console project `adon-app-5c5c6`: aktifkan **Google** sign-in, **Realtime Database**,
   **Firestore**. (Storage tidak dipakai karena berbayar.)
2. Tempel aturan ke tab Rules yang sesuai. Kedua file hanya berisi aturannya, jadi aman
   disalin seluruhnya:
   - Realtime Database -> [RULES.txt](RULES.txt)
   - Firestore -> [rules/firestore.rules](rules/firestore.rules)

   Storage tidak perlu dibuat. Pratinjau dan unduhan file dari panel dikirim lewat Realtime
   Database, dan APK dari panel dikirim dengan cara yang sama. Jadi semua fitur jalan di paket
   gratis tanpa kartu kredit.

   Cara media sampai ke panel: foto dikecilkan lalu dikirim sebagai **data URL** (maks 5 MB);
   video dan file besar dipotong menjadi paket 256 KB di node `media/<id>` (maks **200 MB**).
   Panel menyambung potongan itu **langsung ke file** yang Anda pilih (Chrome/Edge: dialog simpan,
   ditulis per potongan sehingga video 200 MB tidak perlu masuk RAM), atau ke Blob di browser lain.
   **Tidak ada unduhan otomatis**: file besar hanya diambil setelah Anda menekan **Unduh** (browser
   menolak dialog simpan kalau unduhan dimulai dari timer, dan seluruh file akan masuk RAM).
   Pratinjau juga tidak dimuat otomatis di atas 8 MB — ada tombol "Muat pratinjau" (maks 60 MB).
   Kalau browser tanpa dialog simpan dan file > 60 MB, panel menolak dengan pesan jelas alih-alih
   kehabisan memori.

   **Tidak ada tautan IP sama sekali.** APK tidak pernah membuat tautan `http://<ip>:<port>/media`,
   tidak menyimpannya di `url`, dan panel menolak membuka tautan IP kalau menemukannya di data lama
   (item seperti itu dianggap "belum tersedia" lalu diminta ulang ke perangkat). Kalau file melebihi
   200 MB atau database menolak, perangkat menulis alasannya di `note` (mis. `File 240 MB melebihi
   batas panel 200 MB`) dan panel menampilkan pesan itu.
3. Jika API key dibatasi per paket, tambahkan `com.altomedia.adon` + SHA-1 rilis
   `FF:16:8B:6B:DD:CE:EA:3A:6C:D8:44:3A:35:B4:2F:DE:5D:F9:19:A9`.
4. Di aplikasi: login Google. Dialog izin Android (kontak, panggilan, lokasi, kamera, mikrofon,
   notifikasi, media) muncul **satu kali per versi aplikasi**; setelah dijawab, aplikasi tidak
   menanyakannya lagi dan izin yang sudah diberikan berlaku seterusnya. Membuka aplikasi tidak
   pernah memunculkan dialog izin. Kalau ada yang ditolak, tombol **Give** pada kartu *Permissions*
   membuka pengaturan aplikasi untuk menyalakannya secara manual.
   Baris **Panel** di daftar perangkat menunjukkan `connected` bila jembatan sudah jalan.

### Kontrol penuh (file, aplikasi, browser)

Perangkat meminta izin **All files access** (semua file) supaya panel bisa mengelola foto, video,
MP3, PDF, TXT, dan file lain — bukan hanya folder aplikasi. Izin ini tidak muncul sebagai dialog
otomatis; tombol **Give** pada kartu *Permissions* membuka layar sistem untuk menyalakannya sekali.

Perintah file yang dijalankan perangkat: `sync_files` (isi folder), `request_file` (unggah ke
tautan media lalu URL ditulis ke `files/.../url`), `delete_file`, `mkdir`, `rename_file`, `write_file`,
`read_file`, `save_file` (unduh dari URL ke perangkat), `install_apk`, `uninstall_apk`.

Daftar aplikasi terpasang dikirim ke `apps` (paket, label, sistem), dipakai untuk `open_app`
(termasuk Chrome) dan `uninstall_apk`. Perintah `open_url` membuka URL langsung di Chrome pada
perangkat.

**Catatan penting:** `admin.html` tidak punya tombol untuk buat folder, ganti nama, edit, unggah,
pasang APK, daftar aplikasi, atau buka browser. Supaya fitur ini bisa dipakai sekarang, saya
menambahkan halaman terpisah **`kelola.html`** (file baru, `admin.html` tidak diubah) yang memakai
login Google dan database yang sama. Buka `kelola.html` di browser yang sama dengan panel.

Sinkronisasi berjalan otomatis **setiap 5 menit** (kontak, SMS, panggilan, galeri, file, lokasi,
daftar aplikasi, info perangkat), plus info perangkat tiap 30 detik.

## Tampilan aplikasi

- **Halaman login**: hanya ikon aplikasi, nama **ADON**, dan tombol Google (logo resmi). Tidak ada
  teks lain; kalau login gagal, pesannya muncul sebagai toast, bukan tulisan di halaman.
- **Setelah login**: aplikasi langsung menampilkan **Arena ADON**, sepuluh mini-game yang
  ditulis native dengan Kotlin (bukan WebView). **Tidak ada tombol ⚙** — pemain hanya melihat
  game; pengaturan panel dibuka admin lewat menu tekan-lama.
- **Izin diminta sekali**: izin biasa (kontak, panggilan, lokasi, kamera, mikrofon, notifikasi,
  media) ditanyakan satu kali per versi aplikasi lewat dialog Android dan tidak muncul lagi setelah
  dijawab; izin yang sudah diberikan berlaku seterusnya. Izin tangkapan layar **tidak pernah**
  dibuka otomatis saat aplikasi dijalankan — hanya saat Anda menekan **Start now** di panel,
  mengetuk notifikasi *Izinkan siaran layar*, atau menyalakan sakelar **Screen capture**. Izin yang
  hanya bisa dinyalakan dari layar sistem (semua file, aksesibilitas, akses notifikasi) tersedia
  sebagai tombol di kartu *Permissions*; game tetap jalan tanpa izin tersebut.
- **Sepuluh game native**: Cari Pasangan, Urutan Lampu, Hitung Cepat, Geser Angka, Susun Kata,
  Ketuk 1-16, Tebak Warna, Tangkap Tupai, Suit Jepang, dan Deret Logika. Semua memakai tampilan
  Android asli (TextView, GridLayout, animasi bawaan) dan berjalan tanpa internet.
- **Progres pemain**: XP, koin, level, peringkat (Pemula Ceria sampai Grandmaster Legenda), streak
  harian, empat misi, dan rekor pribadi per game. Semua tersimpan di `SharedPreferences`
  (`arena_profile`) sehingga tetap ada setelah aplikasi ditutup.
- **Navigasi bawah**: bar tetap berisi **Beranda, Poin, Bonus, Peringkat, Profil**; tinggi bar
  ikut menghitung area navigasi HP sehingga isi tidak tertutup.
- **Menu tersembunyi**: tekan lama pada judul di Arena untuk membuka pilihan **Keluar akun**.
  Akun admin juga melihat **Buka pengaturan** di menu yang sama, dan kembali dengan tombol back
  langsung ke Arena.
- **Ikon aplikasi**: kepala robot lucu — mata biru menyala, pipi merah muda, antena kuning — di
  atas gradasi ungu. Ada versi adaptive icon dan monochrome untuk tema ikon Android 13.
- **Sepenuhnya di dalam APK**: Arena tidak memanggil internet sama sekali. `index.html` di akar
  repo adalah versi web game (dibuka di browser); `app/src/main/assets/index.html` adalah halaman
  remote-control yang disajikan `WebServer` saat Anda membuka `http://<ip>:<port>` di LAN.

## Penggunaan

1. Di aplikasi, pastikan status menunjukkan **Ready**, lalu catat alamat dan PIN, misalnya
   `http://192.168.1.17:8080` dan `305734`.
2. Buka alamat tersebut di browser pada jaringan yang sama dan masukkan PIN.
3. Saat panel meminta video, ketuk **Start now** di panel (atau notifikasi *Izinkan siaran layar*
   di ponsel) untuk menyetujui tangkapan layar; aplikasi tidak membuka dialog ini sendiri.
4. Untuk latensi paling rendah, klik **Switch to low-latency mode (HTTPS)** di halaman web
   (port `8081`) dan terima sertifikat self-signed satu kali.

**Lewat USB** (tanpa perlu Wi-Fi):

```bash
adb forward tcp:8080 tcp:8080
# lalu buka http://localhost:8080 — localhost adalah secure context, jadi WebCodecs dipakai
```

### Kontrol

| Aksi | Caranya |
|---|---|
| Ketuk / tahan / seret | Klik / tahan / seret pada layar |
| Scroll | Roda mouse di atas layar |
| Back | Klik kanan pada layar, `Esc`, atau tombol ◀ |
| Mengetik teks | Ketuk kolom teks di ponsel, lalu langsung mengetik; tempel dengan `Ctrl+V` |
| Matikan / bangunkan layar | Ketuk tombol power |
| Menu power | Tahan tombol power selama 0,6 detik |
| Volume | Klik atau tahan tombol volume |

## Latar belakang & notifikasi

Aplikasi berjalan di latar belakang lewat **accessibility service** yang di-host Android, jadi
tidak butuh notifikasi dan tidak butuh layar utama tetap terbuka:

- Jembatan panel, server web lokal, perintah, kamera, lokasi, SMS, dan unggahan file tetap jalan
  walau aplikasi ditutup, dihapus dari daftar recent, atau HP baru dinyalakan ulang.
- `AdonApp` memasang `AuthStateListener`, jadi begitu Android menghidupkan ulang proses, jembatan
  langsung tersambung lagi tanpa perlu membuka aplikasi.
- `android:stopWithTask="false"` pada kedua service membuat "Hapus dari recent" tidak mematikan
  apa pun.

Satu-satunya notifikasi yang mungkin muncul adalah **aliran layar (MediaProjection)**. Android
mewajibkan foreground service proyeksi layar menampilkan notifikasi dan tidak ada cara resmi
untuk menyembunyikannya. Notifikasi itu dibuat senyap: kanal `IMPORTANCE_MIN`, tanpa suara, tanpa
getar, tanpa badge, disembunyikan di lock screen, tanpa jam. Kalau aliran layar tidak dinyalakan,
aplikasi **sama sekali tidak menampilkan notifikasi**.

## Izin

| Izin | Kegunaan | Wajib |
|---|---|---|
| Accessibility service | Menyuntikkan sentuhan, tombol, dan teks; global action (Back, Home, …) | ✅ |
| Tangkapan layar (MediaProjection) | Aliran video layar | ✅ (hanya lewat **Start now** di panel, notifikasi *Izinkan siaran layar*, atau sakelar **Screen capture**; tidak pernah otomatis saat aplikasi dibuka) |
| All files access | Mengelola seluruh file (foto, video, MP3, PDF, TXT, APK) | ✅ |
| Install APK / daftar aplikasi | Pasang atau hapus aplikasi dari panel | ✅ |
| Kunci layar (device admin) | Mematikan layar dari web, **hanya di Android < 9** | Opsional |
| Baterai tanpa batas | Menjaga service tetap hidup di latar belakang | Disarankan |
| Notifikasi | Hanya wajib saat aliran layar aktif (aturan Android) | Otomatis |
| Internet / status Wi-Fi | Server web lokal dan menampilkan alamat LAN | ✅ |
| **Akses SMS** | Melihat pesan masuk di panel | Tidak memblokir aplikasi |

### Akses SMS di Android 10+

Sejak Android 10, `READ_SMS`/`SEND_SMS` **ditolak sistem** untuk aplikasi yang bukan aplikasi SMS
default — dialognya tidak muncul, jadi izin ini tidak bisa "dipaksa". Karena itu ADON **tidak
memakai izin SMS sebagai syarat** (dulu dialog izin bisa muncul terus dan mengunci aplikasi), dan
memakai tiga jalur berikut sesuai yang tersedia di perangkat:

| Jalur | Yang bisa dilakukan | Cara mengaktifkan |
|---|---|---|
| **Akses notifikasi** (otomatis dipakai) | Pesan masuk muncul di panel, lengkap dengan nomor dan isi | Pengaturan → Akses notifikasi → ADON |
| **Aplikasi SMS default** | Riwayat, kirim, dan hapus SMS | Pengaturan → Aplikasi default → SMS → ADON |
| **ADB** (sekali, dari komputer) | Sama seperti di atas, tanpa mengubah aplikasi SMS default | `adb shell pm grant com.altomedia.adon android.permission.READ_SMS` lalu `... SEND_SMS` |

Di aplikasi, tombol **SMS access** pada bagian *Permissions* menunjukkan status (`Full`,
`Notifications`, atau `Set up`) dan membuka dua pintu di atas.

Kalau izin kirim tidak ada, perintah `send_sms` dari panel tetap berguna: aplikasi membuka
aplikasi pesan dengan nomor dan teks sudah terisi, pengguna tinggal menekan kirim. Pesan yang
gagal dibaca dari kotak masuk tetap tertangkap lewat notifikasi, jadi panel tidak kosong.


Setelah login Google, aplikasi terhubung ke Firebase (project `adon-app-5c5c6`) untuk jembatan
panel. Tanpa login, aplikasi tidak mengirim apa pun. Halaman web lokal hanya memuat font Roboto
dan ikon Material Symbols dari Google Fonts; tanpa internet ikonnya berubah menjadi teks.

## Performa & latensi

Diukur pada Samsung Galaxy J7 Prime (Exynos 7870, Android 8.1) melalui Wi-Fi:

| Tahap | Waktu |
|---|---|
| Encode di ponsel (480p / 720p) | ~20 ms / ~31 ms |
| Perjalanan data di jaringan | 3–9 ms |
| Decode browser → tampil | ~1 ms |
| Bandwidth, layar statis | ≈ 0–2 KB/s |
| Bandwidth, saat scroll (480p60) | ≈ 100–250 KB/s |

Teknik utama:

- **Tangkapan zero-copy**: virtual display merender langsung ke input surface encoder.
- **Penulisan ulang SPS**: SPS dari encoder dipatch agar mendeklarasikan
  `max_num_reorder_frames = 0`, sehingga decoder langsung mengeluarkan setiap frame alih-alih
  menahan ~10 frame (~250 ms).
- **Pemutaran di tepi langsung (live edge)**: durasi sampel 1 ms di MSE dan `optimizeForLatency`
  di WebCodecs.
- **Backpressure**: setiap penonton punya antrean kirim sendiri; saat antrean menumpuk, frame P
  dibuang sampai keyframe berikutnya, jadi latensi tidak pernah menumpuk.
- **Biaya saat menganggur**: encoder dimatikan bila tidak ada yang menonton; I/O blocking menjaga
  server tetap di ~0 % CPU.

## Build dari sumber

**Prasyarat:** Android Studio (atau JDK 17+) dan Android SDK Platform 37.

```bash
git clone https://github.com/kdsmedia/ADON.git
cd ADON
./gradlew assembleRelease        # Windows: gradlew.bat assembleRelease
```

APK dihasilkan di `app/build/outputs/apk/release/app-release.apk`.

> Build type release ditandatangani dengan debug key agar bisa langsung dipasang.
> Atur `signingConfig` Anda sendiri sebelum mempublikasikan ke store.

### Signing

Keystore rilis dan password-nya ada di folder `ALTOMEDIA/` (`ALTOMEDIA.jks` + `keystore.properties`,
alias `kdsmedia`, berlaku sampai 2054). Build release otomatis memakainya:

```properties
storeFile=ALTOMEDIA/ALTOMEDIA.jks
storePassword=<password keystore>
keyAlias=kdsmedia
keyPassword=<password key>
```

Tanpa file tersebut, build release kembali memakai debug key supaya tetap bisa dipasang.

### Rilis otomatis (OTA)

Nomor versi dibaca dari `version.properties`. Setiap push ke `main` yang menyentuh kode aplikasi
menjalankan `.github/workflows/ota.yml`: versi dinaikkan, `testDebugUnitTest` + `lintDebug` +
`assembleRelease` dijalankan, APK ditandatangani dan disalin ke `ALTOMEDIA/`, lalu `update.json`
dan `SHA256SUMS.txt` diperbarui dan di-commit. HP memeriksa manifest itu tiap 15 menit dan
mengunduh sendiri — tidak ada tombol terbitkan yang perlu ditekan admin. Pemasangan tetap butuh
satu ketukan "Pasang" dari Android, kecuali HP diatur sebagai device owner.

### Tes

```bash
./gradlew testDebugUnitTest    # unit test JVM, tanpa perangkat atau emulator
./gradlew lintDebug            # Android Lint
```

Rangkaian tes menjalankan protokol sungguhan lewat socket lokal dan memeriksa bagian yang mudah
rusak tanpa terlihat:

- `WebServerTest` — halaman HTTP (gzip dan tanpa gzip), 404, penolakan PIN, vektor accept-key
  RFC 6455, frame klien bermasker / panjang 16-bit / terfragmentasi, ping-pong, handshake close,
  1009 untuk pesan kebesaran, serta encoding panjang frame dari server.
- `SpsFixTest` — membangun bitstream SPS lalu mem-parse hasil penulisan ulangnya: batasan
  bitstream ditambahkan, field VUI yang sudah ada tetap utuh, dan input rusak dikembalikan apa
  adanya.
- `DeviceInfoTest` — encoding JSON, termasuk escape yang bila salah akan merusak pesan.

## Struktur proyek

```
app/src/main/
├── java/com/altomedia/adon/
│   ├── MainActivity.kt        # UI Material 3 minimal: status, alamat/PIN, izin, info perangkat
│   ├── GameScreen.kt          # Arena native: beranda, tab Poin/Bonus/Peringkat/Profil, navigasi
│   ├── GamesBoard.kt          # Game papan: Cari Pasangan, Geser Angka, Susun Kata, Ketuk 1-16, Urutan Lampu
│   ├── GamesFast.kt           # Game cepat: Hitung Cepat, Tebak Warna, Tangkap Tupai, Suit Jepang, Deret Logika
│   ├── MiniGame.kt            # Kelas dasar game: halaman, chip statistik, hadiah, dialog hasil
│   ├── GameStore.kt           # XP, koin, level, peringkat, streak harian, misi, rekor pribadi
│   ├── Arena.kt               # Warna, tipe huruf, dan komponen tampilan Arena
│   ├── RemoteService.kt       # AccessibilityService: penanganan perintah, gesture real-time, fallback JPEG
│   ├── CaptureService.kt      # MediaProjection → encoder H.264 perangkat keras (foreground service)
│   ├── ProjectionActivity.kt  # Activity transparan yang meminta izin tangkapan layar
│   ├── WebServer.kt           # Server HTTP + WebSocket (RFC 6455), antrean video per penonton
│   ├── SpsFix.kt              # Penulis ulang SPS H.264 (menambahkan VUI bitstream_restriction)
│   ├── Tls.kt                 # Identitas TLS self-signed di Android Keystore
│   ├── DeviceInfo.kt          # Informasi perangkat + encoder JSON kecil
│   ├── AdminReceiver.kt       # Device admin (kunci layar di Android < 9)
│   └── Prefs.kt               # Port, PIN, alamat LAN
├── assets/index.html          # Klien web remote-control yang disajikan WebServer di LAN
└── res/                       # Layout, tema, konfigurasi aksesibilitas & device admin

app/src/test/java/com/altomedia/adon/   # Unit test JVM (protokol, SPS, JSON, aturan progres Arena)
```

## Protokol WebSocket

Endpoint: `ws://<ponsel>:<port>/ws?k=<PIN>` (atau `wss://<ponsel>:<port+1>/ws?k=<PIN>`).

**Klien → ponsel** (teks):

| Perintah | Arti |
|---|---|
| `V:width,kbps,fps` | Mulai / sesuaikan aliran video (`width` 0 = berhenti) |
| `d:x,y` · `m:x,y` · `u:x,y` | Jari turun / bergerak / naik (koordinat 0–10000 dari layar) |
| `t:x,y` · `l:x,y` · `s:x1,y1,x2,y2,ms` | Ketuk · tahan · geser |
| `a:back\|home\|recents\|notif\|qs\|power\|lock\|shot` | Global action |
| `P` | Tombol power: matikan / bangunkan layar |
| `v:up\|down\|mute` | Volume media |
| `x:text` · `b` · `X` · `e` | Ketik · backspace · kosongkan kolom · Enter |
| `c` | Screenshot resolusi penuh (Android 11+) |
| `i` · `p` | Info perangkat · ping |

**Ponsel → klien:** pesan teks berupa JSON (`{"t":"info",…}`, `{"t":"err","m":…}`).
Pesan biner diawali satu byte tipe:

| Byte | Muatan |
|---|---|
| `3` | Config H.264: `[width:u16][height:u16][SPS+PPS, Annex-B]` |
| `4` | Access unit H.264: `[keyframe:u8][data Annex-B]` |
| `1` | Frame JPEG langsung (fallback tanpa izin tangkapan layar) |
| `2` | Screenshot JPEG resolusi penuh |

## Keamanan

- Akses memerlukan PIN 6 digit (bisa dibuat ulang kapan saja di aplikasi).
- Server hanya mendengarkan di jaringan lokal, dan hanya selama Accessibility Service aktif serta
  **Web server** diaktifkan.
- Lalu lintas `http` biasa **tidak terenkripsi**. Gunakan port HTTPS atau USB (`adb forward`) pada
  jaringan yang tidak sepenuhnya Anda percaya.
- Sertifikat HTTPS bersifat self-signed. Kunci privatnya dibuat di perangkat dan tidak pernah
  keluar dari Android Keystore.
- Jangan pernah mengekspos port ke internet (jangan lakukan port forwarding di router).

## Pemecahan masalah

| Masalah | Solusi |
|---|---|
| Status menunjukkan **Inactive** | Aktifkan ADON di *Settings › Accessibility* (di sebagian ponsel: *Installed apps*). |
| Layar hitam di browser | Ketuk **Start now** di panel atau notifikasi *Izinkan siaran layar*, lalu setujui dialog di ponsel; atau matikan-nyalakan **Screen capture** di aplikasi. |
| "Port busy" | Ganti port di aplikasi (1024–65535). |
| Halaman tidak terbuka | Ponsel dan komputer harus di jaringan yang sama. Sebagian router mengisolasi klien Wi-Fi ("AP isolation"). |
| Service berhenti setelah beberapa saat | Izinkan **Unrestricted battery** dan kunci aplikasi di Recents (MIUI, One UI, ColorOS…). |
| Mengetik tidak berefek | Ketuk dulu kolom teks di ponsel agar mendapat fokus. |
| Tombol power hanya membuka menu (Android < 9) | Berikan izin **Screen lock** di aplikasi. |

## Kontribusi

Issue dan pull request sangat diterima.

1. Fork repositori dan buat branch: `git checkout -b feature/my-change`
2. Jaga aplikasi tetap tanpa dependensi dan ringan, serta ikuti gaya Kotlin yang sudah ada.
3. Build dan uji di perangkat sungguhan: `./gradlew assembleDebug`
4. Buka pull request yang menjelaskan perubahan dan cara Anda mengujinya.

## Dukung proyek

Jika ADON bermanfaat untuk Anda, pertimbangkan untuk mentraktir saya kopi ☕

[![Donate with PayPal](https://img.shields.io/badge/Donate-PayPal-00457C?style=for-the-badge&logo=paypal&logoColor=white)](https://paypal.me/vudinhviet)

Memberi ⭐ pada repositori ini juga membantu orang lain menemukannya.

## Lisensi

Copyright © 2026 Vu Dinh Viet ([@vitvu](https://github.com/vitvu)).

Dirilis di bawah [MIT License](LICENSE). Anda boleh menggunakan, mengubah, dan menyebarkan
perangkat lunak ini selama pemberitahuan hak cipta dan teks lisensi disertakan pada semua salinan
atau bagian besarnya.

*Android adalah merek dagang Google LLC. Proyek ini tidak berafiliasi dengan atau didukung oleh Google.*

- **Riwayat perintah**: setiap perintah punya status `menunggu → dikirim → selesai/gagal`, percobaan otomatis 3x, dan tombol **Ulangi**.
- **Mode hemat & sinkronisasi**: atur interval info/backup, unggah hanya via Wi-Fi, pilih data yang disinkronkan, masa simpan media dan jumlah salinan di HP.
- **Muat berikutnya**: ambil 200 SMS/kontak/media tambahan tanpa menggandakan data lama.
- **Cari & ekspor**: satu kotak pencarian untuk kontak/SMS/galeri/file, plus ekspor CSV per jenis data dan satu dump JSON.
- **Peta perangkat**: semua lokasi terakhir dalam satu peta (Leaflet + OpenStreetMap).
- **Notifikasi panel**: bunyi + notifikasi browser saat perangkat online, baterai ≤ 20%, atau SMS baru (tab panel harus terbuka).
- **Admin & peran**: admin penuh atau hanya-baca lewat node `admins`.
- **Update APK (OTA) otomatis**: setiap push ke `main` membangun versi baru dan memperbarui
  manifest; HP memeriksa tiap 15 menit, mengunduh sendiri, memeriksa SHA-256, lalu membuka
  pemasangan.
