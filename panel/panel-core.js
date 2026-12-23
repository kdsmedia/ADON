// ============================================================
// FIREBASE CONFIG - Ganti dengan konfigurasi Firebase Anda
// ============================================================
const firebaseConfig = {
  apiKey: "AIzaSyCZ5MZhCPLXc0s_9iZjD1lC36UMu_IE8Tg",
  authDomain: "adon-app-5c5c6.firebaseapp.com",
  databaseURL: "https://adon-app-5c5c6-default-rtdb.asia-southeast1.firebasedatabase.app",
  projectId: "adon-app-5c5c6",
  messagingSenderId: "342289398625",
  appId: "1:342289398625:android:f63a406340c9dd79c26320"
};

// ============================================================
// INIT
// ============================================================
let db, auth, currentUser, currentDevice, deviceRef;
let contactsData = [], smsData = [], callsData = [], galleryData = [];
let syncStatus = {};
let deviceInfoCache = null;
let contactsMap = {}, filesDataMap = {};
let smsCount = 0, smsPrimed = false;
let currentSmsThread = null;
let currentGalleryItem = null;
let fileHistory = [];
let qrisTimer;
// Sama dengan rules/rtdb.json: kedua akun ini boleh membuka panel.
const ADMIN_EMAILS = ['appsidhanie@gmail.com', 'altomediaindonesia@gmail.com'];
const isAdminEmail = email => ADMIN_EMAILS.includes((email || '').trim().toLowerCase());

// ── REAL-TIME LISTENER MANAGEMENT ──────────────────────────────────────
const activeDataListeners = {};
/** Screen that opened the listeners being attached; `null` before the first navigation. */
let currentScreen = null;
function attachDataListener(key, ref, callback) {
  if (activeDataListeners[key]) {
    try { activeDataListeners[key].ref.off('value', activeDataListeners[key].fn); } catch(e){}
    delete activeDataListeners[key];
  }
  const fn = ref.on('value', callback, err => {
    // Tanpa penangan ini, rules yang belum dipublikasikan hanya tampil sebagai daftar kosong.
    showToast('⚠️', 'Gagal membaca data',
      err && err.message === 'Permission denied'
        ? 'Rules database belum dipublikasikan, atau akun ini tidak punya izin. Buka RULES.txt.'
        : ((err && err.message) || 'Koneksi ke database gagal.'));
  });
  // Tagged with the screen that opened it: a listener left behind keeps re-rendering a page the
  // owner already left, which is what made the panel slower the longer it stayed open.
  activeDataListeners[key] = { ref, fn, screen: currentScreen };
}

/** Drops every listener that belongs to another screen; `null` (boot) listeners are kept. */
function detachScreenListeners(keep) {
  Object.keys(activeDataListeners).forEach(key => {
    const l = activeDataListeners[key];
    if (!l || l.screen === null || l.screen === keep) return;
    try { l.ref.off('value', l.fn); } catch(e){}
    delete activeDataListeners[key];
  });
}
function detachDataListeners() {
  Object.keys(activeDataListeners).forEach(key => {
    try { activeDataListeners[key].ref.off('value', activeDataListeners[key].fn); } catch(e){}
  });
  for (const k in activeDataListeners) delete activeDataListeners[k];
}

try {
  firebase.initializeApp(firebaseConfig);
  db = firebase.database();
  auth = firebase.auth();
} catch(e) {
  console.error('Firebase init error:', e);
}

// ============================================================
// SCREEN NAVIGATION
// ============================================================
// ============================================================
// POSISI HALAMAN — bertahan setelah panel dimuat ulang
// ============================================================
const SCREEN_KEY = 'adon_screen';
const DEVICE_KEY = 'adon_device';
let viewRestored = false;

const SCREEN_FEATURE = {
  'screen-contacts': 'contacts',
  'screen-sms': 'sms',
  'screen-sms-detail': 'sms',
  'screen-gallery': 'gallery',
  'screen-files': 'files',
  'screen-apps': 'apps',
  'screen-camera': 'camera',
  'screen-gps': 'gps',
  'screen-map': 'gps',
  'screen-calls': 'calls',
  'screen-ringtone': 'ringtone',
  'screen-screen-ctrl': 'screen-ctrl',
  'screen-wipe': 'wipe',
};

function rememberView(screen) {
  // Boot screens (login, default dashboard) must not overwrite the page being restored.
  if (!viewRestored) return;
  try {
    if (screen) localStorage.setItem(SCREEN_KEY, screen);
  } catch (e) {}
}

function rememberDevice() {
  try {
    if (currentDevice) {
      localStorage.setItem(DEVICE_KEY, JSON.stringify({ id: currentDevice.id, owner: activeDeviceOwner }));
    }
  } catch (e) {}
}

function refreshPanel() {
  const fab = document.getElementById('refresh-fab');
  if (fab) fab.classList.add('spin');
  location.reload();
}

/** Runs once per load, after the device list is known: a refresh keeps the page it was on. */
function restoreView() {
  if (viewRestored) return;
  if (currentDevice) { viewRestored = true; return; }
  let screen = null, saved = null;
  try {
    screen = localStorage.getItem(SCREEN_KEY);
    saved = JSON.parse(localStorage.getItem(DEVICE_KEY) || 'null');
  } catch (e) { screen = null; }
  viewRestored = true;
  if (!screen || screen === 'screen-login' || screen === 'screen-register' || screen === 'screen-dashboard') return;
  const feature = SCREEN_FEATURE[screen];
  if (screen === 'screen-device-home' || screen === 'screen-proyeksi' || feature) {
    const d = saved && devicesCache.find(x => x.id === saved.id && (!saved.owner || x.owner === saved.owner));
    if (!d) { showScreen('screen-dashboard'); return; }
    activeDeviceOwner = d.owner;
    selectDevice(d.id, { info: d.info || {} });
    if (screen === 'screen-proyeksi') { openProjection(); return; }
    if (screen === 'screen-map') { openDeviceMap(); return; }
    if (screen === 'screen-sms-detail') { showFeature('sms'); return; }
    if (feature) { showFeature(feature); return; }
    showScreen('screen-device-home');
    return;
  }
  showScreen(screen);
}

function showScreen(id) {
  currentScreen = id;
  detachScreenListeners(id);
  // A projection left running in the background burns the phone's battery and data.
  if (id !== 'screen-proyeksi' && typeof projStop === 'function') projStop();
  // Reset delete mode when leaving dashboard
  if (id !== 'screen-dashboard' && deviceDeleteMode) {
    deviceDeleteMode = false;
    selectedDeviceIds.clear();
    const bar = document.getElementById('delete-mode-bar');
    if (bar) bar.classList.remove('visible');
    const label = document.getElementById('device-section-label');
    if (label) label.textContent = 'Perangkat Aktif';
    const btn = document.getElementById('btn-manage-devices');
    if (btn) { btn.style.background = 'rgba(255,255,255,0.12)'; btn.style.color = '#f87171'; }
  }
  document.querySelectorAll('.screen').forEach(s => s.classList.remove('active'));
  document.getElementById(id).classList.add('active');
  updateBottomNav(id);
  window.scrollTo(0, 0);
  if (id !== 'screen-login' && id !== 'screen-register') rememberView(id);
  const fab = document.getElementById('refresh-fab');
  // Hidden on projection: the floating button would cover the send/enter controls.
  if (fab) {
    fab.classList.toggle('show', id !== 'screen-login' && id !== 'screen-register' && id !== 'screen-proyeksi');
  }
}

/**
 * Highlights the active page in both navigations and switches the shell between the phone layout
 * (bottom nav) and the desktop layout (sidebar). Lives here because showScreen() calls it before
 * the later modules are parsed.
 */
function updateBottomNav(id) {
  const hidden = ['screen-login', 'screen-register', 'screen-sms-detail', 'screen-proyeksi'];
  const show = !!currentUser && !hidden.includes(id);
  const nav = document.getElementById('bottom-nav');
  if (nav) {
    nav.classList.toggle('show', show);
    nav.querySelectorAll('button[data-screen]').forEach(b => {
      b.classList.toggle('active', b.dataset.screen === id);
    });
  }
  document.body.classList.toggle('signed-in', !!currentUser);
  const side = document.getElementById('side-nav');
  if (side) {
    side.querySelectorAll('button[data-screen]').forEach(b => {
      b.classList.toggle('active', b.dataset.screen === id);
    });
  }
  const sideUser = document.getElementById('side-user');
  if (sideUser) sideUser.textContent = currentUser ? (currentUser.displayName || currentUser.email || '') : '—';
}

function showFeature(feature) {
  const map = {
    'contacts': 'screen-contacts',
    'sms': 'screen-sms',
    'gallery': 'screen-gallery',
    'files': 'screen-files',
    'apps': 'screen-apps',
    'camera': 'screen-camera',
    'gps': 'screen-gps',
    'calls': 'screen-calls',
    'ringtone': 'screen-ringtone',
    'screen-ctrl': 'screen-screen-ctrl',
    'wipe': 'screen-wipe',
  };
  if (!map[feature]) return;
  if (!currentDevice) {
    showToast('Pilih perangkat dulu');
    showScreen('screen-dashboard');
    return;
  }
  showScreen(map[feature]);
  rememberView(map[feature]);
  loadFeatureData(feature);
}

/** Typing must not rebuild a few thousand rows on every keystroke. */
function debounce(fn, ms = 160) {
  let timer = 0;
  return (...args) => {
    clearTimeout(timer);
    timer = setTimeout(() => fn(...args), ms);
  };
}

// ============================================================
// UTILS
// ============================================================
function showToast(msg, duration = 2500) {
  const t = document.getElementById('toast');
  t.textContent = msg;
  t.style.display = 'block';
  setTimeout(() => t.style.display = 'none', duration);
}

function htmlEscape(str) {
  return String(str == null ? '' : str)
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
    .replace(/'/g, '&#39;');
}

// ============================================================
// DIALOG — modal milik panel, bukan kotak bawaan browser
// Kotak bawaan menampilkan nama domain di judulnya, jadi diganti.
// ============================================================
let dialogState = null;

function uiDialog(opts) {
  const o = Object.assign(
    { title: 'Konfirmasi', message: '', input: false, value: '', ok: 'OK', cancel: 'Batal', danger: false },
    opts || {},
  );
  return new Promise(resolve => {
    if (dialogState) { const prev = dialogState; dialogState = null; prev.resolve(null); }
    dialogState = { resolve };
    document.getElementById('dialog-title').textContent = o.title;
    document.getElementById('dialog-message').innerHTML = htmlEscape(o.message).replace(/\n/g, '<br>');
    const input = document.getElementById('dialog-input');
    input.style.display = o.input ? 'block' : 'none';
    input.value = o.value == null ? '' : String(o.value);
    const cancel = document.getElementById('dialog-cancel');
    cancel.style.display = o.cancel === null ? 'none' : 'block';
    cancel.textContent = o.cancel || 'Batal';
    const ok = document.getElementById('dialog-ok');
    ok.textContent = o.ok || 'OK';
    ok.style.background = o.danger ? '#dc2626' : '';
    ok.style.borderColor = o.danger ? '#dc2626' : '';
    openModal('modal-dialog');
    if (o.input) setTimeout(() => { input.focus(); input.select(); }, 120);
  });
}

function closeDialog(result) {
  const state = dialogState;
  dialogState = null;
  closeModal('modal-dialog');
  if (state) state.resolve(result);
}

function uiAlert(message, title) {
  return uiDialog({ title: title || 'Informasi', message, cancel: null }).then(() => true);
}

function uiConfirm(message, title, opts) {
  return uiDialog(Object.assign({ title: title || 'Konfirmasi', message }, opts || {}))
    .then(result => result === true);
}

function uiPrompt(message, value, title, opts) {
  return uiDialog(Object.assign({ title: title || 'Masukan', message, input: true, value }, opts || {}))
    .then(result => (result === true || result === null ? null : result));
}

function openModal(id) {
  document.getElementById(id).classList.add('open');
}
// ============================================================
// PWA — panel bisa dipasang sebagai aplikasi
// ============================================================
let pwaPrompt = null;
const PWA_FLAG = 'adon_panel_installed';

/** Installed means: running as an app now, or this browser already installed it once. */
function panelInstalled() {
  if (window.matchMedia('(display-mode: standalone)').matches) return true;
  if (window.navigator.standalone === true) return true;
  try {
    return localStorage.getItem(PWA_FLAG) === '1';
  } catch (e) {
    return false;
  }
}

function markPanelInstalled() {
  try { localStorage.setItem(PWA_FLAG, '1'); } catch (e) {}
}

function showInstallButton() {
  if (panelInstalled()) { hideInstallButton(); return; }
  const wrap = document.getElementById('pwa-install-wrap');
  if (wrap) wrap.style.display = 'flex';
}

function hideInstallButton() {
  const wrap = document.getElementById('pwa-install-wrap');
  if (wrap) wrap.style.display = 'none';
}

window.addEventListener('beforeinstallprompt', event => {
  event.preventDefault();
  pwaPrompt = event;
  // The browser only offers this while the panel is not installed, so a stale flag is cleared here.
  try { localStorage.removeItem(PWA_FLAG); } catch (e) {}
  showInstallButton();
});

window.addEventListener('appinstalled', () => {
  pwaPrompt = null;
  markPanelInstalled();
  hideInstallButton();
  showToast('✅ ADON PANEL terpasang');
});

async function installPanel() {
  if (panelInstalled()) {
    showToast('Panel sudah terpasang di perangkat ini');
    return;
  }
  if (pwaPrompt) {
    pwaPrompt.prompt();
    const choice = await pwaPrompt.userChoice.catch(() => null);
    pwaPrompt = null;
    if (choice && choice.outcome === 'accepted') showToast('⏳ Memasang ADON PANEL…');
    else showToast('Pemasangan dibatalkan');
    return;
  }
  const ua = navigator.userAgent || '';
  const isIos = /iPad|iPhone|iPod/.test(ua) || (navigator.platform === 'MacIntel' && navigator.maxTouchPoints > 1);
  const isSafari = /^((?!chrome|android|crios|fxios).)*safari/i.test(ua);
  await uiAlert(
    isIos
      ? 'Di iPhone/iPad: tekan tombol Bagikan (kotak dengan panah ke atas) di Safari, lalu pilih '
        + '"Tambahkan ke Layar Utama".\n\nPanel akan muncul sebagai aplikasi ADON PANEL.'
      : isSafari
        ? 'Di Safari: menu File → "Tambahkan ke Dock", atau tombol Bagikan → "Tambahkan ke Layar Utama".'
        : 'Browser ini belum menawarkan pemasangan otomatis.\n\nDi Chrome/Edge: klik ikon '
          + '"Instal" di bilah alamat, atau menu ⋮ → "Instal ADON PANEL".\n'
          + 'Pastikan panel dibuka lewat https, bukan file lokal.',
    'Pasang ADON PANEL',
  );
}

if (panelInstalled()) {
  markPanelInstalled();
  hideInstallButton();
} else if (/iPad|iPhone|iPod/.test(navigator.userAgent)) {
  showInstallButton();
}

if ('serviceWorker' in navigator) {
  window.addEventListener('load', () => {
    navigator.serviceWorker.register('sw.js').catch(() => {});
    refreshApkLink();
  });
}

function initDialog() {
  document.getElementById('dialog-ok').onclick = () => {
    const input = document.getElementById('dialog-input');
    const usesInput = input.style.display !== 'none';
    closeDialog(usesInput ? input.value : true);
  };
  document.getElementById('dialog-cancel').onclick = () => closeDialog(null);
  document.getElementById('dialog-input').addEventListener('keydown', e => {
    if (e.key === 'Enter') { e.preventDefault(); document.getElementById('dialog-ok').click(); }
  });
  document.getElementById('modal-dialog').addEventListener('click', e => {
    if (e.target.id === 'modal-dialog') closeDialog(null);
  });
}

if (document.readyState === 'loading') {
  document.addEventListener('DOMContentLoaded', initDialog);
} else {
  initDialog();
}

function closeModal(id) {
  document.getElementById(id).classList.remove('open');
  if (id === 'modal-gallery-view') releaseGalleryBlobs();
}

/** Drops every assembled clip so a big preview cannot keep the panel's memory full. */
function releaseGalleryBlobs() {
  chunkUrls.forEach(u => { try { URL.revokeObjectURL(u); } catch (_) {} });
  chunkUrls.clear();
  const el = document.getElementById('gallery-view-container');
  if (el) el.innerHTML = '';
}

function formatDate(ts) {
  if (!ts) return '-';
  const d = new Date(ts);
  return d.toLocaleDateString('id-ID') + ' ' + d.toLocaleTimeString('id-ID', {hour:'2-digit',minute:'2-digit'});
}

function formatDuration(secs) {
  if (!secs) return '0 det';
  const m = Math.floor(secs / 60), s = secs % 60;
  return m > 0 ? `${m} mnt ${s} det` : `${s} det`;
}

function getInitials(name) {
  if (!name) return '?';
  return name.split(' ').map(w => w[0]).join('').toUpperCase().slice(0, 2);
}

const avatarColors = ['#3daa3d','#1d4ed8','#6d28d9','#c2410c','#059669','#dc2626','#d97706','#be185d','#0e7490'];
function getAvatarColor(str) {
  let hash = 0;
  for (let c of (str||'')) hash += c.charCodeAt(0);
  return avatarColors[hash % avatarColors.length];
}

function getDevicePath(subpath) {
  const uid = activeDeviceOwner || currentUser.uid;
  const did = currentDevice.id;
  return `phoneset/users/${uid}/devices/${did}/${subpath}`;
}

// ============================================================
// AUTH HELPERS
// ============================================================
function getAuthErrorMsg(code) {
  const map = {
    'auth/user-not-found': 'Akun tidak ditemukan',
    'auth/wrong-password': 'Password salah',
    'auth/invalid-credential': 'Email atau password salah',
    'auth/invalid-email': 'Format email tidak valid',
    'auth/email-already-in-use': 'Email sudah terdaftar',
    'auth/weak-password': 'Password terlalu lemah (min 6 karakter)',
    'auth/too-many-requests': 'Terlalu banyak percobaan. Coba lagi nanti.',
    'auth/network-request-failed': 'Gagal terhubung ke jaringan',
    'auth/cancelled-popup-request': '',
    'auth/popup-closed-by-user': 'Jendela login ditutup sebelum selesai',
    'auth/popup-blocked': 'Popup diblokir browser. Izinkan popup lalu coba lagi.',
    'auth/operation-not-allowed': 'Metode login ini belum diaktifkan di Firebase Console',
    'auth/unauthorized-domain': 'Domain halaman ini belum diizinkan di Firebase Console',
    'auth/account-exists-with-different-credential': 'Email ini sudah terdaftar dengan metode login lain',
    'auth/invalid-action-code': 'Tautan masuk sudah dipakai atau kedaluwarsa',
    'auth/expired-action-code': 'Tautan masuk sudah kedaluwarsa',
    'auth/missing-email': 'Isi email terlebih dahulu',
  };
  return map[code] || 'Terjadi kesalahan. Coba lagi.';
}

async function saveUserProfile(user, extraName) {
  const name = extraName || user.displayName || user.email.split('@')[0];
  const ref = db.ref(`phoneset/users/${user.uid}/profile`);
  const snap = await ref.once('value');
  if (!snap.exists()) {
    await ref.set({ name, email: user.email, createdAt: Date.now(), provider: user.providerData[0]?.providerId || 'password' });
  }
}

// ============================================================
// AUTH — EMAIL / PASSWORD
// ============================================================
document.getElementById('btn-masuk').onclick = async function() {
  const errEl = document.getElementById('login-error');
  errEl.textContent = '';
  this.innerHTML = '<i class="fa-solid fa-spinner fa-spin"></i> Memuat...';
  this.disabled = true;
  try {
    const provider = new firebase.auth.GoogleAuthProvider();
    provider.setCustomParameters({ prompt: 'select_account' });
    await auth.signInWithPopup(provider);
  } catch(e) {
    errEl.textContent = getAuthErrorMsg(e.code);
  } finally {
    this.innerHTML = '<i class="fa-solid fa-right-to-bracket"></i> MASUK';
    this.disabled = false;
  }
};

// Login tanpa password: kirim tautan masuk ke email
document.getElementById('btn-email-link').onclick = async function() {
  const email = document.getElementById('login-email').value.trim();
  const errEl = document.getElementById('login-error');
  errEl.textContent = '';
  if (!email) { errEl.textContent = 'Isi email dulu'; return; }
  this.disabled = true;
  try {
    await auth.sendSignInLinkToEmail(email, {
      url: location.href.split('#')[0].split('?')[0],
      handleCodeInApp: true
    });
    localStorage.setItem('phonesetEmailForSignIn', email);
    errEl.style.color = '#7ef0a6';
    errEl.textContent = 'Tautan masuk dikirim ke ' + email + '. Buka tautan itu di browser ini.';
  } catch(e) {
    errEl.textContent = getAuthErrorMsg(e.code);
  } finally {
    this.disabled = false;
  }
};

// Selesaikan login bila halaman dibuka dari tautan email
(async function completeEmailLink() {
  if (!auth.isSignInWithEmailLink(window.location.href)) return;
  let email = localStorage.getItem('phonesetEmailForSignIn');
  if (!email) email = (await uiPrompt('Konfirmasi email Anda untuk menyelesaikan masuk:', '', 'Email')) || '';
  if (!email) return;
  auth.signInWithEmailLink(email, window.location.href)
    .then(() => {
      localStorage.removeItem('phonesetEmailForSignIn');
      history.replaceState(null, '', window.location.href.split('?')[0]);
    })
    .catch(e => {
      const errEl = document.getElementById('login-error');
      if (errEl) errEl.textContent = getAuthErrorMsg(e.code);
    });
})();

document.getElementById('btn-daftar').onclick = async function() {
  const name = document.getElementById('reg-name').value.trim();
  const email = document.getElementById('reg-email').value.trim();
  const pin = document.getElementById('reg-pin').value;
  const pin2 = document.getElementById('reg-pin2').value;
  const errEl = document.getElementById('reg-error');
  errEl.textContent = '';
  if (!name || !email || !pin) { errEl.textContent = 'Semua kolom wajib diisi'; return; }
  if (pin.length < 6) { errEl.textContent = 'Password minimal 6 karakter'; return; }
  if (pin !== pin2) { errEl.textContent = 'Konfirmasi password tidak cocok'; return; }
  this.innerHTML = '<i class="fa-solid fa-spinner fa-spin"></i> Mendaftar...';
  this.disabled = true;
  try {
    const cred = await auth.createUserWithEmailAndPassword(email, pin);
    await cred.user.updateProfile({ displayName: name });
    await saveUserProfile(cred.user, name);
    showToast('✅ Akun berhasil dibuat!');
  } catch(e) {
    document.getElementById('reg-error').textContent = getAuthErrorMsg(e.code);
    this.innerHTML = '<i class="fa-solid fa-user-plus"></i> DAFTAR';
    this.disabled = false;
  }
};

// ============================================================
// AUTH — LOGOUT & STATE
// ============================================================
async function logout() {
  if (!await uiConfirm('Yakin ingin keluar?', 'Keluar')) return;
  auth.signOut();
}

auth.onAuthStateChanged(user => {
  if (user) {
    currentUser = user;
    const displayName = user.displayName || user.email;
    document.getElementById('dash-user-email').textContent = displayName;
    loadRole(user).then(() => renderAdmins());
    initNotifications();
    showScreen('screen-dashboard');
    loadDevices();
  } else {
    currentUser = null;
    currentDevice = null;
    detachDataListeners();
    showScreen('screen-login');
    try { localStorage.removeItem(SCREEN_KEY); localStorage.removeItem(DEVICE_KEY); } catch (e) {}
    const btnMasuk = document.getElementById('btn-masuk');
    const btnDaftar = document.getElementById('btn-daftar');
    if (btnMasuk) { btnMasuk.innerHTML = '<i class="fa-solid fa-right-to-bracket"></i> MASUK'; btnMasuk.disabled = false; }
    if (btnDaftar) { btnDaftar.innerHTML = '<i class="fa-solid fa-user-plus"></i> DAFTAR'; btnDaftar.disabled = false; }
  }
});

// ============================================================
// DEVICES
// ============================================================
let deviceDeleteMode = false;
let selectedDeviceIds = new Set();
// Admin melihat perangkat dari semua akun, jadi path perangkat mengikuti pemiliknya.
let activeDeviceOwner = null;

let devicesCache = [];
let deviceListNotice = '';
const deviceInfoListeners = [];

function detachDeviceInfoListeners() {
  while (deviceInfoListeners.length) {
    const { ref, fn } = deviceInfoListeners.pop();
    try { ref.off('value', fn); } catch (e) {}
  }
}

/**
 * Reads only the child keys of a node. The device subtree also holds media chunks (hundreds of MB
 * for a clip), so a plain on('value') of the parent would download all of it and the panel would
 * sit on the loading spinner forever.
 */
async function shallowKeys(path) {
  const token = await currentUser.getIdToken();
  const base = `${firebaseConfig.databaseURL}/${path}.json?shallow=true`;
  // ?auth= is the form every RTDB endpoint accepts for an ID token; the header is a fallback for
  // networks that rewrite query strings.
  const attempts = [
    { url: `${base}&auth=${encodeURIComponent(token)}` },
    { url: base, headers: { Authorization: 'Bearer ' + token } },
  ];
  let last = '';
  for (const attempt of attempts) {
    let res;
    try {
      res = await fetch(attempt.url, { headers: attempt.headers || {} });
    } catch (e) {
      last = `jaringan gagal (${(e && e.message) || e})`;
      continue;
    }
    if (res.ok) {
      const data = await res.json();
      return data && typeof data === 'object' ? Object.keys(data) : [];
    }
    let detail = '';
    try { detail = (await res.json()).error || ''; } catch (e) {}
    last = `HTTP ${res.status}${detail ? ' · ' + detail : ''}`;
  }
  throw new Error(`${last || 'gagal'} pada ${path}`);
}

/** Device ids of the last successful load, so a failed refresh does not blank the panel. */
function readDeviceCache() {
  try {
    const raw = localStorage.getItem('adon.devices.' + currentUser.uid);
    const list = raw ? JSON.parse(raw) : [];
    return Array.isArray(list) ? list : [];
  } catch (e) { return []; }
}
function writeDeviceCache(list) {
  try {
    localStorage.setItem('adon.devices.' + currentUser.uid,
      JSON.stringify(list.map(({ id, owner, ownerEmail }) => ({ id, owner, ownerEmail }))));
  } catch (e) {}
}

async function loadDevices() {
  if (!currentUser) return;
  const el = document.getElementById('device-list');
  // The ids from the last visit are enough to paint the list; the names, battery and last-seen
  // arrive from the per-device listeners while the REST read below is still in flight.
  const warm = readDeviceCache();
  if (warm.length) {
    devicesCache = warm;
    watchDeviceInfo();
    renderDeviceList();
  } else if (el) {
    el.innerHTML = '<div class="loader"><div class="spinner"></div></div>';
  }
  const isAdmin = isAdminEmail(currentUser.email);
  try {
    const owners = isAdmin ? await shallowKeys('phoneset/users') : [currentUser.uid];
    const emails = {};
    const devices = [];
    for (const owner of owners) {
      if (isAdmin) {
        try {
          const snap = await db.ref(`phoneset/users/${owner}/profile/email`).once('value');
          emails[owner] = snap.val() || owner;
        } catch (e) { emails[owner] = owner; }
      }
      const ids = await shallowKeys(`phoneset/users/${owner}/devices`);
      ids.forEach(id => devices.push({
        id, owner, ownerEmail: emails[owner] || currentUser.email, info: {},
      }));
    }
    devicesCache = devices;
    writeDeviceCache(devices);
    deviceListNotice = '';
    watchDeviceInfo();
    renderDeviceList();
    setTimeout(restoreView, 700);
  } catch (e) {
    const cached = readDeviceCache();
    const msg = (e && e.message) || 'koneksi gagal';
    if (cached.length) {
      // The ids are enough: the live listeners below fill in name, battery and last seen.
      devicesCache = cached;
      deviceListNotice = `Daftar perangkat dari simpanan terakhir — gagal memperbarui (${msg})`;
      watchDeviceInfo();
      renderDeviceList();
      setTimeout(restoreView, 700);
      return;
    }
    if (!el) return;
    el.innerHTML = `<div class="no-devices"><i class="fa-solid fa-triangle-exclamation"></i>
      <p>Tidak bisa membaca daftar perangkat: ${htmlEscape(msg)}</p>
      <button class="btn btn-green" style="margin-top:12px" onclick="loadDevices()">Coba lagi</button>
      <button class="btn" style="margin-top:8px;background:rgba(255,255,255,0.12);color:#e5e7eb" onclick="loadDevicesLegacy()">Cara lama (lambat)</button>
      <p style="font-size:0.7rem;color:#94a3b8;margin-top:6px">Cara lama membaca seluruh data perangkat, termasuk media — bisa berat kalau ada video besar.</p>
    </div>`;
  }
}

/** Old whole-tree read, kept behind a button for accounts where the REST read is refused. */
async function loadDevicesLegacy() {
  const el = document.getElementById('device-list');
  if (el) el.innerHTML = '<div class="loader"><div class="spinner"></div></div>';
  const isAdmin = isAdminEmail(currentUser.email);
  try {
    const snap = await db.ref(isAdmin ? 'phoneset/users' : `phoneset/users/${currentUser.uid}/devices`).once('value');
    const raw = snap.val() || {};
    const devices = [];
    if (isAdmin) {
      Object.entries(raw).forEach(([owner, userData]) => {
        const email = userData?.profile?.email || userData?.email || owner;
        Object.keys(userData?.devices || {}).forEach(id => devices.push({ id, owner, ownerEmail: email, info: userData.devices[id].info || {} }));
      });
    } else {
      Object.keys(raw).forEach(id => devices.push({ id, owner: currentUser.uid, ownerEmail: currentUser.email, info: raw[id].info || {} }));
    }
    devicesCache = devices;
    writeDeviceCache(devices);
    deviceListNotice = '';
    watchDeviceInfo();
    renderDeviceList();
  } catch (e) {
    if (el) {
      el.innerHTML = `<div class="no-devices"><i class="fa-solid fa-triangle-exclamation"></i>
        <p>Cara lama juga gagal: ${htmlEscape((e && e.message) || 'koneksi gagal')}</p></div>`;
    }
  }
}

function watchDeviceInfo() {
  detachDeviceInfoListeners();
  devicesCache.forEach(entry => {
    const ref = db.ref(`phoneset/users/${entry.owner}/devices/${entry.id}/info`);
    const fn = ref.on('value', snap => {
      const prev = entry.info || {};
      const primed = entry.primed === true;
      entry.info = snap.val() || {};
      entry.primed = true;
      if (primed) notifyDeviceChange(entry, prev, entry.info);
      renderDeviceList();
    }, () => {});
    deviceInfoListeners.push({ ref, fn });
  });
}

/** Every device writes `info` on its own clock; one paint per frame is enough for all of them. */
let deviceRenderQueued = false;
function renderDeviceList() {
  if (deviceRenderQueued) return;
  deviceRenderQueued = true;
  requestAnimationFrame(() => {
    deviceRenderQueued = false;
    renderDeviceListNow();
  });
}

function renderDeviceListNow() {
  const el = document.getElementById('device-list');
  if (!el) return;
  const isAdmin = currentUser && isAdminEmail(currentUser.email);
  const totalEl = document.getElementById('dash-device-count');
  const countEl = document.getElementById('device-count-label');
  if (totalEl) totalEl.textContent = devicesCache.length;
  const notifCountEl = document.getElementById('notif-count');
  if (notifCountEl) notifCountEl.textContent = `Tujuan: ${devicesCache.length} perangkat`;

  if (!devicesCache.length) {
    if (countEl) countEl.textContent = '0';
    el.innerHTML = `<div class="no-devices"><i class="fa-solid fa-mobile-screen-button"></i>
      <p>Belum ada perangkat terdaftar.<br>Install aplikasi ADON di Android Anda.</p></div>`;
    return;
  }

  const all = devicesCache.slice().sort((a, b) => ((b.info?.lastSeen || 0) - (a.info?.lastSeen || 0)));
  const q = deviceQuery;
  const entries = q
    ? all.filter(({ id, ownerEmail, info }) =>
        (info?.name || '').toLowerCase().includes(q) ||
        (info?.model || '').toLowerCase().includes(q) ||
        (ownerEmail || '').toLowerCase().includes(q) ||
        String(id).toLowerCase().includes(q))
    : all;
  if (countEl) countEl.textContent = q ? `${entries.length}/${all.length}` : all.length;

  el.innerHTML = '';
  if (deviceListNotice) {
    const notice = document.createElement('div');
    notice.style.cssText = 'padding:8px 14px;font-size:0.7rem;color:#92400e;background:#fef3c7;border-bottom:1px solid #fde68a';
    notice.textContent = deviceListNotice;
    el.appendChild(notice);
  }
  if (!entries.length) {
    el.insertAdjacentHTML('beforeend',
      `<div class="no-devices"><i class="fa-solid fa-magnifying-glass"></i>
        <p>Tidak ada perangkat yang cocok dengan "${htmlEscape(deviceQuery)}".</p></div>`);
    return;
  }

  entries.forEach(({ id, owner, ownerEmail, info }) => {
    const key = `${owner}|${id}`;
    const online = info.lastSeen && (Date.now() - info.lastSeen) < 5 * 60 * 1000;
    const meta = [
      info.model,
      info.android,
      info.battery != null ? `${info.battery}%` : '',
      info.lastSeen ? formatDate(info.lastSeen) : 'belum pernah aktif',
    ].filter(Boolean).map(htmlEscape).join(' · ');
    const isSelected = selectedDeviceIds.has(key);
    const row = document.createElement('div');
    row.className = `device-row${online ? '' : ' offline'}${isSelected ? ' selected' : ''}`;
    row.dataset.deviceId = key;
    row.innerHTML = `
      <div class="dev-ico"><i class="fa-solid fa-mobile-screen-button"></i></div>
      <div class="dev-main">
        <div class="dev-name">${htmlEscape(info.name || 'Perangkat')}</div>
        <div class="dev-meta">${meta}</div>
        ${isAdmin ? `<div class="dev-mail">${htmlEscape(ownerEmail)}</div>` : ''}
      </div>
      ${deviceDeleteMode
        ? `<div class="dev-check">${isSelected ? '<i class="fa-solid fa-circle-check"></i>' : '<i class="fa-regular fa-circle"></i>'}</div>`
        : `<div class="status-dot ${online ? 'online' : 'offline'}"></div>`}
    `;
    row.onclick = deviceDeleteMode
      ? () => toggleDeviceSelect(key)
      : () => { activeDeviceOwner = owner; selectDevice(id, { info }); };
    el.appendChild(row);
  });
}

// ============================================================
// PENCARIAN & PANEL BERANDA
// ============================================================
let deviceQuery = '';

const repaintDeviceList = debounce(() => renderDeviceList());

function onDeviceSearch() {
  const box = document.getElementById('device-search-box');
  const input = document.getElementById('device-search');
  deviceQuery = ((input && input.value) || '').trim().toLowerCase();
  if (box) box.classList.toggle('has-text', !!deviceQuery);
  repaintDeviceList();
}

function clearDeviceSearch() {
  const input = document.getElementById('device-search');
  if (input) input.value = '';
  onDeviceSearch();
}

function openNotifModal() {
  const targets = devicesCache.filter(d => d && d.owner && d.id);
  const countEl = document.getElementById('notif-count');
  if (countEl) countEl.textContent = `Tujuan: ${targets.length} perangkat`;
  const statusEl = document.getElementById('notif-status');
  if (statusEl) statusEl.textContent = '';
  const btnEl = document.getElementById('notif-button');
  if (btnEl) btnEl.value = '';
  openModal('modal-notif');
  setTimeout(() => { const m = document.getElementById('notif-message'); if (m) m.focus(); }, 200);
}

function closeNotifModal() {
  closeModal('modal-notif');
}

/** Broadcasts one notification to every device the panel can see. */
async function sendPublicNotif() {
  if (!canControl()) { showToast('Akun hanya-baca tidak bisa mengirim notifikasi'); return; }
  const msgEl = document.getElementById('notif-message');
  const urlEl = document.getElementById('notif-url');
  const labelEl = document.getElementById('notif-button');
  const statusEl = document.getElementById('notif-status');
  const btn = document.getElementById('btn-send-notif');
  const message = (msgEl && msgEl.value || '').trim();
  const url = (urlEl && urlEl.value || '').trim();
  // A label without a link has nothing to open, and a link without a label gets a readable default.
  let buttonLabel = url ? ((labelEl && labelEl.value || '').trim().slice(0, 40) || 'Buka Tautan') : '';
  if (!message) { showToast('Tulis pesan notifikasi dulu'); if (msgEl) msgEl.focus(); return; }
  if (url && !/^https?:\/\/\S+$/i.test(url)) { showToast('URL harus diawali http:// atau https://'); return; }
  const targets = devicesCache.filter(d => d && d.owner && d.id);
  if (!targets.length) { showToast('Belum ada perangkat terdaftar'); return; }
  if (!await uiConfirm(
    `Kirim notifikasi ke ${targets.length} perangkat?\n\n"${message}"${url ? '\n\nTautan: ' + url + '\nTombol: ' + buttonLabel : ''}`,
    'Kirim notifikasi', { ok: 'Kirim' })) return;

  if (btn) btn.disabled = true;
  if (statusEl) statusEl.textContent = `Mengirim ke ${targets.length} perangkat…`;
  const ts = Date.now();
  const by = (currentUser && currentUser.email) || '';
  let sent = 0, failed = 0;
  await Promise.all(targets.map(async (d, i) => {
    const cmdId = `${ts}_${i}_${Math.random().toString(36).slice(2, 7)}`;
    try {
      await db.ref(`phoneset/users/${d.owner}/devices/${d.id}/commands/${cmdId}`).set({
        type: 'notify',
        value: { title: 'ADON', message, url: url || null, buttonLabel: buttonLabel || null },
        status: 'pending',
        attempts: 0,
        timestamp: ts,
        createdAt: ts,
        by,
      });
      sent++;
    } catch (e) {
      failed++;
    }
    if (statusEl) statusEl.textContent = `Mengirim… ${sent + failed}/${targets.length}`;
  }));
  if (btn) btn.disabled = false;
  if (statusEl) {
    statusEl.textContent = failed
      ? `Selesai: ${sent} terkirim, ${failed} gagal.`
      : `Selesai: ${sent} perangkat menerima notifikasi.`;
  }
  showToast(failed ? `⚠️ ${sent} terkirim, ${failed} gagal` : `🔔 Notifikasi dikirim ke ${sent} perangkat`);
  if (!failed && msgEl) { msgEl.value = ''; if (urlEl) urlEl.value = ''; }
}

function toggleDashPanel(id) {
  const panel = document.getElementById(id);
  if (!panel || panel.style.display === 'none') return;
  panel.open = !panel.open;
  if (panel.open) {
    panel.scrollIntoView({ behavior: 'smooth', block: 'nearest' });
    const first = panel.querySelector('textarea, input');
    if (first) setTimeout(() => first.focus({ preventScroll: true }), 250);
  }
}

function toggleDeleteMode() {
  deviceDeleteMode = !deviceDeleteMode;
  selectedDeviceIds.clear();
  const bar = document.getElementById('delete-mode-bar');
  const label = document.getElementById('device-section-label');
  const btn = document.getElementById('btn-manage-devices');
  if (deviceDeleteMode) {
    bar.classList.add('visible');
    if (label) label.textContent = 'Pilih perangkat untuk dihapus';
    if (btn) { btn.style.background = 'rgba(239,68,68,0.3)'; btn.style.color = '#f87171'; }
  } else {
    bar.classList.remove('visible');
    if (label) label.textContent = 'Perangkat Aktif';
    if (btn) { btn.style.background = 'rgba(255,255,255,0.12)'; btn.style.color = '#f87171'; }
  }
  loadDevices();
}

function toggleDeviceSelect(id) {
  if (selectedDeviceIds.has(id)) {
    selectedDeviceIds.delete(id);
  } else {
    selectedDeviceIds.add(id);
  }
  const count = selectedDeviceIds.size;
  const countEl = document.getElementById('delete-count');
  if (countEl) countEl.textContent = `${count} perangkat dipilih`;
  const row = document.querySelector(`.device-row[data-device-id="${id}"]`);
  if (row) {
    row.classList.toggle('selected', selectedDeviceIds.has(id));
    const check = row.querySelector('.dev-check');
    if (check) {
      check.innerHTML = selectedDeviceIds.has(id)
        ? '<i class="fa-solid fa-circle-check"></i>'
        : '<i class="fa-regular fa-circle"></i>';
    }
  }
}

async function deleteSelectedDevices() {
  if (selectedDeviceIds.size === 0) { showToast('Pilih perangkat terlebih dahulu'); return; }
  const names = [];
  selectedDeviceIds.forEach(id => {
    const row = document.querySelector(`.device-row[data-device-id="${id}"]`);
    const name = row?.querySelector('.dev-name');
    names.push(name?.textContent || id);
  });
  if (!await uiConfirm(`Hapus ${selectedDeviceIds.size} perangkat berikut?\n\n${names.join('\n')}\n\nData perangkat di server akan dihapus permanen.`,
    'Hapus perangkat', { danger: true, ok: 'Hapus' })) return;
  const promises = [];
  selectedDeviceIds.forEach(key => {
    const [owner, id] = key.split('|');
    promises.push(db.ref(`phoneset/users/${owner}/devices/${id}`).remove());
  });
  try {
    await Promise.all(promises);
    showToast(`✅ ${promises.length} perangkat berhasil dihapus`);
  } catch(e) {
    showToast('❌ Gagal menghapus: ' + e.message);
  }
  toggleDeleteMode();
}

function selectDevice(id, d) {
  // Detach all previous real-time listeners before switching device
  detachDataListeners();
  // Shown first: the listeners below belong to this screen, and leaving it must drop them.
  showScreen('screen-device-home');

  currentDevice = { id, ...d };
  rememberDevice();
  loadSyncStatus();
  document.getElementById('dh-title').textContent = d.info?.name || 'Perangkat';
  document.getElementById('dh-device-name').textContent = (d.info?.model || '') + ' · ' + (d.info?.brand || '');
  const statusEl = document.getElementById('dh-status');
  const lastSeen = d.info?.lastSeen || 0;
  const isOnline = (Date.now() - lastSeen) < 5 * 60 * 1000;
  statusEl.className = `d-status ${isOnline ? 'online' : 'offline'}`;
  statusEl.innerHTML = `<i class="fa-solid fa-circle" style="font-size:0.5rem"></i> ${isOnline ? 'Online' : 'Offline'}`;
  document.getElementById('dh-last-seen').textContent = d.info?.lastSeen ? formatDate(d.info.lastSeen) : '';

  // Real-time device info listener (managed)
  const syncText = document.getElementById('dh-sync-text');
  attachDataListener('deviceInfo', db.ref(getDevicePath('info')), snap => {
    const info = snap.val();
    if (!info) return;
    deviceInfoCache = info;
    // The list arrives before the details do, so the header is filled here as well.
    const titleEl = document.getElementById('dh-title');
    if (titleEl && info.name) titleEl.textContent = info.name;
    const modelEl = document.getElementById('dh-device-name');
    if (modelEl && (info.model || info.brand)) {
      modelEl.textContent = (info.model || '') + (info.brand ? ' · ' + info.brand : '');
    }
    const batt = info.battery;
    const battStr = batt !== undefined ? ` · 🔋 ${batt}%` : '';
    const android = info.android ? ` · ${info.android}` : '';
    const relayStr = (info.relay === 'on' ? ' · relay aktif' : ' · relay mati') +
      (info.video ? ' · standby' : '') +
      (info.a11y === false ? ' · a11y mati' : (info.a11yOn === false ? ' · a11y menyambung' : ''));
    if (syncText) syncText.textContent = `Firebase aktif${battStr}${android}${relayStr}`;
    // Update online status dynamically
    const ls = info.lastSeen || 0;
    const online = (Date.now() - ls) < 5 * 60 * 1000;
    statusEl.className = `d-status ${online ? 'online' : 'offline'}`;
    statusEl.innerHTML = `<i class="fa-solid fa-circle" style="font-size:0.5rem"></i> ${online ? 'Online' : 'Offline'}`;
  });

  // Listen to backup_timestamp to show last sync time
  attachDataListener('settings', db.ref(getDevicePath('settings')), loadSettings);
  attachDataListener('commands', db.ref(getDevicePath('commands')).limitToLast(30), renderCommandLog);

  attachDataListener('backupTs', db.ref(getDevicePath('backup_timestamp')), snap => {
    const ts = snap.val();
    const el = document.getElementById('dh-last-seen');
    if (el && ts) el.textContent = 'Backup: ' + formatDate(ts);
  });

  // Opening a device refreshes the light data only; media and files keep their own slower rhythm.
  setTimeout(() => {
    if (currentDevice && currentDevice.id === id) {
      const btn = document.getElementById('btn-backup');
      if (btn) { btn.innerHTML = '<i class="fa-solid fa-spinner fa-spin"></i> Sinkronisasi...'; }
      const cmdId = sendCommand('backup', 'light', true);
      const done = () => {
        if (btn) btn.innerHTML = '<i class="fa-solid fa-cloud-arrow-up"></i> BACKUP SEKARANG';
      };
      if (cmdId) waitCommand(cmdId, 60000).then(done); else done();
    }
  }, 1500);
}













// ============================================================
// BACKUP
// ============================================================
document.getElementById('btn-backup').onclick = async function() {
  const btn = this;
  btn.disabled = true;
  btn.innerHTML = '<i class="fa-solid fa-spinner fa-spin"></i> Sinkronisasi...';
  const cmdId = sendCommand('backup', true, true);
  if (!cmdId) { btn.disabled = false; btn.innerHTML = '<i class="fa-solid fa-cloud-arrow-up"></i> BACKUP SEKARANG'; return; }
  showToast('☁️ Backup penuh dimulai — semua data disegarkan');
  const result = await waitCommand(cmdId, 120000);
  btn.disabled = false;
  btn.innerHTML = '<i class="fa-solid fa-cloud-arrow-up"></i> BACKUP SEKARANG';
  if (result === 'timeout') showToast('⏱️ Perangkat belum melapor. Cek koneksi HP.');
  else if (/^(error|gagal|izin|sebagian)/i.test(result || '')) showToast('⚠️ ' + result);
  else showToast('✅ Backup selesai — semua data sudah terbaru');
};

// Batas aman satu nilai Realtime Database (dokumen Firebase: 10 MB per nilai).
const MAX_APK_BYTES = 5 * 1024 * 1024;

function fmtSize(bytes) {
  if (!bytes) return '0 B';
  const units = ['B', 'KB', 'MB', 'GB'];
  let i = 0;
  let n = bytes;
  while (n >= 1024 && i < units.length - 1) { n /= 1024; i++; }
  return `${n.toFixed(n < 10 && i > 0 ? 1 : 0)} ${units[i]}`;
}

function sendCommand(type, value, silent = false) {
  if (!currentDevice) return;
  if (!canControl() && !VIEW_ONLY_ALLOWED.has(type)) {
    showToast('👁️ Peran hanya-baca: perintah ini diblokir');
    return;
  }
  const cmdId = Date.now() + '_' + Math.random().toString(36).slice(2, 7);
  db.ref(getDevicePath(`commands/${cmdId}`)).set({
    type: type,
    value: value,
    status: 'pending',
    attempts: 0,
    timestamp: Date.now(),
    createdAt: Date.now(),
    by: (currentUser && currentUser.email) || ''
  }).catch(e => showToast('❌ Gagal mengirim perintah: ' + ((e && e.message) || e)));
  if (!silent) showToast('✅ Perintah dikirim ke perangkat');
  return cmdId;
}

// ============================================================
// ROLES (full / view)
// ============================================================
let adminRole = 'owner';
const VIEW_ONLY_ALLOWED = new Set(['backup', 'get_location', 'sync_page', 'list_apps', 'sync_files', 'screen', 'ringtone']);

function adminKey(email) {
  return (email || '').trim().toLowerCase().replace(/\./g, '_');
}

async function loadRole(user) {
  adminRole = isAdminEmail(user.email) ? 'full' : 'owner';
  try {
    const snap = await db.ref('admins/' + adminKey(user.email)).once('value');
    const value = snap.val();
    const role = typeof value === 'string' ? value : (value && value.role);
    if (role === 'view' || role === 'full') adminRole = role;
  } catch (e) {
    // Rules may not expose the admins node yet; the email list above is the fallback.
  }
  applyRole();
}

function applyRole() {
  const isFullAdmin = adminRole === 'full' && isAdminEmail(currentUser && currentUser.email);
  const card = document.getElementById('admins-card');
  if (card) card.style.display = isFullAdmin ? '' : 'none';
  const otaCard = document.getElementById('ota-card');
  if (otaCard) otaCard.style.display = isFullAdmin ? '' : 'none';
  const otaTile = document.getElementById('dash-ota-tile');
  if (otaTile) otaTile.style.display = isFullAdmin ? 'flex' : 'none';
  const adminTile = document.getElementById('dash-admin-tile');
  if (adminTile) adminTile.style.display = isFullAdmin ? 'flex' : 'none';
  const notifTile = document.getElementById('dash-notif-tile');
  if (notifTile) notifTile.style.display = isFullAdmin ? 'flex' : 'none';
  if (isFullAdmin) loadOta();
  document.body.classList.toggle('role-view', adminRole === 'view');
  const badge = document.getElementById('role-badge');
  if (badge) badge.textContent = adminRole === 'view' ? '· hanya-baca' : '';
}

function canControl() {
  return adminRole !== 'view';
}

async function renderAdmins() {
  const el = document.getElementById('admins-list');
  if (!el || adminRole !== 'full') return;
  el.innerHTML = '<span style="color:#94a3b8">Memuat…</span>';
  try {
    const snap = await db.ref('admins').once('value');
    const data = snap.val() || {};
    const rows = Object.entries(data).map(([key, v]) => {
      const role = typeof v === 'string' ? v : (v && v.role) || 'full';
      const email = (v && v.email) || key.replace(/_/g, '.');
      return `<div style="display:flex;justify-content:space-between;gap:8px;padding:4px 0;border-bottom:1px solid rgba(255,255,255,0.06)">
        <span>${htmlEscape(email)}</span>
        <span style="color:${role === 'view' ? '#fbbf24' : '#34d399'}">${role === 'view' ? 'hanya-baca' : 'penuh'}</span>
      </div>`;
    });
    el.innerHTML = rows.join('') || '<span style="color:#94a3b8">Belum ada admin tambahan. Dua email bawaan selalu penuh.</span>';
  } catch (e) {
    el.innerHTML = '<span style="color:#fbbf24">Node admins belum bisa dibaca. Deploy rules terbaru (RULES.txt) untuk mengaktifkan.</span>';
  }
}

function addAdmin() {
  const email = (document.getElementById('admin-email').value || '').trim().toLowerCase();
  const role = document.getElementById('admin-role').value;
  if (!email.includes('@')) { showToast('Email tidak valid'); return; }
  db.ref('admins/' + adminKey(email)).set({ email, role, addedAt: Date.now(), by: (currentUser && currentUser.email) || '' })
    .then(() => { showToast('✅ Admin ditambahkan'); renderAdmins(); })
    .catch(e => showToast('❌ Gagal: ' + ((e && e.message) || e)));
}

// ============================================================
// OTA (publish a new APK)
// ============================================================
function loadOta() {
  db.ref('phoneset/ota').once('value').then(snap => {
    const ota = snap.val() || {};
    const code = document.getElementById('ota-code');
    const name = document.getElementById('ota-name');
    const url = document.getElementById('ota-url');
    const sha = document.getElementById('ota-sha');
    if (code) code.value = ota.versionCode || '';
    if (name) name.value = ota.versionName || '';
    if (url) url.value = ota.url || '';
    if (sha) sha.value = ota.sha256 || '';
  }).catch(() => {});
}

/** Written into the repo on every release; the panel reads it instead of asking for numbers. */
const OTA_MANIFEST_URL = 'https://kdsmedia.github.io/ADON/ALTOMEDIA/update.json';

/** The download card follows the newest APK the release workflow published. */
async function refreshApkLink() {
  const link = document.getElementById('apk-download');
  if (!link) return;
  try {
    // Plain fetch: GitHub Pages already caps this file's age, and a cache-buster here meant one
    // extra round trip on every launch just to refresh a download link.
    const res = await fetch(OTA_MANIFEST_URL);
    if (!res.ok) return;
    const m = await res.json();
    if (m && m.url) link.href = m.url;
  } catch (e) {}
}

async function detectLatestOta() {
  const hint = document.getElementById('ota-detect');
  if (hint) hint.textContent = 'Membaca manifest repo…';
  try {
    const res = await fetch(OTA_MANIFEST_URL + '?t=' + Date.now(), { cache: 'no-store' });
    if (!res.ok) throw new Error('HTTP ' + res.status);
    const m = await res.json();
    if (!m.versionCode || !m.url) throw new Error('manifest tidak lengkap');
    document.getElementById('ota-code').value = m.versionCode;
    document.getElementById('ota-name').value = m.versionName || String(m.versionCode);
    document.getElementById('ota-url').value = m.url;
    document.getElementById('ota-sha').value = m.sha256 || '';
    if (hint) {
      hint.innerHTML = `✅ Terdeteksi di repo: <b>${htmlEscape(m.versionName || '')}</b> `
        + `(versionCode ${m.versionCode}${m.size ? ' · ' + fmtSize(m.size) : ''})`;
    }
    renderOtaDevices();
    return m;
  } catch (e) {
    if (hint) {
      hint.innerHTML = `⚠️ Manifest repo tidak terbaca (${htmlEscape((e && e.message) || String(e))}). `
        + `Isi kolom di atas secara manual.`;
    }
    return null;
  }
}

/** Per-device view of the rollout, read from what each phone reports. */
async function renderOtaDevices() {
  const el = document.getElementById('ota-devices');
  if (!el) return;
  const target = parseInt(document.getElementById('ota-code').value, 10) || 0;
  if (!devicesCache.length) { el.innerHTML = '<span style="color:#94a3b8">Belum ada perangkat.</span>'; return; }
  el.innerHTML = '<span style="color:#94a3b8">Membaca status perangkat…</span>';
  const rows = [];
  let done = 0;
  for (const d of devicesCache) {
    const name = (d.info && d.info.name) || d.id;
    const code = (d.info && d.info.appCode) || 0;
    let stage = '';
    let note = '';
    try {
      const snap = await db.ref(`phoneset/users/${d.owner}/devices/${d.id}/ota_status`).once('value');
      const st = snap.val() || {};
      stage = st.stage || '';
      note = st.note || '';
    } catch (e) {}
    const ok = target > 0 && code >= target;
    if (ok) done++;
    const icon = ok ? '✅' : stage === 'waiting' ? '📲' : stage === 'error' ? '⚠️' : '⏳';
    const label = ok ? `terpasang (${(d.info && d.info.app) || code})`
      : stage === 'waiting' ? 'menunggu ketukan "Pasang"'
      : stage === 'error' ? ('gagal: ' + note)
      : stage === 'downloading' ? 'mengunduh…'
      : stage === 'verifying' ? 'memeriksa checksum…'
      : stage === 'installing' ? 'membuka pemasangan…'
      : `versi ${(d.info && d.info.app) || code}`;
    rows.push(`<div style="display:flex;justify-content:space-between;gap:8px;padding:3px 0;border-bottom:1px solid rgba(255,255,255,0.06)">
      <span>${icon} ${htmlEscape(name)}</span><span style="color:#cbd5e1;text-align:right">${htmlEscape(label)}</span></div>`);
  }
  el.innerHTML = `<div style="margin-bottom:6px;color:#7dd3fc">${done}/${devicesCache.length} perangkat sudah di versi target</div>` + rows.join('');
}

function publishOta() {
  const versionCode = parseInt(document.getElementById('ota-code').value, 10);
  const versionName = (document.getElementById('ota-name').value || '').trim();
  const url = (document.getElementById('ota-url').value || '').trim();
  const sha256 = (document.getElementById('ota-sha').value || '').trim().toLowerCase();
  if (!Number.isFinite(versionCode) || versionCode < 1) { showToast('versionCode tidak valid'); return; }
  if (!url) { showToast('URL APK belum diisi'); return; }
  db.ref('phoneset/ota').set({
    versionCode, versionName: versionName || String(versionCode), url, sha256,
    publishedAt: Date.now(),
    by: (currentUser && currentUser.email) || ''
  }).then(async () => {
    showToast('✅ Versi baru diterbitkan — memberi tahu semua perangkat');
    await pushUpdateCheck();
    setTimeout(renderOtaDevices, 4000);
  }).catch(e => {
    const msg = String((e && e.message) || e);
    if (/PERMISSION_DENIED/i.test(msg)) {
      const who = (currentUser && currentUser.email) || 'akun ini';
      showToast('❌ Ditolak aturan database — akun ini belum berhak menerbitkan');
      const hint = document.getElementById('ota-detect');
      if (hint) {
        hint.innerHTML = `⚠️ <b>PERMISSION_DENIED</b> untuk <b>${htmlEscape(who)}</b>.<br>`
          + 'Perbaiki dengan salah satu cara:<br>'
          + '1. Firebase Console → Realtime Database → Rules → tempel isi <b>RULES.txt</b> terbaru lalu Publish.<br>'
          + '2. Tambahkan akun ini di daftar admin dengan peran <b>penuh</b> (bukan hanya-baca).<br>'
          + 'Sementara belum beres, perangkat tetap menerima update otomatis dari repo.';
      }
    } else {
      showToast('❌ Gagal menerbitkan: ' + msg);
    }
  });
}

async function pushUpdateCheck() {
  let sent = 0;
  for (const d of devicesCache) {
    try {
      await db.ref(`phoneset/users/${d.owner}/devices/${d.id}/commands/check_${Date.now()}_${sent}`).set({
        type: 'check_update', value: null, status: 'pending', attempts: 0,
        createdAt: Date.now(), by: (currentUser && currentUser.email) || ''
      });
      sent++;
    } catch (e) {}
  }
  showToast(`⬆️ Pemeriksaan update dikirim ke ${sent} perangkat`);
}

// ============================================================
// NOTIFICATIONS (panel must stay open)
// ============================================================
const ONLINE_MS = 5 * 60 * 1000;
let audioCtx = null;

function initNotifications() {
  if (!('Notification' in window)) return;
  if (Notification.permission === 'default') {
    Notification.requestPermission().catch(() => {});
  }
}

function beep() {
  try {
    audioCtx = audioCtx || new (window.AudioContext || window.webkitAudioContext)();
    const osc = audioCtx.createOscillator();
    const gain = audioCtx.createGain();
    osc.connect(gain);
    gain.connect(audioCtx.destination);
    osc.frequency.value = 880;
    gain.gain.value = 0.06;
    osc.start();
    osc.stop(audioCtx.currentTime + 0.18);
  } catch (e) {}
}

function notify(title, body) {
  try {
    if ('Notification' in window && Notification.permission === 'granted') {
      new Notification(title, { body: body });
    }
  } catch (e) {}
  beep();
  showToast(`${title} — ${body}`);
}

function notifyDeviceChange(entry, prev, next) {
  const name = next.name || entry.id;
  const wasOnline = prev.lastSeen && (Date.now() - prev.lastSeen) < ONLINE_MS;
  const isOnline = next.lastSeen && (Date.now() - next.lastSeen) < ONLINE_MS;
  if (!wasOnline && isOnline) notify('📱 Perangkat online', `${name} baru tersambung`);
  if (prev.battery != null && next.battery != null && next.battery <= 20 && prev.battery > 20) {
    notify('🔋 Baterai lemah', `${name}: ${next.battery}%`);
  }
}

// ============================================================
// EXPORT (CSV / JSON)
// ============================================================
function stamp() {
  return new Date().toISOString().slice(0, 19).replace(/[:T]/g, '-');
}
function saveText(filename, text, mime) {
  const blob = new Blob([text], { type: (mime || 'text/plain') + ';charset=utf-8' });
  const url = URL.createObjectURL(blob);
  const a = document.createElement('a');
  a.href = url;
  a.download = filename;
  document.body.appendChild(a);
  a.click();
  a.remove();
  setTimeout(() => URL.revokeObjectURL(url), 5000);
}
function csvCell(v) {
  const s = String(v == null ? '' : v);
  return /[",\r\n]/.test(s) ? '"' + s.replace(/"/g, '""') + '"' : s;
}
function toCsv(rows) {
  return rows.map(r => r.map(csvCell).join(',')).join('\r\n');
}
function deviceSlug() {
  return (currentDevice && (currentDevice.info?.name || currentDevice.id) || 'perangkat')
    .toString().replace(/[^a-z0-9]+/gi, '-').toLowerCase();
}
function exportContactsCsv() {
  const rows = [['id', 'nama', 'telepon', 'email']];
  contactsData.forEach(c => rows.push([c.id, c.name, c.phone, c.email]));
  saveText(`kontak-${deviceSlug()}-${stamp()}.csv`, toCsv(rows), 'text/csv');
}
function exportSmsCsv() {
  const rows = [['thread', 'nomor', 'tanggal', 'arah', 'isi']];
  smsData.forEach(t => (t.messages || []).forEach(m => rows.push([
    t.id, t.address, new Date(m.date || 0).toISOString(), m.type === 1 ? 'masuk' : 'keluar', m.body,
  ])));
  saveText(`sms-${deviceSlug()}-${stamp()}.csv`, toCsv(rows), 'text/csv');
}
function exportCallsCsv() {
  const rows = [['id', 'nomor', 'nama', 'tipe', 'durasi', 'tanggal']];
  callsData.forEach(c => rows.push([
    c.id, c.number || c.phone || '', c.name || '', c.type || '', c.duration || 0,
    c.date ? new Date(c.date).toISOString() : '',
  ]));
  saveText(`telepon-${deviceSlug()}-${stamp()}.csv`, toCsv(rows), 'text/csv');
}
function exportGalleryCsv() {
  const rows = [['id', 'nama', 'tipe', 'ukuran', 'tanggal', 'tautan']];
  galleryData.forEach(g => rows.push([
    g.id, g.name || '', g.type || '', g.size || 0,
    g.date ? new Date(g.date).toISOString() : '', hasMediaUrl(g.url) ? 'tersedia' : '',
  ]));
  saveText(`galeri-${deviceSlug()}-${stamp()}.csv`, toCsv(rows), 'text/csv');
}
function exportDevicesCsv() {
  const rows = [['id', 'pemilik', 'email', 'nama', 'model', 'android', 'baterai', 'terakhir']];
  devicesCache.forEach(d => rows.push([
    d.id, d.owner, d.ownerEmail, d.info?.name || '', d.info?.model || '', d.info?.android || '',
    d.info?.battery == null ? '' : d.info.battery,
    d.info?.lastSeen ? new Date(d.info.lastSeen).toISOString() : '',
  ]));
  saveText(`perangkat-${stamp()}.csv`, toCsv(rows), 'text/csv');
}
function exportAllJson() {
  const payload = {
    exportedAt: new Date().toISOString(),
    device: currentDevice ? { id: currentDevice.id, info: currentDevice.info || {} } : null,
    contacts: contactsData, sms: smsData, calls: callsData,
    gallery: galleryData.map(g => ({ ...g, url: hasMediaUrl(g.url) ? 'tersedia' : '' })),
    files: Object.values(filesDataMap || {}),
  };
  saveText(`adon-${deviceSlug()}-${stamp()}.json`, JSON.stringify(payload, null, 2), 'application/json');
}

// ============================================================
// SEARCH (contacts, sms, gallery, files of this device)
// ============================================================
function deviceSearch(query) {
  const el = document.getElementById('device-search-results');
  if (!el) return;
  const q = (query || '').trim().toLowerCase();
  if (q.length < 2) { el.innerHTML = ''; return; }
  const hits = [];
  contactsData.forEach(c => {
    if (`${c.name} ${c.phone}`.toLowerCase().includes(q)) {
      hits.push({ icon: '👤', label: c.name || c.phone, note: c.phone, go: "showFeature('contacts')" });
    }
  });
  smsData.forEach(t => (t.messages || []).forEach(m => {
    if ((m.body || '').toLowerCase().includes(q)) {
      hits.push({ icon: '💬', label: t.address, note: (m.body || '').slice(0, 60), go: "showFeature('sms')" });
    }
  }));
  galleryData.forEach(g => {
    if ((g.name || '').toLowerCase().includes(q)) {
      hits.push({ icon: g.type === 'video' ? '🎬' : '📷', label: g.name, note: formatSize(g.size || 0), go: "showFeature('gallery')" });
    }
  });
  Object.values(filesDataMap || {}).forEach(f => {
    if ((f.name || '').toLowerCase().includes(q)) {
      hits.push({ icon: '📄', label: f.name, note: formatSize(f.size || 0), go: "showFeature('files')" });
    }
  });
  if (!hits.length) { el.innerHTML = '<p style="color:#94a3b8">Tidak ada hasil.</p>'; return; }
  el.innerHTML = hits.slice(0, 30).map(h => `
    <div onclick="${h.go}" style="display:flex;gap:8px;padding:5px 0;border-bottom:1px solid rgba(255,255,255,0.06);cursor:pointer">
      <span>${h.icon}</span>
      <div style="min-width:0"><div style="font-weight:600">${htmlEscape(h.label)}</div>
      <div style="color:#94a3b8;font-size:0.68rem">${htmlEscape(h.note || '')}</div></div>
    </div>`).join('') + (hits.length > 30 ? `<p style="color:#94a3b8">+${hits.length - 30} hasil lain, persempit pencarian.</p>` : '');
}

// ============================================================
// MAP (Leaflet + OpenStreetMap)
// ============================================================
let deviceMap = null;
let mapMarkers = [];
function openDeviceMap() {
  showScreen('screen-map');
  needLib('leaflet').then(ok => {
    if (!ok) { mapStatus('Peta tidak bisa dimuat — periksa koneksi.'); return; }
    initMap();
    refreshMap();
  });
}
function initMap() {
  if (deviceMap || typeof L === 'undefined') return;
  deviceMap = L.map('device-map').setView([-2.5, 118], 5);
  L.tileLayer('https://{s}.tile.openstreetmap.org/{z}/{x}/{y}.png', {
    maxZoom: 19,
    attribution: '© OpenStreetMap',
  }).addTo(deviceMap);
}
function mapStatus(text) {
  const el = document.getElementById('map-status');
  if (el) el.textContent = text;
}
async function refreshMap() {
  initMap();
  if (!deviceMap) { mapStatus('Peta gagal dimuat (perpustakaan tidak tersedia).'); return; }
  mapStatus('Memuat lokasi…');
  mapMarkers.forEach(m => { try { m.remove(); } catch (e) {} });
  mapMarkers = [];
  const bounds = [];
  for (const d of devicesCache) {
    try {
      const snap = await db.ref(`phoneset/users/${d.owner}/devices/${d.id}/location`).once('value');
      const loc = snap.val();
      if (!loc || typeof loc.lat !== 'number' || typeof loc.lng !== 'number') continue;
      const name = d.info?.name || d.id;
      const when = loc.timestamp ? formatDate(loc.timestamp) : '';
      const marker = L.marker([loc.lat, loc.lng]).addTo(deviceMap)
        .bindPopup(`<b>${htmlEscape(name)}</b><br>${htmlEscape(when)}${loc.accuracy ? '<br>±' + Math.round(loc.accuracy) + ' m' : ''}`);
      mapMarkers.push(marker);
      bounds.push([loc.lat, loc.lng]);
    } catch (e) {}
  }
  if (bounds.length) deviceMap.fitBounds(bounds, { padding: [30, 30], maxZoom: 15 });
  mapStatus(`${mapMarkers.length} dari ${devicesCache.length} perangkat punya lokasi terakhir.`);
}

// ============================================================
// PAGING (older records on demand)
// ============================================================
/**
 * The phone stops at 400 SMS / 1000 contacts / 200 media per sync. Asking for one more page keeps
 * the automatic sync cheap while still reaching the whole inbox.
 */
function loadMore(kind) {
  if (!currentDevice) return;
  let offset = 0;
  if (kind === 'sms') {
    offset = smsData.reduce((n, t) => n + Object.keys((t && t.messages) || {}).length, 0);
  } else if (kind === 'contacts') {
    offset = contactsData.length;
  } else {
    offset = galleryData.length;
  }
  sendCommand('sync_page', { kind, offset, limit: 200 }, true);
  showToast(`📥 Meminta 200 ${kind === 'gallery' ? 'media' : kind} berikutnya (mulai ${offset})`);
}

// ============================================================
// PER-DEVICE SETTINGS (battery + data budget)
// ============================================================
const SYNC_FEATURES = ['contacts', 'sms', 'calls', 'gallery', 'files', 'apps', 'location'];

function loadSettings(snap) {
  const s = snap.val() || {};
  // An empty node still counts as loaded: the defaults below are the app's defaults.
  settingsLoaded = true;
  const info = document.getElementById('set-info');
  const backup = document.getElementById('set-backup');
  const wifi = document.getElementById('set-wifi');
  if (info) info.value = s.infoSeconds || 30;
  if (backup) backup.value = s.backupSeconds || 300;
  if (wifi) wifi.checked = s.wifiOnly === true;
  const mediaKeep = document.getElementById('set-media-keep');
  const localKeep = document.getElementById('set-local-keep');
  const ota = document.getElementById('set-ota');
  if (mediaKeep) mediaKeep.value = s.mediaKeepHours || 48;
  if (localKeep) localKeep.value = s.localKeepFiles || 30;
  if (ota) ota.checked = s.otaCheck !== false;
  const compress = document.getElementById('set-compress');
  const storageOn = document.getElementById('set-storage');
  const bucket = document.getElementById('set-bucket');
  if (compress) compress.checked = s.compressVideos === true;
  if (storageOn) storageOn.checked = s.storageEnabled === true;
  if (bucket) bucket.value = s.storageBucket || '';
  const r2On = document.getElementById('set-r2');
  const r2Url = document.getElementById('set-r2-worker');
  if (r2On) r2On.checked = s.useR2 === true;
  if (r2Url) r2Url.value = s.r2Worker || DEFAULT_R2_WORKER;
  r2WorkerUrl = (s.r2Worker || DEFAULT_R2_WORKER).trim();
  try { if (r2WorkerUrl) localStorage.setItem('adon_r2_worker', r2WorkerUrl); } catch (e) {}
  const sync = s.sync || {};
  document.querySelectorAll('#set-features input[data-feat]').forEach(el => {
    el.checked = sync[el.dataset.feat] !== false;
  });
}

async function testR2() {
  const url = (document.getElementById('set-r2-worker').value || '').trim().replace(/\/$/, '');
  if (!url) { showToast('Isi URL Worker dulu'); return; }
  showToast('🔎 Menguji worker…');

  // Full round trip: health -> sign/put -> upload -> sign/get -> download -> sign/delete.
  // Each step reports its own failure, so the operator learns which piece is broken.
  const steps = [];
  const step = (name, ok, detail) => {
    steps.push((ok ? '✅ ' : '❌ ') + name + (detail ? ': ' + detail : ''));
    console.log('[tes R2]', name, ok, detail || '');
  };
  const body = 'uji adon ' + new Date().toISOString();

  try {
    const healthRes = await fetch(url + '/health');
    const health = await healthRes.json().catch(() => ({}));
    step('health', healthRes.ok && health.ok === true, JSON.stringify(health));
    if (!healthRes.ok || health.ok !== true) throw new Error('health gagal (HTTP ' + healthRes.status + ')');
    if (health.keys !== 'set') throw new Error('secret R2_ACCESS_KEY_ID / R2_SECRET_ACCESS_KEY belum diisi');
    if (health.bucket !== 'set') throw new Error('R2_BUCKET belum diisi');

    const user = firebase.auth().currentUser;
    if (!user) throw new Error('belum login');
    const token = await user.getIdToken();

    const signRes = await fetch(url + '/sign/put', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', Authorization: 'Bearer ' + token },
      body: JSON.stringify({ name: 'uji.txt', contentType: 'text/plain' })
    });
    const sign = await signRes.json().catch(() => ({}));
    step('sign/put', signRes.ok && !!sign.url, signRes.ok ? (sign.key || '') : JSON.stringify(sign));
    if (!signRes.ok) throw new Error('sign/put ditolak: ' + (sign.error || 'HTTP ' + signRes.status));
    if (!sign.url) throw new Error('sign/put tidak mengembalikan "url" — Worker ini bukan versi yang dipakai aplikasi');

    const putRes = await fetch(sign.url, { method: 'PUT', body, headers: { 'Content-Type': 'text/plain' } });
    step('unggah ke R2', putRes.ok, 'HTTP ' + putRes.status);
    if (!putRes.ok) throw new Error('R2 menolak unggahan (HTTP ' + putRes.status + ')');

    const getRes = await fetch(url + '/sign/get', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', Authorization: 'Bearer ' + token },
      body: JSON.stringify({ key: sign.key })
    });
    const got = await getRes.json().catch(() => ({}));
    step('sign/get', getRes.ok && !!got.url, getRes.ok ? '' : JSON.stringify(got));
    if (!getRes.ok || !got.url) throw new Error('sign/get gagal');

    const dlRes = await fetch(got.url);
    const text = await dlRes.text();
    step('unduh dari R2', dlRes.ok && text === body, dlRes.ok ? (text === body ? 'isi cocok' : 'isi berbeda') : 'HTTP ' + dlRes.status);
    if (!dlRes.ok || text !== body) throw new Error('isi unduhan tidak cocok');

    const delRes = await fetch(url + '/sign/delete', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', Authorization: 'Bearer ' + token },
      body: JSON.stringify({ key: sign.key })
    });
    const delBody = await delRes.json().catch(() => ({}));
    step('hapus', delRes.ok, delRes.ok ? 'HTTP ' + delRes.status : (delBody.error || 'HTTP ' + delRes.status));
    if (!delRes.ok) {
      // Upload and download are what the app needs; a locked bucket is a separate decision.
      showToast('✅ Unggah & unduh OK · ⚠️ hapus ditolak: ' + (delBody.error || ('HTTP ' + delRes.status)));
      return;
    }

    showToast('✅ R2 siap: unggah, unduh, dan hapus berhasil');
  } catch (e) {
    showToast('❌ ' + ((e && e.message) || e) + ' — lihat rincian di konsol');
  } finally {
    console.log('[tes R2] ringkasan\n' + steps.join('\n'));
  }
}

/** Set once a settings snapshot arrives, so a half-empty form can never be written back. */
let settingsLoaded = false;

function saveSettings() {
  if (!currentDevice) return;
  if (!settingsLoaded) {
    showToast('⚠️ Pengaturan belum dimuat. Tunggu sebentar, lalu tekan Simpan lagi.');
    return;
  }
  const num = (id, min, max, def) => {
    const v = parseInt(document.getElementById(id).value, 10);
    return Number.isFinite(v) ? Math.min(max, Math.max(min, v)) : def;
  };
  const sync = {};
  document.querySelectorAll('#set-features input[data-feat]').forEach(el => {
    sync[el.dataset.feat] = el.checked;
  });
  const payload = {
    infoSeconds: num('set-info', 10, 3600, 30),
    backupSeconds: num('set-backup', 60, 86400, 300),
    wifiOnly: document.getElementById('set-wifi').checked,
    mediaKeepHours: num('set-media-keep', 1, 720, 48),
    localKeepFiles: num('set-local-keep', 1, 500, 30),
    otaCheck: document.getElementById('set-ota').checked,
    compressVideos: document.getElementById('set-compress').checked,
    storageEnabled: document.getElementById('set-storage').checked,
    storageBucket: (document.getElementById('set-bucket').value || '').trim(),
    useR2: document.getElementById('set-r2').checked,
    r2Worker: (document.getElementById('set-r2-worker').value || '').trim().replace(/\/$/, ''),
    sync: sync,
    updatedAt: Date.now(),
    by: (currentUser && currentUser.email) || ''
  };
  r2WorkerUrl = payload.r2Worker;
  try { localStorage.setItem('adon_r2_worker', r2WorkerUrl); } catch (e) {}
  db.ref(getDevicePath('settings')).set(payload)
    .then(() => showToast('✅ Pengaturan disimpan'))
    .catch(e => showToast('❌ Gagal menyimpan: ' + ((e && e.message) || e)));
}

// ============================================================
// COMMAND QUEUE (pending -> sent -> done/failed)
// ============================================================
const CMD_STATUS = {
  pending:   { label: 'menunggu', color: '#fbbf24' },
  sent:      { label: 'dikirim',  color: '#38bdf8' },
  done:      { label: 'selesai',  color: '#34d399' },
  failed:    { label: 'gagal',    color: '#f87171' },
  cancelled: { label: 'dibatalkan', color: '#94a3b8' },
};
let commandLog = [];

function renderCommandLog(snap) {
  const raw = snap.val() || {};
  commandLog = Object.entries(raw)
    .map(([id, c]) => ({ id, ...(c || {}) }))
    .sort((a, b) => (b.createdAt || b.timestamp || 0) - (a.createdAt || a.timestamp || 0))
    .slice(0, 15);
  const el = document.getElementById('cmd-log');
  const countEl = document.getElementById('cmd-log-count');
  const waiting = commandLog.filter(c => c.status === 'pending' || c.status === 'sent').length;
  if (countEl) countEl.textContent = waiting ? `· ${waiting} berjalan` : '';
  if (!el) return;
  if (!commandLog.length) {
    el.innerHTML = '<p style="color:#94a3b8">Belum ada perintah.</p>';
    return;
  }
  el.innerHTML = commandLog.map(c => {
    const st = CMD_STATUS[c.status] || CMD_STATUS.pending;
    const when = c.createdAt || c.timestamp ? formatDate(c.createdAt || c.timestamp) : '';
    const result = (c.result || '').toString().slice(0, 90);
    const retry = (c.status === 'failed' || c.status === 'cancelled')
      ? `<button class="btn btn-outline btn-sm" style="padding:2px 8px;font-size:0.68rem" onclick="retryCommand('${c.id}')">Ulangi</button>`
      : '';
    return `<div style="display:flex;gap:8px;align-items:flex-start;padding:6px 0;border-bottom:1px solid rgba(255,255,255,0.06)">
      <span style="flex:0 0 auto;background:${st.color}22;color:${st.color};border-radius:999px;padding:1px 8px;font-size:0.65rem;font-weight:700">${st.label}</span>
      <div style="flex:1;min-width:0">
        <div style="font-weight:600">${htmlEscape(c.type || '?')}${c.attempts > 1 ? ` <span style="color:#94a3b8;font-weight:400">· coba ${c.attempts}×</span>` : ''}</div>
        <div style="color:#94a3b8;font-size:0.68rem">${when}${result ? ' · ' + htmlEscape(result) : ''}</div>
      </div>
      ${retry}
    </div>`;
  }).join('');
}

function retryCommand(id) {
  db.ref(getDevicePath(`commands/${id}`)).update({ status: 'pending', attempts: 0, result: null })
    .then(() => showToast('🔁 Perintah diulang'))
    .catch(e => showToast('❌ Gagal mengulang: ' + ((e && e.message) || e)));
}

function clearFinishedCommands() {
  const done = commandLog.filter(c => c.status === 'done' || c.status === 'failed' || c.status === 'cancelled');
  if (!done.length) { showToast('Tidak ada perintah selesai'); return; }
  const updates = {};
  done.forEach(c => { updates[getDevicePath(`commands/${c.id}`)] = null; });
  db.ref().update(updates)
    .then(() => showToast(`🧹 ${done.length} perintah dibersihkan`))
    .catch(e => showToast('❌ Gagal membersihkan: ' + ((e && e.message) || e)));
}

// Isi file dikirim lewat database, jadi salinannya dibuang setelah panel memakainya.
function dropSentCopy(id) {
  if (!currentDevice) return;
  const folder = currentSafePath;
  setTimeout(() => {
    try { db.ref(getDevicePath(`files/${folder}/${id}/url`)).remove(); } catch (e) {}
  }, 8000);
}
