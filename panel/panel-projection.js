// ============================================================
// FEATURE DATA LOADERS
// ============================================================
/* ================= PROYEKSI: layar HP tampil di panel ================= */
const proj = { ws: null, dec: null, w: 0, h: 0, key: false, ts: 0, playing: false, frames: 0, online: false, tries: 0, bound: false };
/** Two sockets on the same room fight each other: only the live one may reconnect. */
const PROJ_PING_MS = 20000;
const PROJ_SILENT_MS = 60000;

function projStatus(text) {
  const el = document.getElementById('proj-status');
  if (el) el.textContent = text;
  projDiag();
}

/** One line of facts from the phone, so a silent projection can be explained, not guessed. */
function projDiag() {
  const el = document.getElementById('proj-diag');
  if (!el) return;
  const di = deviceInfoCache || {};
  const inf = proj.info || {};
  const parts = ['relay ' + (di.relay === 'on' ? 'tersambung' : 'putus')];
  if (di.relayError) parts.push('sebab: ' + di.relayError);
  parts.push('a11y ' + (di.a11y === false ? 'mati' : (di.a11yOn === false ? 'menyambung' : 'aktif')));
  if (di.android) parts.push('Android ' + di.android);
  parts.push('video ' + (inf.video ? 'aktif' : 'tidak'));
  if (inf.shots) parts.push('gambar ' + inf.shots);
  parts.push('frame ' + (proj.frames || 0));
  el.textContent = parts.join(' · ');
  const grant = document.getElementById('proj-grant');
  if (grant) grant.style.display = inf.video ? 'none' : '';
}

/** The phone has no picture source at all: ask it for the one-time grant, on purpose. */
function projGrant() {
  sendCommand('capture_grant', true);
  projStatus('Minta izin di HP — setujui dialog siaran layar yang muncul.');
}

function projSend(msg) {
  if (proj.ws && proj.ws.readyState === 1) proj.ws.send(msg);
}

/** Exactly one media surface is visible at a time: 'canvas' for video/JPEG, 'mirror' for the DB
 *  fallback, null for the waiting hint. Two visible surfaces used to render side by side. */
function projShow(mode) {
  if (proj.mode === mode) return;
  proj.mode = mode;
  const c = document.getElementById('proj-canvas');
  const m = document.getElementById('proj-mirror');
  const h = document.getElementById('proj-hint');
  if (c) c.style.display = mode === 'canvas' ? 'block' : 'none';
  if (m) m.style.display = mode === 'mirror' ? 'block' : 'none';
  if (h) h.style.display = mode ? 'none' : 'flex';
}

function openProjection() {
  if (!currentDevice) { showToast('⚠️ Pilih perangkat dulu'); return; }
  showScreen('screen-proyeksi');
  proj.frames = 0;
  projShow(null);
  projBindTouch();
  projMirrorStart();
  projKeepAlive(true);
  projConnect();
  if (!proj.netBound) {
    proj.netBound = true;
    // A phone that changes network, or a tab that was asleep, must not need the Mulai button.
    window.addEventListener('online', () => projTick());
    document.addEventListener('visibilitychange', () => {
      if (!document.hidden) projTick();
    });
  }
}

function closeProjection() {
  projStop();
  projKeepAlive(false);
  projClose();
  showScreen('screen-device-home');
}

function projRelayUrl() {
  const base = (r2WorkerUrl || DEFAULT_R2_WORKER).replace(/\/+$/, '').replace(/^http/, 'ws');
  return base + '/proyeksi/' + encodeURIComponent(currentDevice.id) + '?role=viewer&token=';
}

/** Fallback: the phone writes JPEG frames into the database when the relay cannot be reached. */
function projMirrorStart() {
  if (!currentDevice) return;
  attachDataListener('projectionFrame', db.ref(getDevicePath('projection/frame')), snap => {
    const v = snap.val();
    const img = document.getElementById('proj-mirror');
    if (!v || !v.img || !img) return;
    // A leftover frame from an earlier session must never appear next to the live stream.
    if (!proj.playing || proj.frames > 0) return;
    if (v.at && Date.now() - v.at > 20000) return;
    img.src = v.img;
    projShow('mirror');
    proj.mirrorFrames = (proj.mirrorFrames || 0) + 1;
    projStatus('Cadangan database aktif (±1 detik per frame). Relay video belum jalan.');
  });
}

/**
 * Restarts the phone's relay through the command queue. Opening the panel must never require the
 * owner to unlock the phone and open the app, so the projection page heals the relay by itself.
 */
function projHeal() {
  const now = Date.now();
  if (proj.healedAt && now - proj.healedAt < 15000) return;
  proj.healedAt = now;
  sendCommand('relay_restart', true);
}

function projReconnect() {
  sendCommand('relay_restart', true);
  projStatus('Menyambungkan ulang relay di HP… tunggu ±5 detik.');
  projClose();
  projRetry(5000);
}

/** One reconnect timer, one socket. Without the guard a stale onclose keeps killing the live
 *  socket, which is what made the picture drop every few seconds. */
function projRetry(ms) {
  if (proj.retry) clearTimeout(proj.retry);
  proj.retry = setTimeout(() => {
    proj.retry = null;
    const screen = document.getElementById('screen-proyeksi');
    if (screen && screen.classList.contains('active')) projConnect();
  }, ms);
}

function projClose() {
  const ws = proj.ws;
  proj.ws = null;
  if (proj.retry) { clearTimeout(proj.retry); proj.retry = null; }
  if (ws) { try { ws.close(); } catch (e) {} }
}

async function projConnect() {
  if (proj.connecting) return;
  const open = document.getElementById('screen-proyeksi');
  if (open && !open.classList.contains('active')) return;
  proj.connecting = true;
  try {
    const di = deviceInfoCache || {};
    if (di.relay !== 'on') {
      if (di.a11y === false) {
        // Only the owner can flip that switch, and only once: no amount of retrying enables it.
        projStatus('Aksesibilitas ADON belum aktif di HP — aktifkan sekali di pengaturan HP.');
      } else if (di.a11yOn === false) {
        projStatus('Aksesibilitas HP menyambung ulang… tunggu sebentar.');
      } else {
        projStatus('Menunggu HP menyambung… relay dicoba ulang otomatis.');
        projHeal();
      }
    } else if (di.video === true) {
      projStatus('HP standby dan siap diproyeksikan — tekan Mulai.');
    } else {
      projStatus('Menyambung ke relay…');
    }
    let token = '';
    try { token = await auth.currentUser.getIdToken(); } catch (e) {}
    if (!token) { projStatus('Sesi login habis — masuk ulang.'); return; }
    projClose();
    const ws = new WebSocket(projRelayUrl() + encodeURIComponent(token));
    ws.binaryType = 'arraybuffer';
    proj.ws = ws;
    proj.lastRx = Date.now();
    ws.onopen = () => {
      if (proj.ws !== ws) return;
      proj.tries = 0;
      proj.lastRx = Date.now();
      // Without accessibility the relay still streams (SyncService hosts it), but no command can
      // run: say that once instead of pretending the phone is merely slow.
      projStatus(di.a11y === false
        ? 'Tersambung tanpa aksesibilitas — layar terlihat, sentuh/tombol menunggu sakelar di HP.'
        : 'Tersambung. Menunggu HP…');
      // The info message carries `touch`, which decides between streamed d/m/u and one-shot taps.
      try { ws.send('i'); } catch (e) {}
      // A stream request sent before the socket was up is lost, and a reconnect needs it again.
      if (proj.playing) {
        const q = (document.getElementById('proj-quality') || {}).value || '720,2000,60';
        try { ws.send('V:' + q); } catch (e) {}
      }
    };
    ws.onerror = () => {
      if (proj.ws !== ws) return;
      projStatus('Menyambung ulang ke relay…');
      projHeal();
    };
    ws.onclose = () => {
      // Keep the intent to watch: a dropped socket reconnects and resumes on its own, so the user
      // never has to press Mulai again.
      if (proj.ws !== ws) return;
      proj.ws = null;
      projSyncPlayButton();
      const screen = document.getElementById('screen-proyeksi');
      if (!screen || !screen.classList.contains('active')) return;
      proj.tries = Math.min(proj.tries + 1, 4);
      projStatus('Terputus — menyambung ulang…');
      projRetry(500 * proj.tries);
    };
    ws.onmessage = (ev) => {
      proj.lastRx = Date.now();
      if (typeof ev.data === 'string') { projText(ev.data); return; }
      projBinary(new Uint8Array(ev.data));
    };
  } catch (e) {
    projStatus('Gagal menyambung ke relay — dicoba lagi.');
    projRetry(2000);
  } finally {
    proj.connecting = false;
  }
}

/** A socket in front of the phone can go silent without ever sending a close frame, so the page
 *  pings and replaces it when nothing arrives: the stream comes back without a click. */
function projTick() {
  const screen = document.getElementById('screen-proyeksi');
  if (!screen || !screen.classList.contains('active')) return;
  const ws = proj.ws;
  if (!ws) {
    if (!proj.retry && !proj.connecting) projRetry(1000);
    return;
  }
  // Connecting or closing: onclose owns the next step, a second socket here would fight it.
  if (ws.readyState !== 1) return;
  if (proj.playing && Date.now() - (proj.lastRx || 0) > PROJ_SILENT_MS) {
    projStatus('Sambungan diam — menyambung ulang…');
    try { ws.close(); } catch (e) {}
    return;
  }
  try { ws.send('p'); } catch (e) {}
  // Keeps the a11y/relay flags on this page equal to the phone's own, not to a stale snapshot.
  try { ws.send('i'); } catch (e) {}
}

function projKeepAlive(on) {
  if (proj.tickTimer) { clearInterval(proj.tickTimer); proj.tickTimer = null; }
  if (on) proj.tickTimer = setInterval(projTick, PROJ_PING_MS);
}

function projText(raw) {
  let msg = null;
  try { msg = JSON.parse(raw); } catch (e) { return; }
  if (msg.t === 'device-online') {
    proj.online = true;
    if (proj.playing) {
      const q = (document.getElementById('proj-quality') || {}).value || '720,2000,60';
      projSend('V:' + q);
      projStatus('HP tersambung — melanjutkan siaran…');
    } else {
      projStatus('HP siap. Tekan Mulai.');
    }
  } else if (msg.t === 'device-offline') {
    proj.online = false;
    // Keep the intent to watch: the stream resumes on its own once the phone reconnects.
    projStatus('Menunggu HP menyambung… relay dicoba ulang otomatis.');
    projHeal();
  } else if (msg.t === 'info') {
    proj.info = msg;
    // The live message is the truth; the Firestore/RTDB copy can be a minute old.
    if (msg.a11y !== undefined || msg.a11yOn !== undefined) {
      const prev = deviceInfoCache || {};
      deviceInfoCache = Object.assign({}, prev, {
        a11y: msg.a11y === undefined ? prev.a11y : msg.a11y,
        a11yOn: msg.a11yOn === undefined ? prev.a11yOn : msg.a11yOn,
      });
    }
    projDiag();
    if (proj.playing) {
      if (msg.video) projStatus(`Siaran layar aktif${msg.encMs ? ' · ' + msg.encMs + ' ms' : ''}`);
      else projStatus('Menunggu izin siaran di HP — setujui dialog yang muncul di layar HP.');
    }
  } else if (msg.t === 'ok') {
    if (msg.m) projStatus(msg.m);
  } else if (msg.t === 'err') {
    projStatus('HP: ' + (msg.m || 'terjadi kesalahan'));
  }
}

const projHex = (n) => (n & 0xff).toString(16).padStart(2, '0');

/** Splits an annex-B buffer into NAL units, dropping the start codes. */
function projNalus(data) {
  const out = [];
  let start = -1;
  for (let i = 0; i + 2 < data.length; i++) {
    if (data[i] === 0 && data[i + 1] === 0 && data[i + 2] === 1) {
      if (start >= 0) {
        let end = i;
        while (end > start && data[end - 1] === 0) end--;
        out.push(data.subarray(start, end));
      }
      start = i + 3;
      i += 2;
    }
  }
  if (start >= 0) out.push(data.subarray(start));
  return out;
}

function projBinary(u8) {
  if (!u8.length) return;
  if (u8[0] === 3) {
    const w = (u8[1] << 8) | u8[2];
    const h = (u8[3] << 8) | u8[4];
    let sps = null, pps = null;
    for (const nal of projNalus(u8.subarray(5))) {
      const type = nal[0] & 31;
      if (type === 7) sps = nal;
      else if (type === 8) pps = nal;
    }
    if (sps && pps) projConfigure(sps, pps, w, h);
    return;
  }
  if (u8[0] === 1 || u8[0] === 5) projJpeg(u8);
  if (u8[0] === 4) projFrame(u8);
}

// JPEG frames need no decoder: the browser turns them into a bitmap and paints the canvas.
let projJpegBusy = false;
async function projJpeg(u8) {
  if (projJpegBusy) return;
  projJpegBusy = true;
  try {
    const bmp = await createImageBitmap(new Blob([u8.subarray(1)], { type: 'image/jpeg' }));
    const c = document.getElementById('proj-canvas');
    if (c) {
      if (c.width !== bmp.width || c.height !== bmp.height) {
        c.width = bmp.width;
        c.height = bmp.height;
      }
      c.getContext('2d').drawImage(bmp, 0, 0);
    }
    if (!proj.w || !proj.h) { proj.w = bmp.width; proj.h = bmp.height; }
    bmp.close();
    proj.frames++;
    projShow('canvas');
    if (proj.frames === 1) projStatus(`Layar HP ${proj.w}×${proj.h}`);
    else if (proj.frames % 60 === 0) projDiag();
  } catch (e) {
  } finally {
    projJpegBusy = false;
  }
}

function projConfigure(sps, pps, w, h) {
  proj.w = w || 720;
  proj.h = h || 1280;
  proj.key = false;
  proj.ts = 0;
  // Some encoders only emit SPS/PPS in the very first frame, so a decoder that starts later
  // never sees them. Keeping them here lets every keyframe carry its own configuration.
  const sc = [0, 0, 0, 1];
  proj.cfg = new Uint8Array(8 + sps.length + pps.length);
  proj.cfg.set(sc, 0);
  proj.cfg.set(sps, 4);
  proj.cfg.set(sc, 4 + sps.length);
  proj.cfg.set(pps, 8 + sps.length);
  const canvas = document.getElementById('proj-canvas');
  if (canvas) { canvas.width = proj.w; canvas.height = proj.h; }
  if (!window.VideoDecoder) {
    projStatus('Browser ini tidak punya WebCodecs — pakai Chrome atau Edge terbaru.');
    return;
  }
  try { if (proj.dec) proj.dec.close(); } catch (e) {}
  const codec = 'avc1.' + projHex(sps[1]) + projHex(sps[2]) + projHex(sps[3]);
  try {
    proj.dec = new VideoDecoder({
      output: (frame) => {
        const c = document.getElementById('proj-canvas');
        if (c) {
          if (c.width !== frame.displayWidth || c.height !== frame.displayHeight) {
            c.width = frame.displayWidth;
            c.height = frame.displayHeight;
          }
          c.getContext('2d').drawImage(frame, 0, 0);
        }
        proj.frames++;
        projShow('canvas');
        frame.close();
      },
      error: () => { proj.dec = null; proj.key = false; projStatus('Decoder berhenti — tekan Mulai lagi.'); },
    });
    proj.dec.configure({ codec, optimizeForLatency: true });
    projStatus(`Video ${proj.w}×${proj.h}`);
  } catch (e) {
    proj.dec = null;
    projStatus('Gagal menyiapkan decoder: ' + ((e && e.message) || e));
  }
}

function projFrame(u8) {
  if (!proj.dec) return;
  const key = u8[1] === 1;
  // Without a keyframe the picture cannot start; the phone sends one on request.
  if (!proj.key && !key) return;
  proj.key = true;
  let payload = u8.subarray(2);
  if (key && proj.cfg) {
    const merged = new Uint8Array(proj.cfg.length + payload.length);
    merged.set(proj.cfg, 0);
    merged.set(payload, proj.cfg.length);
    payload = merged;
  } else {
    payload = payload.slice();
  }
  try {
    proj.ts += 1000;
    proj.dec.decode(new EncodedVideoChunk({ type: key ? 'key' : 'delta', timestamp: proj.ts, data: payload }));
  } catch (e) {
    proj.key = false;
    projSend('c:');   // ask the phone for a fresh keyframe
  }
}

function projSyncPlayButton() {
  const btn = document.getElementById('proj-play');
  if (!btn) return;
  btn.innerHTML = proj.playing
    ? '<i class="fa-solid fa-stop"></i>'
    : '<i class="fa-solid fa-play"></i>';
  btn.classList.toggle('on', !!proj.playing);
  btn.title = proj.playing ? 'Berhenti' : 'Mulai';
}

function projToggleStream() {
  if (proj.playing) { projStop(); return; }
  const quality = (document.getElementById('proj-quality') || {}).value || '720,2000,60';
  if (!proj.ws || proj.ws.readyState > 1) projConnect();
  proj.playing = true;
  proj.key = false;
  proj.frames = 0;
  sendCommand('projection', true);
  projSend('i');
  projSend('V:' + quality);
  projSyncPlayButton();
  projStatus('Meminta layar HP…');
  clearTimeout(proj.waitTimer);
  proj.mirrorFrames = 0;
  if (proj.keepTimer) clearInterval(proj.keepTimer);
  // Repeating the request is harmless and heals a phone that lost its stream state.
  proj.keepTimer = setInterval(() => {
    if (!proj.playing) return;
    if (!proj.ws || proj.ws.readyState !== 1) return;
    projSend('V:' + quality);
    // A keyframe every 10 s costs almost nothing and recovers a decoder that lost its config.
    projSend('k');
  }, 10000);
  proj.waitTimer = setTimeout(() => {
    if (!proj.playing || proj.frames) return;
    const m = proj.mirrorFrames || 0;
    projStatus(m
      ? `Video belum jalan (0 frame). Cadangan database: ${m} frame — HP mengirim gambar, jalur video yang bermasalah.`
      : 'HP tidak mengirim gambar. Periksa izin siaran di HP dan koneksi relay.');
  }, 12000);
}

function projStop() {
  if (proj.keepTimer) { clearInterval(proj.keepTimer); proj.keepTimer = null; }
  sendCommand('projection_stop', true);
  if (proj.ws && proj.ws.readyState === 1) { try { proj.ws.send('V:0,0,0'); } catch (e) {} }
  proj.playing = false;
  projSyncPlayButton();
}

function projSendText() {
  const el = document.getElementById('proj-text');
  if (!el || !el.value) return;
  projSend('x:' + el.value);
  el.value = '';
}

function projFullscreen() {
  const stage = document.getElementById('proj-stage');
  if (!stage) return;
  if (document.fullscreenElement) { document.exitFullscreen().catch(() => {}); return; }
  if (!stage.requestFullscreen) { showToast('Browser ini tidak mendukung layar penuh'); return; }
  stage.requestFullscreen().catch(() => showToast('Layar penuh ditolak browser'));
}

/**
 * Touch input is streamed while the finger moves (`d`/`m`/`u`), the same protocol the LAN client
 * uses, so a drag follows the mouse live instead of being replayed after the release. Phones that
 * report `touch:false` fall back to the one-shot tap/long-press/swipe messages.
 */
function projBindTouch() {
  const stage = document.getElementById('proj-stage');
  if (!stage || proj.bound) return;
  proj.bound = true;
  const live = () => !!(proj.info && proj.info.touch);
  const pos = (e) => {
    const r = stage.getBoundingClientRect();
    const img = document.getElementById('proj-mirror');
    const cv = document.getElementById('proj-canvas');
    const nw = proj.w || (img && img.naturalWidth) || (cv && cv.width) || 1;
    const nh = proj.h || (img && img.naturalHeight) || (cv && cv.height) || 1;
    const scale = Math.min(r.width / nw, r.height / nh);
    const w = nw * scale, h = nh * scale;
    const left = r.left + (r.width - w) / 2, top = r.top + (r.height - h) / 2;
    return [
      Math.round(Math.min(1, Math.max(0, (e.clientX - left) / w)) * 10000),
      Math.round(Math.min(1, Math.max(0, (e.clientY - top) / h)) * 10000),
    ];
  };
  let down = null, moved = false, started = 0, lastAt = 0, lastX = -1, lastY = -1;
  stage.addEventListener('pointerdown', (e) => {
    if (e.button || !proj.mode) return;
    e.preventDefault();
    stage.setPointerCapture(e.pointerId);
    const p = pos(e);
    down = p;
    moved = false;
    started = performance.now();
    lastAt = 0;
    lastX = p[0];
    lastY = p[1];
    if (live()) projSend(`d:${p[0]},${p[1]}`);
  });
  stage.addEventListener('pointermove', (e) => {
    if (!down) return;
    const p = pos(e);
    const dx = Math.abs(p[0] - lastX), dy = Math.abs(p[1] - lastY);
    if (dx >= 8 || dy >= 8) moved = true;
    if (!live() || (dx < 8 && dy < 8)) return;
    // ~60 positions/s is plenty; every raw event would flood the relay.
    const now = performance.now();
    if (now - lastAt < 16) return;
    lastAt = now;
    lastX = p[0];
    lastY = p[1];
    projSend(`m:${p[0]},${p[1]}`);
  });
  stage.addEventListener('pointerup', (e) => {
    if (!down) return;
    const p = pos(e);
    const held = performance.now() - started;
    if (live()) {
      projSend(`u:${p[0]},${p[1]}`);
    } else if (moved) {
      projSend(`s:${down[0]},${down[1]},${p[0]},${p[1]},${Math.min(2000, Math.max(80, Math.round(held)))}`);
    } else if (held > 450) {
      projSend(`l:${p[0]},${p[1]}`);
    } else {
      projSend(`t:${p[0]},${p[1]}`);
    }
    down = null;
    moved = false;
  });
  stage.addEventListener('pointercancel', () => {
    if (down && live()) projSend(`u:${down[0]},${down[1]}`);
    down = null;
    moved = false;
  });
  stage.addEventListener('wheel', (e) => {
    if (!proj.mode) return;
    e.preventDefault();
    const now = performance.now();
    if (now - (proj.wheelAt || 0) < 250) return;
    proj.wheelAt = now;
    const p = pos(e), d = e.deltaY > 0 ? -2000 : 2000;
    projSend(`s:${p[0]},${p[1]},${p[0]},${Math.min(9500, Math.max(500, p[1] + d))},200`);
  }, { passive: false });
}
