const BACKUP_LABEL = {
  contacts: 'kontak', sms: 'SMS', calls: 'riwayat telepon', gallery: 'galeri',
  files: 'file', apps: 'aplikasi', location: 'lokasi',
};
const BACKUP_RELOAD = {
  contacts: 'contacts', sms: 'sms', calls: 'calls', gallery: 'gallery',
  files: 'files', apps: 'apps', location: 'gps',
};

/** Resolves with the command result once the phone reports done or failed, or 'timeout'. */
function waitCommand(cmdId, timeoutMs = 45000) {
  return new Promise(resolve => {
    const ref = db.ref(getDevicePath(`commands/${cmdId}`));
    let settled = false;
    const finish = value => {
      if (settled) return;
      settled = true;
      try { ref.off('value', onChange); } catch (e) {}
      clearTimeout(timer);
      resolve(value);
    };
    const timer = setTimeout(() => finish('timeout'), timeoutMs);
    const onChange = ref.on('value', snap => {
      const cmd = snap.val();
      if (!cmd) return;
      if (cmd.status === 'done') finish(cmd.result || 'ok');
      else if (cmd.status === 'failed') finish(cmd.result || 'error');
    });
  });
}

/** Asks the phone for fresh data for one page, then reloads that page. */
async function backupFeature(scope, btn) {
  if (!currentDevice) { showToast('Pilih perangkat dulu'); return; }
  const label = BACKUP_LABEL[scope] || scope;
  const cmdId = sendCommand('backup', scope, true);
  if (!cmdId) return;
  const original = btn ? btn.innerHTML : '';
  if (btn) {
    btn.disabled = true;
    btn.classList.add('syncing');
    btn.innerHTML = '<i class="fa-solid fa-rotate fa-spin"></i> SINKRON…';
  }
  showToast(`⏳ Meminta data ${label} dari perangkat…`, 3000);
  const result = await waitCommand(cmdId, 45000);
  if (btn) {
    btn.disabled = false;
    btn.classList.remove('syncing');
    btn.innerHTML = original;
  }
  if (result === 'timeout') { showToast('⏱️ Perangkat belum menjawab. Pastikan HP online.'); return; }
  if (/^(error|gagal|izin)/i.test(result || '')) { showToast('⚠️ ' + result); return; }
  showToast(`✅ ${label} sudah diperbarui`);
  loadFeatureData(BACKUP_RELOAD[scope] || scope);
}

function loadFeatureData(feature) {
  if (!currentDevice) return;
  switch(feature) {
    case 'contacts': loadContacts(); break;
    case 'sms': loadSms(); break;
    case 'gallery': loadGallery(); break;
    case 'files': loadFiles('/'); break;
    case 'apps': loadApps(); refreshDeviceApks(); break;
    case 'camera': loadCameraResults(); break;
    case 'gps': loadGPS(); break;
    case 'calls': loadCalls(); break;
    case 'ringtone': loadRingMode(); break;
    case 'screen-ctrl': loadScreenshots(); loadScreenState(); break;
    case 'wipe': /* no data to load */ break;
  }
}

// ============================================================
// CONTACTS
// ============================================================
function loadSyncStatus() {
  attachDataListener('sync_status', db.ref(getDevicePath('sync_status')), snap => {
    syncStatus = snap.val() || {};
  });
}

/** Explains an empty list instead of leaving the user guessing why it is empty. */
function syncNoteHtml(key) {
  const v = syncStatus && syncStatus[key];
  if (!v) return '';
  const why = v === 'nonaktif'
    ? 'Sinkronisasi bagian ini dimatikan di pengaturan perangkat.'
    : String(v);
  return `<p style="color:#b45309;font-size:0.78rem;margin-top:6px;padding:0 20px;text-align:center">${htmlEscape(why)}</p>`;
}

function loadContacts() {
  const el = document.getElementById('contacts-list');
  el.innerHTML = '<div class="loader"><div class="spinner" style="border-top-color:var(--green)"></div></div>';
  attachDataListener('contacts', db.ref(getDevicePath('contacts')), snap => {
    const data = snap.val();
    contactsData = data ? Object.entries(data).map(([id, v]) => ({id, ...v})) : [];
    renderContacts(contactsData);
  });
}

function renderContacts(list) {
  const el = document.getElementById('contacts-list');
  if (!list.length) { el.innerHTML = '<div class="empty-state"><i class="fa-solid fa-address-book"></i><p>Tidak ada kontak</p>' + syncNoteHtml('contacts') + '</div>'; return; }
  contactsMap = {};
  list.forEach(c => { contactsMap[c.id] = c; });
  el.innerHTML = `
    <div class="list-header">${list.length} kontak</div>` + list.map(c => `
    <div class="list-item">
      <div class="list-avatar" style="background:${getAvatarColor(c.name || c.phone)}">${htmlEscape(getInitials(c.name || c.phone))}</div>
      <div class="list-item-info">
        <div class="name">${htmlEscape(c.name || 'Tanpa Nama')}</div>
        <div class="sub">${htmlEscape(c.phone || 'Tanpa nomor')}${c.email ? ' · ' + htmlEscape(c.email) : ''}</div>
      </div>
      <div class="list-actions">
        <button class="icon-action ia-yellow" title="Ubah" onclick="event.stopPropagation();openEditContact('${c.id}')"><i class="fa-solid fa-pen"></i></button>
        <button class="icon-action ia-red" title="Hapus" onclick="event.stopPropagation();deleteContact('${c.id}')"><i class="fa-solid fa-trash"></i></button>
      </div>
    </div>
  `).join('');
}

const filterContacts = debounce(q => {
  const f = contactsData.filter(c => (c.name||'').toLowerCase().includes(q.toLowerCase()) || (c.phone||'').includes(q));
  renderContacts(f);
});

function openEditContact(id) {
  const c = contactsMap[id] || {};
  document.querySelector('#modal-contact-edit .modal-title').textContent = 'Edit Kontak';
  document.getElementById('edit-contact-id').value = id;
  document.getElementById('edit-contact-name').value = c.name || '';
  document.getElementById('edit-contact-phone').value = c.phone || '';
  document.getElementById('edit-contact-email').value = c.email || '';
  openModal('modal-contact-edit');
}

function openAddContact() {
  document.querySelector('#modal-contact-edit .modal-title').textContent = 'Tambah Kontak';
  document.getElementById('edit-contact-id').value = '';
  document.getElementById('edit-contact-name').value = '';
  document.getElementById('edit-contact-phone').value = '';
  document.getElementById('edit-contact-email').value = '';
  openModal('modal-contact-edit');
}

function saveContact() {
  const id = document.getElementById('edit-contact-id').value;
  const name = document.getElementById('edit-contact-name').value.trim();
  const phone = document.getElementById('edit-contact-phone').value.trim();
  const email = document.getElementById('edit-contact-email').value.trim();
  if (!name || !phone) { showToast('Nama dan nomor wajib diisi'); return; }
  if (id) {
    db.ref(getDevicePath(`contacts/${id}`)).update({ name, phone, email });
    sendCommand('update_contact', { id, name, phone, email });
  } else {
    sendCommand('add_contact', { name, phone, email });
  }
  closeModal('modal-contact-edit');
  showToast('✅ Kontak disimpan');
  loadContacts();
}

async function deleteContact(id) {
  if (!await uiConfirm('Hapus kontak ini?', 'Hapus kontak', { danger: true, ok: 'Hapus' })) return;
  db.ref(getDevicePath(`contacts/${id}`)).remove();
  sendCommand('delete_contact', id);
  showToast('🗑️ Kontak dihapus');
  loadContacts();
}

// ============================================================
// SMS
// ============================================================
function loadSms() {
  const el = document.getElementById('sms-list');
  el.innerHTML = '<div class="loader"><div class="spinner" style="border-top-color:var(--green)"></div></div>';
  attachDataListener('sms', db.ref(getDevicePath('sms')), snap => {
    const data = snap.val();
    if (!data) { smsData = []; renderSms(smsData); return; }
    // APK stores SMS as: {threadId: {address, lastDate, messages: {msgId: {id,body,date,type}}}}
    smsData = Object.entries(data).map(([threadId, thread]) => {
      const address = thread.address || '';
      // Flatten nested messages object to array
      const msgs = thread.messages && typeof thread.messages === 'object'
        ? Object.values(thread.messages).map(m => ({...m, address}))
        : [];
      return {
        id: threadId,
        address,
        name: thread.name || address || 'Tidak Dikenal',
        messages: msgs.sort((a,b) => (b.date||0) - (a.date||0)),
        lastDate: thread.lastDate || (msgs[0]?.date || 0)
      };
    }).sort((a,b) => (b.lastDate||0) - (a.lastDate||0));
    const total = smsData.reduce((n, t) => n + (t.messages || []).length, 0);
    if (smsPrimed && total > smsCount) notify('💬 SMS baru', `${total - smsCount} pesan masuk`);
    smsCount = total;
    smsPrimed = true;
    renderSms(smsData);
  });
}

function renderSms(list) {
  const el = document.getElementById('sms-list');
  if (!list.length) { el.innerHTML = '<div class="empty-state"><i class="fa-solid fa-comment-sms"></i><p>Tidak ada pesan</p>' + syncNoteHtml('sms') + '</div>'; return; }
  el.innerHTML = `<div class="list-header">${list.length} percakapan</div>` + list.map(t => {
    const last = t.messages.sort((a,b) => (b.date||0)-(a.date||0))[0];
    const preview = htmlEscape((last?.body || '').slice(0, 40)) + ((last?.body||'').length > 40 ? '…' : '');
    return `
      <div class="list-item" onclick="openSmsThread('${t.id}')">
        <div class="list-avatar" style="background:${getAvatarColor(t.name || t.address)}">${htmlEscape(getInitials(t.name || t.address))}</div>
        <div class="list-item-info">
          <div class="name">${htmlEscape(t.name || t.address || 'Tidak Dikenal')}</div>
          <div class="sub">${preview || 'Tidak ada isi pesan'}</div>
        </div>
        <div class="list-meta">
          ${last?.date ? formatDate(last.date).split(' ')[0] : ''}
          <i class="fa-solid fa-chevron-right" style="display:block;margin-top:4px;opacity:0.4"></i>
        </div>
      </div>
    `;
  }).join('');
}

const filterSms = debounce(q => {
  const f = smsData.filter(t => (t.name||'').toLowerCase().includes(q.toLowerCase()) || (t.address||'').includes(q));
  renderSms(f);
});

function openSmsThread(threadId) {
  currentSmsThread = smsData.find(t => t.id === threadId);
  if (!currentSmsThread) return;
  document.getElementById('sms-detail-name').textContent = currentSmsThread.name || currentSmsThread.address;
  const msgs = [...currentSmsThread.messages].sort((a,b) => (a.date||0)-(b.date||0));
  const chatEl = document.getElementById('chat-messages');
  let lastDay = '';
  chatEl.innerHTML = msgs.length ? msgs.map(m => {
    const out = m.type === 2; // 1=inbox, 2=sent
    const day = formatDate(m.date).split(' ')[0] || '';
    const divider = day && day !== lastDay ? `<div class="chat-day">${day}</div>` : '';
    lastDay = day;
    return `${divider}
      <div class="chat-row ${out ? 'out' : 'in'}">
        <div class="chat-bubble ${out ? 'bubble-out' : 'bubble-in'}">
          ${htmlEscape(m.body || '')}
          <div class="bubble-time">${formatDate(m.date)}</div>
        </div>
      </div>`;
  }).join('') : '<div class="chat-empty">Belum ada pesan pada percakapan ini</div>';
  chatEl.scrollTop = chatEl.scrollHeight;
  showScreen('screen-sms-detail');
}

function sendReply() {
  const input = document.getElementById('chat-reply-input');
  const body = input.value.trim();
  if (!body || !currentSmsThread) return;
  sendCommand('send_sms', { to: currentSmsThread.address, body });
  const chatEl = document.getElementById('chat-messages');
  chatEl.insertAdjacentHTML('beforeend', `
    <div class="chat-row out">
      <div class="chat-bubble bubble-out">
        ${htmlEscape(body)}
        <div class="bubble-time">Baru saja (mengirim...)</div>
      </div>
    </div>
  `);
  chatEl.scrollTop = chatEl.scrollHeight;
  input.value = '';
  chatEl.scrollTop = chatEl.scrollHeight;
  showToast('📤 Pesan dikirim');
}

async function deleteSmsThread() {
  if (!currentSmsThread) return;
  if (!await uiConfirm('Hapus semua percakapan ini?', 'Hapus percakapan', { danger: true, ok: 'Hapus' })) return;
  // Delete the whole thread (APK stores by threadId, not individual msgId)
  db.ref(getDevicePath(`sms/${currentSmsThread.id}`)).remove();
  sendCommand('delete_sms', currentSmsThread.address);
  showToast('🗑️ Percakapan dihapus');
  showScreen('screen-sms');
  loadSms();
}

function openSendSms() { openModal('modal-send-sms'); }

function sendNewSms() {
  const to = document.getElementById('sms-to-number').value.trim();
  const body = document.getElementById('sms-body').value.trim();
  if (!to || !body) { showToast('Nomor dan pesan wajib diisi'); return; }
  sendCommand('send_sms', { to, body });
  closeModal('modal-send-sms');
  document.getElementById('sms-to-number').value = '';
  document.getElementById('sms-body').value = '';
  showToast('📤 SMS dikirim ke ' + to);
}

// ============================================================
// GALLERY
// ============================================================
let galleryFilter = 'all';
function loadGallery() {
  const el = document.getElementById('gallery-grid');
  el.innerHTML = '<div class="loader" style="grid-column:1/-1"><div class="spinner"></div></div>';
  attachDataListener('gallery', db.ref(getDevicePath('gallery')), snap => {
    const data = snap.val();
    galleryData = data ? Object.entries(data).map(([id, v]) => ({id, ...v})) : [];
    if (galleryData.length <= galleryShown) galleryShown = GALLERY_BATCH;
    renderGallery();
  });
}

function filterGallery(type) {
  galleryFilter = type;
  const typeToKey = { all: 'all', image: 'img', video: 'vid' };
  const activeKey = typeToKey[type] || 'all';
  ['all','img','vid'].forEach(k => {
    const btn = document.getElementById('gf-' + k);
    if (btn) btn.className = `btn btn-sm ${k === activeKey ? 'btn-green' : 'btn-outline'}`;
  });
  renderGallery();
}

/** Building thousands of tiles at once freezes the tab, so the grid grows a batch at a time. */
const GALLERY_BATCH = 60;
let galleryShown = GALLERY_BATCH;

function showMoreGallery() {
  galleryShown += GALLERY_BATCH;
  renderGallery();
}

function renderGallery() {
  const el = document.getElementById('gallery-grid');
  let list = galleryData;
  if (galleryFilter === 'image') list = list.filter(g => g.type === 'image');
  if (galleryFilter === 'video') list = list.filter(g => g.type === 'video');
  if (!list.length) {
    el.innerHTML = `<div class="empty-state" style="grid-column:1/-1">
      <i class="fa-solid fa-images"></i>
      <p>Tidak ada media</p>
      <p style="font-size:0.78rem;color:#888;margin-top:4px">Pastikan APK berjalan dan izin media sudah diberikan.<br>Tekan BACKUP SEKARANG di halaman perangkat.</p>
    </div>`;
    return;
  }
  const withUrl = list.filter(g => hasMediaUrl(g.url)).length;
  const total = list.length;
  const infoBar = withUrl < total
    ? `<div style="grid-column:1/-1;background:rgba(250,204,21,0.12);border:1px solid rgba(250,204,21,0.3);border-radius:10px;padding:10px 12px;font-size:0.78rem;color:#fde68a;display:flex;align-items:center;gap:8px">
        <i class="fa-solid fa-cloud-arrow-up" style="flex-shrink:0"></i>
        <span><b>${withUrl}/${total}</b> file sudah tersedia di penyimpanan online. Sisanya: tap item lalu tekan <b>Unduh</b> untuk meminta dari perangkat.</span>
      </div>` : '';
  const shown = list.slice(0, galleryShown);
  const more = list.length > shown.length
    ? `<div style="grid-column:1/-1;text-align:center;padding:8px 0">
         <button class="btn btn-outline btn-sm" onclick="showMoreGallery()">
           <i class="fa-solid fa-layer-group"></i> Tampilkan ${Math.min(GALLERY_BATCH, list.length - shown.length)} lagi
           (${shown.length}/${list.length})
         </button>
       </div>`
    : '';
  el.innerHTML = infoBar + shown.map(g => {
    const hasUrl = hasMediaUrl(g.url);
    const chunked = isChunkedUrl(g.url);
    let mediaEl;
    if (hasUrl && chunked && g.type === 'video') {
      // Chunks are not streamable, so the tile advertises a ready clip instead of a blank player.
      mediaEl = `
        <div style="width:100%;height:100%;display:flex;align-items:center;justify-content:center;flex-direction:column;background:#1a1a2e;gap:4px">
          <i class="fa-solid fa-circle-play" style="font-size:1.5rem;color:#f87171"></i>
          <span style="font-size:0.52rem;color:#9ca3af">siap diputar</span>
        </div>`;
    } else if (hasUrl && chunked) {
      mediaEl = `
        <div style="width:100%;height:100%;display:flex;align-items:center;justify-content:center;flex-direction:column;background:#1a1a2e;gap:4px">
          <i class="fa-solid fa-image" style="font-size:1.4rem;color:#4ade80"></i>
          <span style="font-size:0.52rem;color:#9ca3af">siap dibuka</span>
        </div>`;
    } else if (hasUrl && g.type === 'video') {
      mediaEl = `
        <video src="${g.url}" style="width:100%;height:100%;object-fit:cover" muted preload="metadata"
          onerror="this.style.display='none'"></video>
        <div style="position:absolute;inset:0;display:flex;align-items:center;justify-content:center;pointer-events:none">
          <div style="background:rgba(0,0,0,0.6);border-radius:50%;width:40px;height:40px;display:flex;align-items:center;justify-content:center;backdrop-filter:blur(2px)">
            <i class="fa-solid fa-play" style="color:white;font-size:1rem;margin-left:3px"></i>
          </div>
        </div>`;
    } else if (hasUrl) {
      mediaEl = `
        <img src="${g.url}" alt="${htmlEscape(g.name||'')}" loading="lazy" style="width:100%;height:100%;object-fit:cover"
          onerror="this.style.display='none';this.nextElementSibling.style.display='flex'">
        <div style="display:none;width:100%;height:100%;align-items:center;justify-content:center;background:#1a1a2e">
          <i class="fa-solid fa-image" style="font-size:1.3rem;color:#555"></i>
        </div>`;
    } else {
      mediaEl = `
        <div style="width:100%;height:100%;display:flex;align-items:center;justify-content:center;flex-direction:column;background:#1a1a2e;gap:4px">
          <i class="fa-solid ${g.type === 'video' ? 'fa-video' : 'fa-image'}" style="font-size:1.4rem;color:#4b5563"></i>
          <span style="font-size:0.52rem;color:#6b7280;text-align:center;padding:0 4px">${htmlEscape((g.name||'').slice(0,14)) || '⬇ tap unduh'}</span>
        </div>`;
    }
    const sizeLabel = g.size ? `<span style="position:absolute;bottom:2px;left:3px;background:rgba(0,0,0,0.75);color:white;font-size:0.52rem;padding:1px 3px;border-radius:3px">${formatSize(g.size)}</span>` : '';
    return `
    <div class="gallery-item" onclick="viewGalleryItem('${g.id}')">
      ${mediaEl}
      <span class="media-type">${g.type === 'video' ? '🎬' : '📷'}</span>
      ${sizeLabel}
    </div>`;
  }).join('') + more;
}

function viewGalleryItem(id) {
  currentGalleryItem = galleryData.find(g => g.id === id);
  if (!currentGalleryItem) return;
  const item = currentGalleryItem;
  const container = document.getElementById('gallery-view-container');
  const nameEl = document.getElementById('gallery-view-name');
  const reqEl = document.getElementById('gallery-req-status');
  const size = Number(item.size) || 0;
  const big = size > AUTO_FETCH_BYTES;
  if (nameEl) nameEl.textContent = (item.name || '') + (size ? ' · ' + formatSize(size) : '');
  if (reqEl) reqEl.style.display = 'none';
  const url = item.url || '';
  const hint = { maxHeight: '64vh', compact: true, mediaTypeHint: item.type };
  openModal('modal-gallery-view');

  if (!hasMediaUrl(url)) {
    const note = item.note || '';
    container.innerHTML = `<div style="color:#94a3b8;padding:32px 20px;text-align:center">
         <i class="fa-solid ${item.type === 'video' ? 'fa-video' : 'fa-image'} fa-2x"></i>
         <p style="margin-top:8px;font-size:0.85rem">${big ? 'File ' + formatSize(size) : 'Pratinjau belum tersedia'}</p>
         ${note ? `<p style="margin-top:10px;font-size:0.8rem;color:#fbbf24">${htmlEscape(note)}</p>`
                : `<button class="btn btn-blue" style="margin-top:14px" onclick="requestGalleryPreview()">Minta dari perangkat</button>`}
       </div>`;
    // Only small items are pulled by themselves; a big clip waits for a click.
    if (!note && !big && !galleryAsked.has(id)) { galleryAsked.add(id); requestGalleryPreview(); }
    return;
  }

  if (isChunkedUrl(url)) {
    if (big) {
      container.innerHTML = `<div style="color:#cbd5e1;padding:32px 20px;text-align:center">
          <i class="fa-solid fa-circle-play fa-2x" style="color:#f87171"></i>
          <p style="margin-top:10px;font-size:0.85rem">Video ${formatSize(size)}</p>
          <p style="margin-top:6px;font-size:0.75rem;color:#94a3b8">Pratinjau tidak dimuat otomatis supaya panel tetap ringan.</p>
          ${size <= PREVIEW_MAX_BYTES
            ? `<button class="btn btn-blue" style="margin-top:14px" onclick="previewGalleryItem()">Muat pratinjau</button>`
            : `<p style="margin-top:10px;font-size:0.75rem;color:#94a3b8">Terlalu besar untuk diputar di panel — pakai Unduh.</p>`}
        </div>`;
      return;
    }
    loadGalleryPreview(item, container, hint);
    return;
  }
  container.innerHTML = buildMediaPreviewHtml(url, item.name || 'media', hint);
}

/** Fetches the slices of a clip into a Blob and shows the player. Always user initiated. */
function loadGalleryPreview(item, container, hint) {
  container.innerHTML = `<div style="padding:36px 20px;text-align:center;color:#cbd5e1">
      <div class="spinner" style="margin:0 auto 14px"></div>
      <div id="gallery-chunk-progress" style="font-size:0.82rem">Mengambil media dari perangkat…</div>
    </div>`;
  resolveMediaUrl(item.url, (got, total) => {
    const el = document.getElementById('gallery-chunk-progress');
    if (el) el.textContent = `Mengambil media… ${formatSize(got)} / ${formatSize(total)}`;
  }).then(blobUrl => {
    if (!currentGalleryItem || currentGalleryItem.id !== item.id) return;
    container.innerHTML = buildMediaPreviewHtml(blobUrl, item.name || 'media', hint);
  }).catch(err => {
    container.innerHTML = `<div style="color:#f87171;padding:28px 20px;text-align:center;font-size:0.85rem">
        <i class="fa-solid fa-triangle-exclamation fa-2x"></i>
        <p style="margin-top:10px">${htmlEscape((err && err.message) || String(err))}</p>
        <p style="color:#94a3b8;font-size:0.75rem;margin-top:8px">Tekan Unduh untuk mencoba lagi.</p>
      </div>`;
  });
}

function previewGalleryItem() {
  if (!currentGalleryItem || !isChunkedUrl(currentGalleryItem.url)) return;
  loadGalleryPreview(currentGalleryItem, document.getElementById('gallery-view-container'), {
    maxHeight: '64vh', compact: true, mediaTypeHint: currentGalleryItem.type,
  });
}

async function downloadGalleryItem() {
  if (!currentGalleryItem) return;
  const item = currentGalleryItem;
  const name = item.name || 'media';
  const size = Number(item.size) || 0;
  const reqEl = document.getElementById('gallery-req-status');
  const status = (msg) => { if (reqEl) { reqEl.style.display = 'block'; reqEl.textContent = msg; } };
  const clear = () => { if (reqEl) reqEl.style.display = 'none'; };

  if (isChunkedUrl(item.url)) {
    if (typeof window.showSaveFilePicker !== 'function' && size > BLOB_DOWNLOAD_MAX_BYTES) {
      const msg = `Browser ini tidak bisa menyimpan file ${formatSize(size)} tanpa kehabisan memori. Buka panel di Chrome/Edge desktop.`;
      status('⚠️ ' + msg);
      showToast('⚠️ ' + msg);
      return;
    }
    const progress = (got, total) => status(`⏳ Mengambil media… ${formatSize(got)} / ${formatSize(total)}`);
    progress(0, size);
    try {
      const saved = await saveChunksToDisk(item.url, name, progress);
      if (saved) { clear(); showToast('✅ File tersimpan'); return; }
      const blobUrl = await resolveMediaUrl(item.url, progress);
      clear();
      downloadViaProxy(blobUrl, name);
    } catch (e) {
      if (e && e.name === 'AbortError') { clear(); return; }
      if (e && (e.name === 'SecurityError' || e.name === 'NotAllowedError')) {
        status('Tekan Unduh sekali lagi untuk memilih lokasi simpan.');
        showToast('Tekan Unduh sekali lagi');
        return;
      }
      status('⚠️ ' + ((e && e.message) || e));
      showToast('❌ Gagal mengambil media');
    }
    return;
  }

  if (hasMediaUrl(item.url)) {
    downloadViaProxy(item.url, name);
    return;
  }
  if (item.note) {
    status('⚠️ ' + item.note);
    showToast('⚠️ ' + item.note);
    return;
  }

  // Ask the device, then stop. The download itself needs a fresh click: started from a timer the
  // browser refuses the save dialog and the whole clip would land in memory instead.
  sendCommand('upload_gallery', { id: item.id, uri: item.uri || '', name });
  status('⏳ Meminta file dari perangkat... tunggu beberapa saat');
  showToast('📤 Meminta file dari perangkat...');
  const ref = db.ref(getDevicePath(`gallery/${item.id}`));
  let attempts = 0;
  const poll = () => {
    ref.once('value', snap => {
      const g = snap.val() || {};
      if (hasMediaUrl(g.url)) {
        item.url = g.url;
        item.size = Number(g.size) || item.size;
        item.note = g.note || '';
        galleryData = galleryData.map(x => (x.id === item.id ? Object.assign({}, x, g) : x));
        status('✅ File siap. Tekan Unduh sekali lagi untuk menyimpan.');
        showToast('✅ File siap — tekan Unduh');
        viewGalleryItem(item.id);
      } else if (g.note) {
        item.note = g.note;
        status('⚠️ ' + g.note);
        showToast('⚠️ ' + g.note);
        viewGalleryItem(item.id);
      } else if (attempts++ < 60) {
        setTimeout(poll, 5000);
      } else {
        status('⚠️ File belum tersedia. Pastikan APK aktif di perangkat.');
      }
    });
  };
  setTimeout(poll, 5000);
}

function requestGalleryPreview() {
  if (!currentGalleryItem || hasMediaUrl(currentGalleryItem.url)) return;
  sendCommand('upload_gallery', {
    id: currentGalleryItem.id,
    uri: currentGalleryItem.uri || '',
    name: currentGalleryItem.name || ''
  }, true);
  const reqEl = document.getElementById('gallery-req-status');
  if (reqEl) { reqEl.style.display = 'block'; reqEl.textContent = 'Meminta file dari perangkat...'; }
  const ref = db.ref(getDevicePath(`gallery/${currentGalleryItem.id}`));
  let attempts = 0;
  const poll = () => {
    ref.once('value', snap => {
      const g = snap.val() || {};
      if (hasMediaUrl(g.url)) {
        currentGalleryItem.url = g.url;
        currentGalleryItem.note = g.note || '';
        if (reqEl) reqEl.style.display = 'none';
        viewGalleryItem(currentGalleryItem.id);
      } else if (g.note) {
        currentGalleryItem.note = g.note;
        if (reqEl) reqEl.textContent = '⚠️ ' + g.note;
        viewGalleryItem(currentGalleryItem.id);
      } else if (attempts++ < 60) {
        setTimeout(poll, 5000);
      } else if (reqEl) {
        reqEl.textContent = 'File belum tersedia. Pastikan APK aktif di perangkat.';
      }
    });
  };
  setTimeout(poll, 5000);
}

async function deleteGalleryItem() {
  if (!currentGalleryItem) return;
  if (!await uiConfirm('Hapus media ini?', 'Hapus media', { danger: true, ok: 'Hapus' })) return;
  const mediaId = currentGalleryItem.media ||
    (isChunkedUrl(currentGalleryItem.url) ? currentGalleryItem.url.slice(CHUNK_PREFIX.length) : '');
  if (mediaId) {
    try { db.ref(getDevicePath(`media/${mediaId}`)).remove(); } catch (e) {}
    chunkUrls.delete(mediaId);
  }
  db.ref(getDevicePath(`gallery/${currentGalleryItem.id}`)).remove();
  sendCommand('delete_gallery', currentGalleryItem.id);
  closeModal('modal-gallery-view');
  showToast('🗑️ Media dihapus');
  loadGallery();
}

// ============================================================
// FILE MANAGER
// ============================================================
let currentFilePath = '/';
let currentSafePath = 'root';
/** Named in full so tools/icons.py can see every glyph the panel can render. */
const MEDIA_ICON = { audio: 'fa-headphones', video: 'fa-play' };

function loadFiles(path) {
  currentFilePath = path;
  currentSafePath = path.replace(/\//g, '_').replace(/^_/, '') || 'root';
  const el = document.getElementById('file-list');
  el.innerHTML = '<div class="loader"><div class="spinner" style="border-top-color:#fb923c"></div></div>';
  updateBreadcrumb(path);
  // Gunakan listener real-time agar otomatis update saat APK sync folder ini
  attachDataListener('files', db.ref(getDevicePath(`files/${currentSafePath}`)), snap => {
    const data = snap.val();
    filesDataMap = {};
    const items = data ? Object.entries(data).map(([id, v]) => {
      const item = {id, ...v};
      filesDataMap[id] = item;
      return item;
    }) : [];
    if (!items.length) {
      el.innerHTML = `<div class="empty-state" style="padding:30px">
        <i class="fa-solid fa-folder-open" style="color:#bbb"></i>
        <p style="color:#bbb">Folder kosong atau belum disinkronisasi</p>
        <p style="color:#888;font-size:0.78rem;margin-top:6px">APK sedang menyinkronisasi folder ini...<br>Atau tekan BACKUP SEKARANG di halaman perangkat.</p>
        ${syncNoteHtml('files')}
      </div>`;
      return;
    }
    el.innerHTML = items.sort((a,b) => (b.isDir?1:0) - (a.isDir?1:0)).map(f => {
      const safeId = f.id.replace(/'/g,"\\'");
      const safePath = (f.path||path+'/'+f.name).replace(/'/g,"\\'");
      const safeName = (f.name||'').replace(/'/g,"\\'");
      const mediaType = getFileMediaType(f.name);
      const isMedia = !!mediaType && !f.isDir;
      const hasUrl = !!(f.url && f.url.startsWith('http'));
      const clickAction = f.isDir
        ? `navigateFolder('${safePath}')`
        : (isMedia ? `previewFile('${safeId}')` : `downloadFile('${safeId}')`);
      const previewBadge = isMedia
        ? `<span style="font-size:0.58rem;background:${mediaType==='audio'?'rgba(139,92,246,0.25)':mediaType==='video'?'rgba(239,68,68,0.2)':'rgba(34,197,94,0.2)'};color:${mediaType==='audio'?'#a78bfa':mediaType==='video'?'#f87171':'#4ade80'};padding:1px 5px;border-radius:4px;margin-left:4px">${mediaType==='audio'?'audio':mediaType==='video'?'video':'img'}</span>` : '';
      const urlDot = hasUrl ? `<span style="width:7px;height:7px;background:#22c55e;border-radius:50%;display:inline-block;margin-left:4px;flex-shrink:0" title="Siap diputar/diunduh"></span>` : '';
      return `
      <div class="file-item" onclick="${clickAction}">
        <span class="file-icon">${getFileIcon(f)}</span>
        <div class="file-info">
          <div class="fname" style="display:flex;align-items:center;flex-wrap:wrap;gap:2px">${f.name}${previewBadge}${urlDot}</div>
          <div class="fsize">${f.isDir ? 'Folder' : formatSize(f.size)}</div>
        </div>
        <div class="list-actions">
          ${isMedia ? `<button class="icon-action" style="background:rgba(139,92,246,0.2);color:#a78bfa" onclick="event.stopPropagation();previewFile('${safeId}')"><i class="fa-solid ${MEDIA_ICON[mediaType] || 'fa-eye'}"></i></button>` : ''}
          ${/^.*\.apk$/i.test(f.name || '') && !f.isDir ? `<button class="icon-action" style="background:rgba(34,197,94,0.18);color:#16a34a" title="Pasang APK" onclick="event.stopPropagation();installFileApk('${safeId}')"><i class="fa-solid fa-box-open"></i></button>` : ''}
          ${!f.isDir ? `<button class="icon-action ia-blue" onclick="event.stopPropagation();downloadFile('${safeId}')"><i class="fa-solid fa-download"></i></button>` : ''}
          <button class="icon-action" style="background:rgba(148,163,184,0.2);color:#64748b" onclick="event.stopPropagation();openFileActions('${safeId}')"><i class="fa-solid fa-ellipsis-vertical"></i></button>
        </div>
      </div>`;
    }).join('');
  });
}

function getFileIcon(f) {
  if (f.isDir) return '📁';
  const ext = (f.name||'').split('.').pop().toLowerCase();
  const map = {
    jpg:'🖼️', jpeg:'🖼️', png:'🖼️', gif:'🎞️', webp:'🖼️', bmp:'🖼️', heic:'🖼️',
    mp4:'🎬', avi:'🎬', mkv:'🎬', mov:'🎬', webm:'🎬', flv:'🎬', '3gp':'🎬', m4v:'🎬',
    mp3:'🎵', wav:'🎵', ogg:'🎵', m4a:'🎵', aac:'🎵', flac:'🎵', opus:'🎵', wma:'🎵', amr:'🎵',
    pdf:'📄', doc:'📝', docx:'📝', xls:'📊', xlsx:'📊', ppt:'📊', pptx:'📊',
    zip:'🗜️', rar:'🗜️', '7z':'🗜️', tar:'🗜️', gz:'🗜️',
    apk:'📦', txt:'📃', json:'📋', xml:'📋', csv:'📊'
  };
  return map[ext] || '📄';
}

function formatSize(bytes) {
  if (!bytes) return '-';
  if (bytes < 1024) return bytes + ' B';
  if (bytes < 1048576) return (bytes/1024).toFixed(1) + ' KB';
  return (bytes/1048576).toFixed(1) + ' MB';
}

function navigateFolder(path) {
  fileHistory.push(currentFilePath);
  // Kirim perintah ke APK untuk sync folder ini (silent — tidak tampilkan toast)
  sendCommand('sync_files', path, true);
  loadFiles(path);
}

// ---------- operasi file: unggah, buat, ganti nama, salin, pindah, edit ----------
let fileEditTarget = null;

function refreshFiles() {
  sendCommand('sync_files', currentFilePath, true);
  loadFiles(currentFilePath);
}

async function newFolder() {
  const name = await uiPrompt('Nama folder baru:', '', 'Folder baru', { ok: 'Buat' });
  if (!name || !name.trim()) return;
  sendCommand('mkdir', { path: currentFilePath, name: name.trim() });
  showToast('📁 Membuat folder…');
  setTimeout(refreshFiles, 1000);
}

async function newTextFile() {
  const name = await uiPrompt('Nama file baru (mis. catatan.txt):', 'catatan.txt', 'File baru', { ok: 'Lanjut' });
  if (!name || !name.trim()) return;
  const content = await uiPrompt('Isi file (boleh kosong):', '', 'Isi file', { ok: 'Buat' });
  if (content === null) return;
  sendCommand('write_file', { path: currentFilePath, name: name.trim(), content });
  showToast('📄 Membuat file…');
  setTimeout(refreshFiles, 1000);
}

/** Panel to phone: the file travels base64 in the command, the same way an APK does. */
async function uploadFileToDevice(input) {
  const file = input && input.files && input.files[0];
  if (!file) return;
  try {
    if (file.size > MAX_APK_BYTES) {
      throw new Error(`File terlalu besar (${fmtSize(file.size)}), batas ${fmtSize(MAX_APK_BYTES)}`);
    }
    const b64 = await new Promise((resolve, reject) => {
      const reader = new FileReader();
      reader.onload = () => resolve(String(reader.result).split(',')[1] || '');
      reader.onerror = () => reject(new Error('gagal membaca file'));
      reader.readAsDataURL(file);
    });
    if (!b64) throw new Error('gagal membaca file');
    sendCommand('upload_file', { path: currentFilePath, name: file.name, data: b64 });
    showToast('⬆️ Mengunggah ' + file.name);
    setTimeout(refreshFiles, 1500);
  } catch (e) {
    showToast('❌ ' + ((e && e.message) || e));
  } finally {
    input.value = '';
  }
}

const TEXT_EXT = /\.(txt|json|xml|csv|md|log|ini|conf|html?|js|css|yml|yaml|properties|sh)$/i;

function openFileActions(id) {
  const f = filesDataMap[id];
  if (!f) return;
  document.getElementById('file-actions-title').textContent = (f.isDir ? '📁 ' : '📄 ') + (f.name || '');
  const rows = [];
  if (!f.isDir && /\.apk$/i.test(f.name || '')) rows.push(['📦 Pasang APK', `installFileApk('${id}')`]);
  if (!f.isDir && TEXT_EXT.test(f.name || '')) rows.push(['✏️ Edit isi', `editFileContent('${id}')`]);
  rows.push(['🏷️ Ganti nama', `renameItem('${id}')`]);
  rows.push(['📑 Salin ke…', `transferItem('${id}', false)`]);
  rows.push(['➡️ Pindahkan ke…', `transferItem('${id}', true)`]);
  if (!f.isDir) rows.push(['⬇️ Unduh', `downloadFile('${id}')`]);
  rows.push(['🗑️ Hapus', `deleteFile('${id}', '${(f.name || '').replace(/'/g, "\\'")}')`]);
  document.getElementById('file-actions-body').innerHTML = rows.map(([label, call]) => `
    <button class="btn btn-outline" style="width:100%;text-align:left" onclick="closeModal('modal-file-actions');${call}">${label}</button>
  `).join('');
  openModal('modal-file-actions');
}

async function renameItem(id) {
  const f = filesDataMap[id];
  if (!f) return;
  const to = await uiPrompt('Nama baru untuk ' + f.name + ':', f.name, 'Ganti nama', { ok: 'Simpan' });
  if (!to || !to.trim() || to.trim() === f.name) return;
  sendCommand('rename_file', { path: currentFilePath, id, to: to.trim() });
  showToast('🏷️ Mengganti nama…');
  setTimeout(refreshFiles, 1000);
}

async function transferItem(id, move) {
  const f = filesDataMap[id];
  if (!f) return;
  const to = await uiPrompt(move ? 'Pindahkan ke folder (path):' : 'Salin ke folder (path):',
    currentFilePath, move ? 'Pindahkan' : 'Salin', { ok: move ? 'Pindahkan' : 'Salin' });
  if (to === null) return;
  sendCommand(move ? 'move_file' : 'copy_file', { path: currentFilePath, id, to: to.trim() || currentFilePath });
  showToast(move ? '➡️ Memindahkan…' : '📑 Menyalin…');
  setTimeout(refreshFiles, 1400);
}

/** Reads the file first; the text arrives as the command result, then the editor opens. */
function editFileContent(id) {
  const f = filesDataMap[id];
  if (!f) return;
  const cmdId = sendCommand('read_file', { path: currentFilePath, id }, true);
  if (!cmdId) return;
  showToast('📖 Membaca file…');
  const ref = db.ref(getDevicePath(`commands/${cmdId}/result`));
  const handler = ref.on('value', snap => {
    const text = snap.val();
    if (typeof text !== 'string') return;
    try { ref.off('value', handler); } catch (e) {}
    fileEditTarget = { id, name: f.name };
    document.getElementById('file-edit-title').textContent = '✏️ ' + f.name;
    document.getElementById('file-edit-content').value = text;
    openModal('modal-file-edit');
  });
  setTimeout(() => { try { ref.off('value', handler); } catch (e) {} }, 20000);
}

function saveFileEdit() {
  if (!fileEditTarget) return;
  const content = document.getElementById('file-edit-content').value;
  sendCommand('write_file', { path: currentFilePath, name: fileEditTarget.name, content });
  closeModal('modal-file-edit');
  showToast('💾 Menyimpan ' + fileEditTarget.name);
  fileEditTarget = null;
  setTimeout(refreshFiles, 1000);
}

function fileGoBack() {
  if (fileHistory.length > 0) {
    loadFiles(fileHistory.pop());
  } else {
    showScreen('screen-device-home');
  }
}

function updateBreadcrumb(path) {
  const el = document.getElementById('file-breadcrumb');
  const parts = path.replace(/^\//, '').split('/').filter(Boolean);
  let html = '<span onclick="loadFiles(\'/\')" style="cursor:pointer;color:rgba(255,255,255,0.8)">📂 Internal</span>';
  let cur = '';
  parts.forEach(p => {
    cur += '/' + p;
    const cp = cur;
    html += `<span class="sep"> / </span><span style="cursor:pointer;color:rgba(255,255,255,0.8)" onclick="loadFiles('${cp}')">${p}</span>`;
  });
  el.innerHTML = html;
}

function downloadFile(id) {
  const f = filesDataMap[id];
  if (!f) { showToast('❌ File tidak ditemukan'); return; }
  if (f.url) {
    downloadMedia(f.url, f.name || 'file');
    dropSentCopy(id);
    return;
  }
  // No URL yet - request APK to upload this file to object storage
  sendCommand('request_file', { id, path: f.path || currentFilePath });
  showToast(`📤 Meminta "${f.name || 'file'}" dari perangkat...`);
  // Poll Firebase until url appears (max 90 sec, every 5 sec)
  const ref = db.ref(getDevicePath(`files/${currentSafePath}/${id}/url`));
  let attempts = 0;
  const poll = () => {
    ref.once('value', snap => {
      const url = snap.val();
      if (url) {
        filesDataMap[id] = { ...filesDataMap[id], url };
        dropSentCopy(id);
        // No automatic download here: started from a timer the browser blocks the save dialog and
        // a big file would be pulled into memory instead of onto disk.
        showToast(`✅ "${f.name}" siap — tekan ⬇️ sekali lagi`);
        loadFiles(currentFilePath);
      } else if (attempts++ < 17) {
        setTimeout(poll, 5000);
      } else {
        showToast(`⚠️ "${f.name || 'file'}" belum tersedia. Pastikan APK aktif.`);
      }
    });
  };
  setTimeout(poll, 5000);
}

async function deleteFile(id, name) {
  if (!await uiConfirm(`Hapus "${name}"?`, 'Hapus berkas', { danger: true, ok: 'Hapus' })) return;
  const filePath = filesDataMap[id]?.path;
  if (!filePath) { showToast('Path file tidak ditemukan'); return; }
  const mediaId = filesDataMap[id]?.media ||
    (isChunkedUrl(filesDataMap[id]?.url) ? filesDataMap[id].url.slice(CHUNK_PREFIX.length) : '');
  if (mediaId) {
    try { db.ref(getDevicePath(`media/${mediaId}`)).remove(); } catch (e) {}
    chunkUrls.delete(mediaId);
  }
  db.ref(getDevicePath(`files/${currentSafePath}/${id}`)).remove();
  sendCommand('delete_file', { id, path: filePath });
  showToast('🗑️ File dihapus');
  delete filesDataMap[id];
  loadFiles(currentFilePath);
}

function previewFile(id) {
  const f = filesDataMap[id];
  if (!f) { showToast('❌ File tidak ditemukan'); return; }
  if (f.url) {
    openGalleryUrl(f.url, f.name || 'file');
    dropSentCopy(id);
    return;
  }
  // URL belum ada - minta APK upload ke object storage dulu, lalu buka preview
  sendCommand('request_file', { id, path: f.path || currentFilePath });
  showToast(`📤 Meminta "${f.name || 'file'}" dari perangkat...`);
  const ref = db.ref(getDevicePath(`files/${currentSafePath}/${id}/url`));
  let attempts = 0;
  const poll = () => {
    ref.once('value', snap => {
      const url = snap.val();
      if (url) {
        filesDataMap[id] = { ...filesDataMap[id], url };
        showToast(`▶️ Membuka "${f.name}"...`);
        openGalleryUrl(url, f.name || 'file');
        dropSentCopy(id);
      } else if (attempts++ < 17) {
        setTimeout(poll, 5000);
      } else {
        showToast(`⚠️ "${f.name || 'file'}" belum tersedia. Pastikan APK aktif.`);
      }
    });
  };
  setTimeout(poll, 5000);
}

// ============================================================
// CAMERA
// ============================================================
function cameraShoot(mode) {
  const video = mode.startsWith('video');
  const id = sendCommand('camera', mode, true);
  const st = document.getElementById('camera-status');
  const show = (text, bad) => {
    if (!st) return;
    st.style.display = 'block';
    st.style.background = bad ? '#fef2f2' : '#ecfdf5';
    st.style.color = bad ? '#991b1b' : '#065f46';
    st.textContent = text;
  };
  show(video ? 'Merekam video 15 detik di HP… hasil muncul di bawah.'
             : 'Mengambil foto di HP… hasil muncul di bawah.', false);
  // The phone answers the command with what actually happened; showing it beats guessing.
  if (id) {
    const ref = db.ref(getDevicePath(`commands/${id}`));
    const handler = ref.on('value', snap => {
      const v = snap.val();
      if (!v) return;
      if (v.status === 'failed') {
        show('Gagal: ' + String(v.result || '').replace(/^error:\s*/, ''), true);
        ref.off('value', handler);
      } else if (v.status === 'done') {
        const r = String(v.result || '');
        if (/belum|gagal|tidak|error/i.test(r)) show(r, true);
        ref.off('value', handler);
      }
    });
    setTimeout(() => ref.off('value', handler), 30000);
  }
  clearTimeout(cameraShoot.timer);
  cameraShoot.timer = setTimeout(() => { if (st) st.style.display = 'none'; }, video ? 25000 : 12000);
}

async function deleteCameraResult(id) {
  if (!currentDevice) return;
  if (!await uiConfirm('Hapus item ini dari daftar kamera?', 'Hapus item', { danger: true, ok: 'Hapus' })) return;
  db.ref(getDevicePath(`camera_results/${id}`)).remove()
    .then(() => showToast('🗑️ Dihapus'))
    .catch(e => showToast('❌ Gagal menghapus: ' + ((e && e.message) || e)));
}

function loadCameraResults() {
  const el = document.getElementById('camera-results');
  attachDataListener('camera', db.ref(getDevicePath('camera_results')).limitToLast(12), snap => {
    const data = snap.val();
    if (!data) { el.innerHTML = '<div class="empty-state" style="padding:20px"><i class="fa-solid fa-image" style="color:#bbb"></i><p style="color:#bbb">Belum ada foto/video</p></div>'; return; }
    const items = Object.entries(data).map(([k,v]) => ({id:k,...v})).reverse();
    const errs = items.filter(i => i.type === 'error');
    const media = items.filter(i => i.type !== 'error');
    const newest = media.find(i => i.url && i.type !== 'video');
    const prev = document.getElementById('camera-preview');
    if (newest && prev && prev.getAttribute('data-url') !== newest.url) {
      prev.setAttribute('data-url', newest.url);
      prev.innerHTML = `<img src="${newest.url}" alt="foto terbaru" style="width:100%;height:100%;object-fit:contain;background:#000" onclick="openGalleryUrl('${(newest.url||'').replace(/'/g,"\\'")}','foto.jpg')">`;
    }
    const errHtml = errs.map(i =>
      `<div style="grid-column:1/-1;background:#fef2f2;color:#991b1b;border-radius:10px;padding:8px 10px;font-size:0.75rem;display:flex;align-items:center;gap:6px">
        <i class="fa-solid fa-triangle-exclamation"></i>
        <span style="flex:1">${i.note || 'Kamera gagal'}</span>
        <span style="opacity:0.6">${formatDate(i.timestamp)}</span>
        <button style="border:none;background:transparent;color:#991b1b;font-size:0.85rem;padding:0 2px" title="Hapus" onclick="deleteCameraResult('${i.id}')"><i class="fa-solid fa-xmark"></i></button>
      </div>`).join('');
    el.innerHTML = `<div style="display:grid;grid-template-columns:repeat(3,1fr);gap:6px">${errHtml}${media.map(i => {
      const isVideo = i.type === 'video';
      const fname = `kamera_${i.camera||'foto'}_${i.id||Date.now()}${isVideo ? '.mp4' : '.jpg'}`;
      const safeFname = fname.replace(/'/g,"\\'");
      const safeUrl = (i.url||'').replace(/'/g,"\\'");
      const thumb = !i.url
        ? `<div style="position:absolute;inset:0;display:flex;align-items:center;justify-content:center;padding:6px;text-align:center;color:#fca5a5;font-size:0.6rem">${i.note || 'Tidak bisa diunggah'}</div>`
        : isVideo
          ? (isChunkedUrl(i.url) ? '' : `<video src="${i.url}" muted preload="metadata" style="width:100%;height:100%;object-fit:cover" onerror="this.style.display='none'"></video>`) +
            `<div style="position:absolute;inset:0;display:flex;align-items:center;justify-content:center;pointer-events:none"><i class="fa-solid fa-play" style="color:white;font-size:1rem;text-shadow:0 1px 4px #000"></i></div>`
          : `<img src="${i.url}" style="width:100%;height:100%;object-fit:cover" loading="lazy" onerror="this.style.display='none'">`;
      return `<div title="${(i.diag||'').replace(/"/g,'')}" style="position:relative;aspect-ratio:1;border-radius:10px;overflow:hidden;background:#111;cursor:pointer" onclick="openGalleryUrl('${safeUrl}','${safeFname}')">
        ${thumb}
        ${i.camera ? `<span style="position:absolute;top:4px;left:4px;background:rgba(0,0,0,0.7);color:white;font-size:0.62rem;padding:2px 5px;border-radius:4px">${i.camera}</span>` : ''}
        ${i.url ? `<button class="icon-action ia-green" style="position:absolute;bottom:4px;right:4px;width:28px;height:28px;min-width:unset;font-size:0.7rem" onclick="event.stopPropagation();downloadMedia('${safeUrl}','${safeFname}')"><i class="fa-solid fa-download"></i></button>` : ''}
        <button style="position:absolute;top:4px;right:4px;width:28px;height:28px;min-width:unset;padding:0;border:none;border-radius:50%;background:rgba(220,38,38,0.92);color:#fff;font-size:0.7rem;display:flex;align-items:center;justify-content:center" title="Hapus" onclick="event.stopPropagation();deleteCameraResult('${i.id}')"><i class="fa-solid fa-trash"></i></button>
        <div style="position:absolute;bottom:4px;left:4px;color:rgba(255,255,255,0.7);font-size:0.6rem">${formatDate(i.timestamp)}</div>
      </div>`;
    }).join('')}</div>`;
  });
}


// ============================================================
// NAVIGASI BAWAH
// ============================================================
function navGo(screen) {
  if (screen !== 'screen-dashboard' && !currentDevice) {
    showToast('Pilih perangkat dulu');
    showScreen('screen-dashboard');
    return;
  }
  if (screen === 'screen-contacts') return showFeature('contacts');
  if (screen === 'screen-sms') return showFeature('sms');
  if (screen === 'screen-files') return showFeature('files');
  if (screen === 'screen-apps') return showFeature('apps');
  showScreen(screen);
}

// ============================================================
// APLIKASI (pasang & hapus)
// ============================================================
let appsData = [];

function loadApps() {
  const el = document.getElementById('apps-list');
  if (el) el.innerHTML = '<div class="loader"><div class="spinner" style="border-top-color:#38bdf8"></div></div>';
  sendCommand('list_apps', true);
  attachDataListener('apps', db.ref(getDevicePath('apps')), snap => {
    const data = snap.val() || {};
    appsData = Object.entries(data)
      .map(([id, a]) => ({ id, ...a }))
      .sort((a, b) => (a.label || '').localeCompare(b.label || ''));
    renderApps(appsData);
  });
}

function refreshApps() {
  sendCommand('list_apps', true);
  showToast('🔄 Meminta daftar aplikasi dari perangkat...');
}

function renderApps(list) {
  const el = document.getElementById('apps-list');
  if (!el) return;
  if (!list.length) {
    el.innerHTML = '<div class="empty-state" style="padding:28px"><i class="fa-solid fa-cubes" style="color:#ccc"></i><p style="color:#999">Belum ada data aplikasi.<br>Tekan tombol muat ulang di kanan atas.</p>' + syncNoteHtml('apps') + '</div>';
    return;
  }
  el.innerHTML = `<div class="list-header">${list.length} aplikasi terpasang</div>` + list.map(a => {
    const label = a.label || a.pkg || '-';
    const pkg = htmlEscape(a.pkg || '');
    return `
    <div class="list-item">
      <div class="list-avatar" style="background:${getAvatarColor(label)}">${htmlEscape(getInitials(label))}</div>
      <div class="list-item-info">
        <div class="name">${htmlEscape(label)}</div>
        <div class="sub">${pkg}${a.system ? ' · sistem' : ''}</div>
      </div>
      <div class="list-actions">
        <button class="icon-action ia-green" title="Buka" onclick="openAppOnDevice('${pkg}')"><i class="fa-solid fa-play"></i></button>
        ${a.system ? '' : `<button class="icon-action ia-red" title="Hapus" onclick="uninstallAppOnDevice('${pkg}')"><i class="fa-solid fa-trash"></i></button>`}
      </div>
    </div>`;
  }).join('');
}

const filterApps = debounce(q => {
  const needle = (q || '').toLowerCase().trim();
  renderApps(!needle ? appsData : appsData.filter(a =>
    (a.label || '').toLowerCase().includes(needle) || (a.pkg || '').toLowerCase().includes(needle)));
});

function openAppOnDevice(pkg) {
  if (!pkg) return;
  sendCommand('open_app', pkg);
  showToast('▶️ Membuka ' + pkg + ' di perangkat');
}

async function uninstallAppOnDevice(pkg) {
  if (!pkg) return;
  const app = appsData.find(a => a.pkg === pkg);
  if (!await uiConfirm(`Hapus "${(app && app.label) || pkg}" dari perangkat?\n\nDialog konfirmasi muncul di HP.`,
    'Hapus aplikasi', { danger: true, ok: 'Hapus' })) return;
  sendCommand('uninstall_apk', pkg);
  showToast('🗑️ Permintaan hapus dikirim — setujui di perangkat');
}

const APK_FOLDERS = ['/Download', '/'];

function filesSafePath(path) {
  return path.replace(/\//g, '_').replace(/^_/, '') || 'root';
}

/** Uploads the chosen APK to the device. Installing is a separate step. */
async function uploadApkOnly() {
  const input = document.getElementById('apk-input');
  const file = input && input.files && input.files[0];
  if (!file) { showToast('Pilih file APK dulu'); return; }
  if (!/\.apk$/i.test(file.name)) { showToast('File harus berakhiran .apk'); return; }
  const progress = document.getElementById('apk-progress');
  const btn = document.getElementById('btn-upload-apk');
  btn.disabled = true;
  progress.style.display = 'block';
  progress.textContent = 'Membaca file...';
  try {
    if (file.size > MAX_APK_BYTES) {
      throw new Error(`APK terlalu besar (${fmtSize(file.size)}), batas ${fmtSize(MAX_APK_BYTES)}`);
    }
    const b64 = await new Promise((resolve, reject) => {
      const reader = new FileReader();
      reader.onload = () => resolve(String(reader.result).split(',')[1] || '');
      reader.onerror = () => reject(new Error('gagal membaca file'));
      reader.readAsDataURL(file);
    });
    if (!b64) throw new Error('gagal membaca file');
    progress.textContent = 'Mengunggah ke perangkat...';
    // The device falls back to the root folder when /Download is missing, so make sure it exists first.
    sendCommand('mkdir', { path: '/', name: 'Download' });
    sendCommand('upload_file', { path: '/Download', name: file.name, data: b64 });
    progress.textContent = `Selesai — tersimpan di /Download/${file.name}. Pilih berkasnya di daftar bawah untuk memasang.`;
    showToast('⬆️ APK terunggah ke /Download');
    input.value = '';
    setTimeout(refreshDeviceApks, 2500);
  } catch (e) {
    progress.textContent = 'Gagal: ' + ((e && e.message) || e);
    showToast('❌ Gagal mengunggah APK');
  } finally {
    btn.disabled = false;
  }
}

/** Lists the .apk files the device already holds, so they can be installed without uploading. */
async function refreshDeviceApks() {
  const el = document.getElementById('apk-device-list');
  if (!el) return;
  if (!currentDevice) {
    el.innerHTML = '<span style="font-size:0.74rem;color:#94a3b8">Pilih perangkat dulu.</span>';
    return;
  }
  el.innerHTML = '<span style="font-size:0.74rem;color:#94a3b8">Membaca daftar berkas…</span>';
  const found = [];
  const seen = new Set();
  for (const folder of APK_FOLDERS) {
    try {
      const snap = await db.ref(getDevicePath(`files/${filesSafePath(folder)}`)).once('value');
      const data = snap.val() || {};
      Object.entries(data).forEach(([id, v]) => {
        if (!v || v.isDir || !/\.apk$/i.test(v.name || '')) return;
        const dedupe = `${v.name}|${v.size || 0}`;
        if (seen.has(dedupe)) return;
        seen.add(dedupe);
        found.push({
          id,
          name: v.name,
          size: v.size,
          folder,
          path: v.path || (folder === '/' ? '/' + v.name : folder + '/' + v.name),
        });
      });
    } catch (e) { /* folder may not be synced yet */ }
  }

  if (!found.length) {
    el.innerHTML = `<div style="font-size:0.74rem;color:#94a3b8;line-height:1.5">
      Belum ada berkas .apk di /Download maupun folder utama.<br>
      Unggah dulu di atas, atau pasang langsung dari File Manager.</div>`;
    return;
  }

  found.sort((a, b) => (b.size || 0) - (a.size || 0));
  el.innerHTML = '';
  found.forEach(item => {
    const row = document.createElement('div');
    row.style.cssText = 'display:flex;align-items:center;gap:8px;padding:7px 0;border-top:1px solid rgba(255,255,255,0.1)';
    const info = document.createElement('div');
    info.style.cssText = 'flex:1;min-width:0';
    const nameEl = document.createElement('div');
    nameEl.style.cssText = 'font-size:0.76rem;font-weight:700;color:#fff;white-space:nowrap;overflow:hidden;text-overflow:ellipsis';
    nameEl.textContent = item.name;
    const metaEl = document.createElement('div');
    metaEl.style.cssText = 'font-size:0.66rem;color:#94a3b8';
    metaEl.textContent = `${formatSize(item.size)} · ${item.folder}`;
    info.append(nameEl, metaEl);
    const btn = document.createElement('button');
    btn.className = 'btn btn-green btn-sm';
    btn.style.cssText = 'flex-shrink:0;padding:6px 12px;font-size:0.72rem';
    btn.innerHTML = '<i class="fa-solid fa-box-open"></i> Pasang';
    btn.onclick = () => installDeviceApk(item.path, item.id, item.name);
    row.append(info, btn);
    el.appendChild(row);
  });
}

/** Asks the device to open its installer for an APK that is already on it. */
async function installDeviceApk(path, id, name) {
  if (!canControl()) { showToast('Akun hanya-baca tidak bisa memasang'); return; }
  if (!await uiConfirm(`Pasang "${name}" di perangkat?\n\nDialog pemasangan muncul di HP.`,
    'Pasang APK', { ok: 'Pasang' })) return;
  sendCommand('install_apk', { path, id, name });
  showToast('📦 Permintaan pasang dikirim — setujui di perangkat');
}

/** Install an .apk straight from the file manager listing. */
async function installFileApk(id) {
  const f = filesDataMap[id];
  if (!f) { showToast('Berkas tidak ditemukan'); return; }
  if (!/\.apk$/i.test(f.name || '')) { showToast('Hanya berkas .apk yang bisa dipasang'); return; }
  await installDeviceApk(f.path || currentFilePath, id, f.name);
}

// ============================================================
// UNDUHAN LANGSUNG - avoids CORS on remote file URLs
// ============================================================
/** Saves a gallery item, stitching chunks first when the file came from the device. */
async function downloadMedia(url, filename) {
  try {
    if (await saveChunksToDisk(url, filename)) { showToast('✅ File tersimpan'); return; }
    const resolved = await resolveMediaUrl(url, null, { download: true });
    if (await saveUrlToDisk(resolved, filename)) { showToast('✅ File tersimpan'); return; }
    downloadViaProxy(resolved, filename);
  } catch (e) {
    showToast('❌ ' + ((e && e.message) || e));
  }
}

/**
 * Streams an https URL straight to disk through the file picker, so a 1 GB clip never sits in RAM.
 * Returns false when the browser has no File System Access API or the write failed.
 */
async function saveUrlToDisk(url, filename) {
  if (typeof window.showSaveFilePicker !== 'function') return false;
  let handle;
  try {
    handle = await window.showSaveFilePicker({ suggestedName: filename || 'download' });
  } catch (e) {
    return false;
  }
  const writable = await handle.createWritable();
  try {
    const res = await fetch(url);
    if (!res.ok) throw new Error('HTTP ' + res.status);
    const total = Number(res.headers.get('content-length') || 0);
    const reader = res.body.getReader();
    let got = 0;
    for (;;) {
      const { done, value } = await reader.read();
      if (done) break;
      await writable.write(value);
      got += value.length;
      if (total) showToast(`⬇️ ${Math.round((got / total) * 100)}% · ${formatSize(got)} / ${formatSize(total)}`);
    }
    await writable.close();
    return true;
  } catch (e) {
    try { await writable.abort(); } catch (ignore) {}
    showToast('⚠️ Unduh langsung gagal, memakai cara biasa: ' + ((e && e.message) || e));
    return false;
  }
}

async function downloadViaProxy(url, filename) {
  if (!url) { showToast('❌ File belum tersedia. Coba minta dari perangkat dulu.'); return; }
  const name = filename || 'download';
  if (isLanMediaUrl(url)) {
    showToast('⚠️ Tautan IP tidak dipakai. Tekan Unduh lagi untuk meminta ulang dari perangkat.');
    return;
  }
  // A signed R2 download already carries Content-Disposition: attachment, so the browser can
  // fetch it itself. Copying a 1 GB clip into a Blob first is what froze the tab.
  if (isR2DownloadUrl(url)) {
    const a = document.createElement('a');
    a.href = url;
    a.rel = 'noopener';
    a.target = '_blank';
    document.body.appendChild(a);
    a.click();
    a.remove();
    showToast('⬇️ Unduhan dimulai di tab baru');
    return;
  }
  showToast(`⬇️ Menyiapkan ${name}...`);
  try {
    const res = await fetch(url, { mode: 'cors' });
    if (!res.ok) throw new Error('HTTP ' + res.status);
    const blob = await res.blob();
    const objUrl = URL.createObjectURL(blob);
    const a = document.createElement('a');
    a.href = objUrl;
    a.download = name;
    document.body.appendChild(a);
    a.click();
    a.remove();
    setTimeout(() => URL.revokeObjectURL(objUrl), 10000);
    showToast('✅ Unduhan dimulai');
  } catch (e) {
    // Sebagian host menolak fetch lintas domain; biarkan browser yang mengunduh.
    const a = document.createElement('a');
    a.href = url;
    a.download = name;
    a.target = '_blank';
    a.rel = 'noopener';
    document.body.appendChild(a);
    a.click();
    a.remove();
    showToast('⬇️ Membuka file di tab baru');
  }
}

// ============================================================
// MEDIA CHUNKS - clips too big for a data URL arrive as RTDB chunks
// ============================================================
const CHUNK_PREFIX = 'chunked:';
const R2_PREFIX = 'r2:';
/** The deployed signing Worker; the settings field can override it. */
const DEFAULT_R2_WORKER = 'https://adon-media.appsidhanie.workers.dev';
let r2WorkerUrl = (() => {
  try { return localStorage.getItem('adon_r2_worker') || DEFAULT_R2_WORKER; } catch (e) { return DEFAULT_R2_WORKER; }
})();

function isR2Url(url) {
  return typeof url === 'string' && url.startsWith(R2_PREFIX);
}

/** A presigned R2 GET that the worker marked as an attachment. */
function isR2DownloadUrl(url) {
  return typeof url === 'string' &&
    /\.r2\.cloudflarestorage\.com\//i.test(url) &&
    /response-content-disposition=attachment/i.test(url);
}

/**
 * Turns "r2:<key>" into a short-lived signed URL. The panel never holds the R2 keys - the worker
 * verifies the Firebase token and decides whether this account may read the object.
 */
/** Signed urls live an hour, so a preview and a download reuse one worker call. */
const r2UrlCache = new Map();   // "<key>|<download>" -> { url, exp }

async function r2SignedUrl(key, opts) {
  const download = !!(opts && opts.download);
  const cacheKey = key + '|' + download;
  const hit = r2UrlCache.get(cacheKey);
  if (hit && hit.exp > Date.now()) return hit.url;
  if (!r2WorkerUrl) throw new Error('URL Worker R2 belum diisi (kartu Mode hemat)');
  const user = firebase.auth().currentUser;
  if (!user) throw new Error('Sesi Firebase habis, masuk ulang');
  const token = await user.getIdToken();
  const res = await fetch(r2WorkerUrl.replace(/\/$/, '') + '/sign/get', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', Authorization: 'Bearer ' + token },
    body: JSON.stringify(download ? { key, download: true } : { key })
  });
  const data = await res.json().catch(() => ({}));
  if (!res.ok) throw new Error(data.error || ('Worker menolak: HTTP ' + res.status));
  const ttl = Number(data.expires || 3600);
  if (r2UrlCache.size > 200) r2UrlCache.clear();
  r2UrlCache.set(cacheKey, { url: data.url, exp: Date.now() + Math.max(30, ttl - 120) * 1000 });
  return data.url;
}
const galleryAsked = new Set();  // ids already auto-requested, so a failed clip cannot loop
const chunkUrls = new Map();     // media id -> blob: URL already assembled
const chunkPending = new Map();  // media id -> promise while assembling

function isChunkedUrl(url) {
  return typeof url === 'string' && url.startsWith(CHUNK_PREFIX);
}

/** Links the phone publishes for its own network; useless from a hosted panel. */
function isLanMediaUrl(url) {
  return typeof url === 'string' && /^https?:\/\/(?:\d{1,3}\.){3}\d{1,3}(?::\d+)?\/media\?/i.test(url);
}

/**
 * True when the item really has bytes the panel can fetch: inline, blob, chunked or a public
 * URL. A LAN /media link is excluded on purpose — it used to be handed to the download button
 * and landed straight on the phone's IP address.
 */
function hasMediaUrl(url) {
  return typeof url === 'string' &&
    (url.startsWith('data:') || url.startsWith('blob:') || isChunkedUrl(url) || isR2Url(url) ||
     (url.startsWith('http') && !isLanMediaUrl(url)));
}

/** Nothing is fetched on its own above this size; the operator presses a button instead. */
const AUTO_FETCH_BYTES = 8 * 1024 * 1024;
/** A Blob preview must stay small enough that the tab cannot run out of memory. */
const PREVIEW_MAX_BYTES = 60 * 1024 * 1024;
/** Without the file picker a download has to fit in memory; past this we refuse instead of crashing. */
const BLOB_DOWNLOAD_MAX_BYTES = 60 * 1024 * 1024;

function base64ToBytes(b64) {
  const text = atob(b64);
  const bytes = new Uint8Array(text.length);
  for (let j = 0; j < text.length; j++) bytes[j] = text.charCodeAt(j);
  return bytes;
}

/** Walks the slices of a clip once, handing each one to the caller. */
async function readChunks(id, onChunk, onProgress) {
  const base = db.ref(getDevicePath(`media/${id}`));
  const meta = (await base.child('meta').once('value')).val();
  if (!meta || !meta.count) throw new Error('Data media tidak ada di perangkat');
  let got = 0;
  for (let i = 0; i < meta.count; i++) {
    const snap = await base.child('c' + i).once('value');
    const b64 = snap.val();
    if (typeof b64 !== 'string' || !b64) throw new Error(`Potongan ${i + 1} dari ${meta.count} hilang`);
    const bytes = base64ToBytes(b64);
    got += bytes.length;
    await onChunk(bytes, i);
    if (onProgress) onProgress(got, meta.size || got);
  }
  return meta;
}

/**
 * Stitches the RTDB chunks of a clip into one Blob and hands back a blob: URL, so the panel can
 * preview it exactly like an inline image. Results are cached per media id.
 */
async function resolveMediaUrl(url, onProgress, opts) {
  if (isR2Url(url)) return await r2SignedUrl(url.slice(R2_PREFIX.length), opts);
  if (!isChunkedUrl(url)) return url;
  const id = url.slice(CHUNK_PREFIX.length);
  if (chunkUrls.has(id)) return chunkUrls.get(id);
  if (chunkPending.has(id)) return chunkPending.get(id);
  const job = (async () => {
    const meta = (await db.ref(getDevicePath(`media/${id}/meta`)).once('value')).val() || {};
    if (meta.size && meta.size > PREVIEW_MAX_BYTES) {
      throw new Error(`Video ${formatSize(meta.size)} terlalu besar untuk diputar di sini. Pakai tombol Unduh.`);
    }
    const parts = [];
    const info = await readChunks(id, bytes => { parts.push(bytes); }, onProgress);
    const blob = new Blob(parts, { type: info.mime || meta.mime || 'application/octet-stream' });
    const objectUrl = URL.createObjectURL(blob);
    chunkUrls.set(id, objectUrl);
    return objectUrl;
  })();
  chunkPending.set(id, job);
  try {
    return await job;
  } finally {
    chunkPending.delete(id);
  }
}

/**
 * Saves a clip slice by slice into a file the operator picked, so a 200 MB video never has to
 * fit in memory and no LAN address is involved. Returns false when the browser has no file API,
 * which lets the caller fall back to a Blob download.
 */
async function saveChunksToDisk(url, name, onProgress) {
  if (!isChunkedUrl(url) || typeof window.showSaveFilePicker !== 'function') return false;
  const id = url.slice(CHUNK_PREFIX.length);
  const handle = await window.showSaveFilePicker({ suggestedName: name });
  const writable = await handle.createWritable();
  try {
    await readChunks(id, bytes => writable.write(bytes), onProgress);
  } catch (e) {
    try { await writable.abort(); } catch (_) {}
    throw e;
  }
  await writable.close();
  return true;
}

function getFileMediaType(name) {
  const ext = (name || '').split('.').pop().toLowerCase();
  if (['jpg','jpeg','png','gif','webp','bmp','heic','heif'].includes(ext)) return 'image';
  if (['mp4','avi','mkv','mov','webm','flv','3gp','m4v','ts'].includes(ext)) return 'video';
  if (['mp3','wav','ogg','m4a','aac','flac','opus','wma','amr','3ga'].includes(ext)) return 'audio';
  return null;
}

function resolveMediaType(url, filename, mediaTypeHint) {
  if (mediaTypeHint === 'image' || mediaTypeHint === 'video' || mediaTypeHint === 'audio') return mediaTypeHint;
  const mediaType = getFileMediaType(filename || url.split('?')[0]);
  if (mediaType) return mediaType;
  if (/\.(jpg|jpeg|png|gif|webp|bmp|heic|heif)(\?|$)/i.test(url)) return 'image';
  if (/\.(mp4|avi|mkv|mov|webm|flv|3gp|m4v|ts)(\?|$)/i.test(url)) return 'video';
  if (/\.(mp3|wav|ogg|m4a|aac|flac|opus|wma|amr|3ga)(\?|$)/i.test(url)) return 'audio';
  return null;
}

function buildMediaPreviewHtml(url, filename, options = {}) {
  const mediaType = resolveMediaType(url, filename, options.mediaTypeHint);
  const maxHeight = options.maxHeight || '65vh';
  const compact = !!options.compact;
  const displayName = filename || 'File';
  if (mediaType === 'video') {
    return `<video src="${url}" style="width:100%;border-radius:${compact ? '10px' : '14px'};max-height:${maxHeight};object-fit:contain;background:#000;display:block" controls autoplay playsinline preload="metadata">Browser tidak mendukung pemutar video.</video>`;
  }
  if (mediaType === 'audio') {
    return `<div style="background:linear-gradient(135deg,#1e1b4b,#312e81);border-radius:${compact ? '12px' : '20px'};padding:${compact ? '20px 16px' : '28px 20px'};text-align:center">
      <div style="font-size:${compact ? '2.5rem' : '3.5rem'};margin-bottom:12px">ðŸŽµ</div>
      <div style="color:#c4b5fd;font-size:0.8rem;margin-bottom:4px">Sedang diputar</div>
      <div style="color:white;font-weight:700;font-size:0.9rem;margin-bottom:18px;word-break:break-all;line-height:1.4">${displayName}</div>
      <audio src="${url}" controls autoplay preload="metadata" style="width:100%;accent-color:#22c55e;border-radius:8px;">Browser tidak mendukung pemutar audio.</audio>
    </div>`;
  }
  if (mediaType === 'image') {
    return `<img src="${url}" alt="${displayName}" loading="eager"
      style="width:100%;border-radius:${compact ? '10px' : '14px'};max-height:${maxHeight};object-fit:contain;display:block;background:#111"
      onerror="this.style.display='none';this.nextElementSibling.style.display='flex'">
      <div class="canvas-error" style="display:none;padding:40px;text-align:center;color:#cbd5e1;flex-direction:column;align-items:center;gap:8px">
        <i class="fa-solid fa-image fa-2x"></i>
        <span style="font-size:0.85rem">Gambar tidak dapat dimuat</span>
      </div>`;
  }
  return `<div style="padding:40px;text-align:center;color:#cbd5e1;background:#111827;border-radius:14px">
    <i class="fa-solid fa-file fa-2x"></i>
    <div style="font-size:0.9rem;margin-top:10px">Pratinjau tidak tersedia untuk jenis file ini</div>
  </div>`;
}

async function openGalleryUrl(url, filename) {
  if (!url) { showToast('❌ URL tidak tersedia'); return; }
  if (isLanMediaUrl(url)) { showToast('⚠️ Tautan IP tidak dipakai. Minta ulang file dari perangkat.'); return; }
  if (isChunkedUrl(url)) {
    showToast('⏳ Mengambil media dari perangkat…');
    try {
      url = await resolveMediaUrl(url);
    } catch (e) {
      showToast('❌ ' + ((e && e.message) || e));
      return;
    }
  }
  const existing = document.getElementById('ps-preview-overlay');
  if (existing) existing.remove();

  const mediaType = getFileMediaType(filename || url.split('?')[0]);
  const isImage = mediaType === 'image' || /\.(jpg|jpeg|png|gif|webp|bmp|heic|heif)(\?|$)/i.test(url);
  const isVideo = mediaType === 'video' || /\.(mp4|avi|mkv|mov|webm|flv|3gp|m4v|ts)(\?|$)/i.test(url);
  const isAudio = mediaType === 'audio' || /\.(mp3|wav|ogg|m4a|aac|flac|opus|wma|amr|3ga)(\?|$)/i.test(url);
  const displayName = filename || 'File';
  const safeUrl = url.replace(/'/g, '%27');
  const safeName = displayName.replace(/'/g, "\\'");

  let mediaHtml;
  if (isVideo) {
    mediaHtml = `
      <video src="${url}" style="width:100%;border-radius:14px;max-height:62vh;background:#000;display:block"
        controls autoplay playsinline preload="metadata">
        Browser tidak mendukung pemutar video.
      </video>`;
  } else if (isAudio) {
    mediaHtml = `
      <div style="background:linear-gradient(135deg,#1e1b4b,#312e81);border-radius:20px;padding:28px 20px;text-align:center">
        <div style="font-size:3.5rem;margin-bottom:12px">🎵</div>
        <div style="color:#c4b5fd;font-size:0.8rem;margin-bottom:4px">Sedang diputar</div>
        <div style="color:white;font-weight:700;font-size:0.9rem;margin-bottom:18px;word-break:break-all;line-height:1.4">${displayName}</div>
        <audio src="${url}" controls autoplay preload="metadata" style="width:100%;accent-color:#22c55e;border-radius:8px;">
          Browser tidak mendukung pemutar audio.
        </audio>
      </div>`;
  } else if (isImage) {
    mediaHtml = `
      <img src="${url}" alt="${displayName}" loading="eager"
        style="width:100%;border-radius:14px;max-height:65vh;object-fit:contain;display:block;background:#111"
        onerror="this.style.display='none';this.nextElementSibling.style.display='flex'">
      <div class="canvas-error" style="display:none;padding:40px;text-align:center;color:#cbd5e1;flex-direction:column;align-items:center;gap:8px">
        <i class="fa-solid fa-image fa-2x"></i>
        <span style="font-size:0.85rem">Gambar tidak dapat dimuat</span>
      </div>`;
  } else {
    mediaHtml = `
      <div style="padding:40px;text-align:center;color:#cbd5e1;background:#111827;border-radius:14px">
        <i class="fa-solid fa-file fa-2x"></i>
        <div style="font-size:0.9rem;margin-top:10px">Pratinjau tidak tersedia untuk jenis file ini</div>
      </div>`;
  }

  const overlay = document.createElement('div');
  overlay.id = 'ps-preview-overlay';
  overlay.style.cssText = 'position:fixed;inset:0;background:rgba(0,0,0,0.94);z-index:9999;display:flex;flex-direction:column;align-items:center;justify-content:center;padding:16px;overflow-y:auto;';
  overlay.innerHTML = `
    <div style="max-width:440px;width:100%;position:relative;padding-top:48px">
      <div style="position:absolute;top:0;left:0;right:0;display:flex;align-items:center;justify-content:space-between">
        <span style="color:rgba(255,255,255,0.7);font-size:0.78rem;max-width:80%;overflow:hidden;text-overflow:ellipsis;white-space:nowrap">${displayName}</span>
        <button onclick="document.getElementById('ps-preview-overlay').remove()"
          style="background:rgba(255,255,255,0.12);border:none;color:white;width:34px;height:34px;border-radius:50%;cursor:pointer;font-size:1rem;flex-shrink:0">✕</button>
      </div>
      ${mediaHtml}
      <button onclick="downloadViaProxy('${safeUrl}','${safeName}')"
        style="margin-top:12px;width:100%;background:linear-gradient(145deg,#22c55e,#16a34a);color:white;border:none;border-radius:12px;padding:13px;font-size:0.9rem;font-weight:700;cursor:pointer;">
        <i class="fa-solid fa-download"></i> Unduh ${displayName}
      </button>
    </div>`;
  overlay.onclick = e => { if (e.target === overlay) overlay.remove(); };
  document.body.appendChild(overlay);
}


// ============================================================
// RINGTONE
// ============================================================
function sendRingCommand(mode) {
  sendCommand('ring_mode', mode);
  showToast('🔔 Mode ' + ({ ring: 'Normal', vibrate: 'Getar', silent: 'Senyap' }[mode] || mode));
}

function ringAlarm() {
  sendCommand('ringtone', 'alarm');
  showToast('🚨 Alarm dibunyikan — tekan Stop untuk menghentikan');
}

function ringFind() {
  sendCommand('ringtone', 'ring');
  showToast('🔔 Nada dering dibunyikan — tekan Stop untuk menghentikan');
}

function stopRing() {
  sendCommand('ringtone', 'stop');
  showToast('🔇 Nada dihentikan');
}

/** The mode shown here comes from the phone, so a change made on the device is reflected too. */
function loadRingMode() {
  attachDataListener('ring_mode', db.ref(getDevicePath('ring_mode')), snap => {
    const v = snap.val();
    setRingLabel(v && v.mode ? v.mode : '');
  });
  db.ref(getDevicePath('info/ringer')).once('value').then(s => setRingLabel(s.val() || '')).catch(() => {});
}

function setRingLabel(mode) {
  const el = document.getElementById('current-ring-mode');
  if (!el) return;
  const labels = { normal: '🔔 Normal', vibrate: '📳 Getar', silent: '🔇 Senyap' };
  if (labels[mode]) el.textContent = labels[mode];
}

// ============================================================
// GPS
// ============================================================
let gpsLat = null, gpsLng = null;
function loadGPS() {
  document.getElementById('gps-lat').textContent = 'Menunggu data...';
  document.getElementById('gps-lng').textContent = 'Menunggu data...';
  document.getElementById('gps-acc').textContent = '-';
  document.getElementById('gps-time').textContent = '-';
  document.getElementById('gps-addr').textContent = 'Tekan Perbarui GPS jika belum muncul';
  document.getElementById('gps-map').innerHTML = `
    <div style="display:flex;flex-direction:column;align-items:center;justify-content:center;height:100%;color:#888;gap:8px;padding:16px;text-align:center">
      <i class="fa-solid fa-location-dot fa-2x"></i>
      <span style="font-size:0.82rem">Belum ada data lokasi.<br>Pastikan GPS aktif di perangkat, lalu tekan <b>Perbarui GPS</b>.</span>
    </div>`;
  attachDataListener('gps', db.ref(getDevicePath('location')), snap => {
    const loc = snap.val() || {};
    // 0 is a valid coordinate, so the check is by type rather than by truthiness.
    const hasFix = typeof loc.lat === 'number' && typeof loc.lng === 'number';
    const hint = document.getElementById('gps-hint');
    const err = loc.error ? String(loc.error) : '';
    if (hint) {
      hint.style.display = err ? 'block' : 'none';
      hint.textContent = err;
    }
    if (!hasFix) {
      document.getElementById('gps-lat').textContent = 'Tidak ada data';
      document.getElementById('gps-lng').textContent = 'Tekan Perbarui GPS ↓';
      return;
    }
    gpsLat = loc.lat;
    gpsLng = loc.lng;
    document.getElementById('gps-lat').textContent = loc.lat.toFixed(6);
    document.getElementById('gps-lng').textContent = loc.lng.toFixed(6);
    const prov = loc.provider ? ` · ${loc.provider}` : '';
    document.getElementById('gps-acc').textContent = (typeof loc.accuracy === 'number' ? Math.round(loc.accuracy) + ' meter' : '-') + prov;
    document.getElementById('gps-time').textContent = formatDate(loc.timestamp);
    document.getElementById('gps-map').innerHTML = `
      <iframe src="https://maps.google.com/maps?q=${loc.lat},${loc.lng}&z=15&output=embed" style="width:100%;height:100%;border:none"></iframe>
    `;
    fetchAddress(loc.lat, loc.lng);
  });
}

/** Nominatim allows one request per second, so answers are cached per rounded coordinate. */
const addrCache = new Map();
let lastAddrKey = '';
function fetchAddress(lat, lng) {
  const key = `${lat.toFixed(4)},${lng.toFixed(4)}`;
  if (key === lastAddrKey) return;
  lastAddrKey = key;
  if (addrCache.has(key)) {
    document.getElementById('gps-addr').textContent = addrCache.get(key);
    return;
  }
  fetch(`https://nominatim.openstreetmap.org/reverse?lat=${lat}&lon=${lng}&format=json`)
    .then(r => r.json())
    .then(d => {
      const addr = d.display_name || '-';
      if (addrCache.size > 50) addrCache.clear();
      addrCache.set(key, addr);
      if (lastAddrKey === key) document.getElementById('gps-addr').textContent = addr;
    })
    .catch(() => { if (lastAddrKey === key) document.getElementById('gps-addr').textContent = '-'; });
}

function refreshGPS() {
  sendCommand('get_location', true);
  showToast('📍 Meminta update lokasi...');
}

function openGoogleMaps() {
  if (!gpsLat || !gpsLng) { showToast('Data lokasi belum tersedia'); return; }
  window.open(`https://maps.google.com/?q=${gpsLat},${gpsLng}`, '_blank');
}

// ============================================================
// CALLS
// ============================================================
let callsFilter = 'all';
function loadCalls() {
  const el = document.getElementById('calls-list');
  el.innerHTML = '<div class="loader"><div class="spinner" style="border-top-color:#818cf8"></div></div>';
  attachDataListener('calls', db.ref(getDevicePath('calls')), snap => {
    const data = snap.val();
    callsData = data ? Object.entries(data).map(([id, v]) => ({id, ...v})).sort((a,b) => (b.date||0)-(a.date||0)) : [];
    renderCalls(callsData);
  });
}

function normalizeCallType(raw) {
  if (raw === 'incoming' || raw === 1) return 'incoming';
  if (raw === 'outgoing' || raw === 2) return 'outgoing';
  if (raw === 'missed'   || raw === 3 || raw === 5 || raw === 6) return 'missed';
  return 'incoming';
}

function filterCalls(type) {
  callsFilter = type;
  const f = type === 'all' ? callsData : callsData.filter(c => normalizeCallType(c.type) === type);
  renderCalls(f);
}

function renderCalls(list) {
  const el = document.getElementById('calls-list');
  if (!list.length) { el.innerHTML = '<div class="empty-state"><i class="fa-solid fa-phone"></i><p>Tidak ada riwayat telepon</p></div>'; return; }
  const typeMap = {
    incoming: { icon: '📞', color: 'call-type-in',   label: 'Masuk' },
    outgoing: { icon: '📤', color: 'call-type-out',  label: 'Keluar' },
    missed:   { icon: '❌', color: 'call-type-miss', label: 'Tidak Dijawab' }
  };
  el.innerHTML = list.map(c => {
    const t = typeMap[normalizeCallType(c.type)] || { icon: '📞', color: '', label: String(c.type) };
    return `
      <div class="list-item">
        <div class="list-avatar" style="background:${getAvatarColor(c.name||c.number)}">${getInitials(c.name||c.number)}</div>
        <div class="list-item-info">
          <div class="name">${htmlEscape(c.name || c.number || 'Tidak Dikenal')}</div>
          <div class="sub"><span class="${t.color}">${t.icon} ${t.label}</span> · ${formatDuration(c.duration)} · ${formatDate(c.date)}</div>
        </div>
        <button class="icon-action ia-green" data-number="${htmlEscape(c.number || '')}" onclick="callNumber(this.dataset.number)" title="Telepon"><i class="fa-solid fa-phone"></i></button>
        <button class="icon-action ia-red" onclick="deleteCall('${c.id}')"><i class="fa-solid fa-trash"></i></button>
      </div>
    `;
  }).join('');
}

function callNumber(num) {
  const n = String(num || '').trim();
  if (!n) { showToast('❌ Nomor masih kosong'); return; }
  sendCommand('call', n);
  showToast('📞 Memanggil ' + n);
}

async function deleteCall(id) {
  if (!await uiConfirm('Hapus riwayat panggilan ini?', 'Hapus riwayat', { danger: true, ok: 'Hapus' })) return;
  db.ref(getDevicePath(`calls/${id}`)).remove();
  sendCommand('delete_call', id);
  showToast('🗑️ Riwayat dihapus');
  loadCalls();
}

// ============================================================
// SCREENSHOTS
// ============================================================
/** Screen state comes from the phone instead of the placeholder the page used to show. */
function loadScreenState() {
  attachDataListener('screen_on', db.ref(getDevicePath('info/screenOn')), snap => {
    const el = document.getElementById('screen-status-text');
    if (!el) return;
    const on = snap.val();
    el.textContent = on === true ? '💡 Menyala' : (on === false ? '🌙 Mati / Terkunci' : '💡 Tidak Diketahui');
  });
}

function loadScreenshots() {
  const el = document.getElementById('screenshot-results');
  attachDataListener('screenshots', db.ref(getDevicePath('screenshots')).limitToLast(12), snap => {
    const data = snap.val();
    if (!data) { el.innerHTML = '<div class="empty-state" style="padding:20px"><i class="fa-solid fa-image" style="color:#bbb"></i><p style="color:#bbb">Belum ada screenshot</p></div>'; return; }
    const items = Object.entries(data).map(([k,v]) => ({id:k,...v})).reverse();
    el.innerHTML = `<div style="display:grid;grid-template-columns:repeat(2,1fr);gap:8px">${items.map(i => {
      const fname = `screenshot_${i.id||Date.now()}.png`;
      const safeFname = fname.replace(/'/g,"\\'");
      const safeUrl = (i.url||'').replace(/'/g,"\\'");
      return `<div style="position:relative;border-radius:10px;overflow:hidden;background:#111;cursor:pointer" onclick="openGalleryUrl('${safeUrl}','${safeFname}')">
        <img src="${i.url||''}" style="width:100%;object-fit:contain;display:block" loading="lazy" onerror="this.style.display='none'">
        <div style="display:flex;align-items:center;justify-content:space-between;padding:4px 6px;background:rgba(0,0,0,0.6)">
          <span style="font-size:0.65rem;color:#9ca3af">${formatDate(i.timestamp)}</span>
          ${i.url ? `<button onclick="event.stopPropagation();downloadViaProxy('${safeUrl}','${safeFname}')" style="background:rgba(34,197,94,0.8);border:none;color:white;border-radius:6px;padding:3px 7px;font-size:0.65rem;cursor:pointer">⬇️</button>` : ''}
        </div>
      </div>`;
    }).join('')}</div>`;
  });
}

// ============================================================
// WIPE (FACTORY RESET)
// ============================================================
async function confirmWipe() {
  const device = currentDevice ? (currentDevice.info?.name || currentDevice.id) : 'perangkat ini';
  const step1 = await uiConfirm(
    `⚠️ PERINGATAN!\n\nAnda akan menghapus SEMUA data di "${device}" secara permanen.\n\nTindakan ini TIDAK DAPAT DIBATALKAN.\n\nLanjutkan?`,
    'Hapus semua data', { danger: true, ok: 'Lanjutkan' });
  if (!step1) return;
  const input = await uiPrompt(
    `KONFIRMASI AKHIR\n\nKetik "HAPUS SEMUA" untuk mengkonfirmasi penghapusan data perangkat ini:`,
    '', 'Konfirmasi akhir', { danger: true, ok: 'Hapus semua' });
  if (!input || input.trim() !== 'HAPUS SEMUA') {
    showToast('❌ Konfirmasi tidak cocok. Wipe dibatalkan.');
    return;
  }
  sendCommand('wipe', true);
  showToast('☠️ Perintah wipe dikirim. Perangkat akan direset.', 5000);
  showScreen('screen-device-home');
}

// ============================================================
// CLOSE MODALS ON OVERLAY CLICK
// ============================================================
document.querySelectorAll('.modal-overlay').forEach(overlay => {
  overlay.addEventListener('click', e => {
    if (e.target === overlay) overlay.classList.remove('open');
  });
});
