// COD Audio Studio — tự động upload file audio lên Suno trong cửa sổ Suno đã đăng nhập.
// Không dùng API: điều khiển trang suno.com/create bằng Chrome DevTools Protocol (webContents.debugger).
const fs = require('fs');
const path = require('path');

const CREATE_URL = process.env.COD_SUNO_URL || 'https://suno.com/create';
const sleep = ms => new Promise(r => setTimeout(r, ms));

// Mã chạy trong trang Suno: tìm nút, hộp thoại, captcha, thông báo lỗi.
const PAGE_HELPERS = String.raw`
(() => {
  if (window.__cod) return true;
  const vis = el => {
    if (!el || !el.getBoundingClientRect) return false;
    const r = el.getBoundingClientRect();
    if (r.width < 2 || r.height < 2) return false;
    const s = getComputedStyle(el);
    return s.visibility !== 'hidden' && s.display !== 'none' && Number(s.opacity) > 0.05;
  };
  const txt = el => ((el.innerText || '').trim() || el.getAttribute('aria-label') || el.title || '').replace(/\s+/g, ' ').trim();
  const disabled = el => el.disabled || el.getAttribute('aria-disabled') === 'true';
  const CLICKABLE = 'button,[role=button],[role=menuitem],[role=option],[role=tab],a,label';
  const dialogs = () => [...document.querySelectorAll('[role=dialog],[role=alertdialog],[aria-modal=true]')].filter(vis);
  const center = el => { el.scrollIntoView({block: 'center', inline: 'center'}); const r = el.getBoundingClientRect(); return {x: r.left + r.width / 2, y: r.top + r.height / 2, text: txt(el).slice(0, 60)}; };
  window.__cod = {
    find(patternSrc, denySrc, inDialog) {
      const re = new RegExp(patternSrc, 'i'), deny = denySrc ? new RegExp(denySrc, 'i') : null;
      const scopes = inDialog ? dialogs() : [document];
      const found = [];
      for (const sc of scopes) for (const el of sc.querySelectorAll(CLICKABLE)) {
        if (!vis(el) || disabled(el)) continue;
        const t = txt(el);
        if (!t || t.length > 40 || !re.test(t) || (deny && deny.test(t))) continue;
        found.push(el);
      }
      found.sort((a, b) => txt(a).length - txt(b).length);
      return found.length ? center(found[0]) : null;
    },
    fileInputIndex() {
      const all = [...document.querySelectorAll('input[type=file]')];
      let best = -1;
      all.forEach((el, i) => { const acc = (el.accept || '').toLowerCase(); if (best < 0 && (!acc || /audio|wav|mp3|\*/.test(acc))) best = i; });
      return best;
    },
    dialogCount() { return dialogs().length; },
    uncheckedBox() {
      for (const d of dialogs()) for (const el of d.querySelectorAll('input[type=checkbox],[role=checkbox],[role=switch]')) {
        const on = el.type === 'checkbox' ? el.checked : el.getAttribute('aria-checked') === 'true';
        if (on || disabled(el)) continue;
        const target = vis(el) ? el : (el.closest('label') || el.parentElement);
        if (target && vis(target)) return center(target);
      }
      return null;
    },
    captcha() {
      return [...document.querySelectorAll('iframe')].some(f => /hcaptcha|turnstile|recaptcha|challenge/i.test(f.src || '') && vis(f) && f.getBoundingClientRect().width > 80);
    },
    loggedOut() {
      if (/sign-?in|login/i.test(location.pathname)) return true;
      const btn = [...document.querySelectorAll('button,a')].find(el => vis(el) && /^(sign in|log in|đăng nhập)$/i.test(txt(el)));
      return !!btn;
    },
    notices() {
      const els = [...document.querySelectorAll('[role=alert],[role=status],[data-sonner-toast],.Toastify__toast,[class*=toast]'), ...dialogs()];
      return els.filter(vis).map(el => txt(el).slice(0, 300)).join(' | ');
    },
    snapshot() {
      return {
        url: location.href,
        dialogs: dialogs().map(d => txt(d).slice(0, 400)),
        buttons: [...document.querySelectorAll(CLICKABLE)].filter(vis).map(el => txt(el).slice(0, 50)).filter(Boolean).slice(0, 150),
        fileInputs: [...document.querySelectorAll('input[type=file]')].map(el => el.accept || '(any)'),
        notices: this.notices()
      };
    }
  };
  return true;
})()`;

// Mẫu nhận diện (chữ trên nút của Suno, có cả tiếng Việt phòng khi Suno dịch giao diện)
const OPEN_UPLOAD = '^(\\+\\s*)?(upload( audio| file)?|tải lên( âm thanh)?)$';
const OPEN_AUDIO_MENU = '^(\\+\\s*)?(audio|âm thanh|add audio)$';
const CONFIRM = '^(upload|continue|save|confirm|done|agree|accept|i agree|next|submit|ok|tiếp tục|lưu|xác nhận|đồng ý|tải lên|xong)\\b';
const DENY = 'cancel|close|discard|remove|delete|record|back|create|generate|extend|cover|remix|hủy|xóa|đóng|tạo|ghi âm|trở lại';
const ERROR_RE = /copyright|bản quyền|not allowed|isn.t allowed|failed|unable|too large|too long|limit reached|try again|lỗi|không thể/i;
const BUSY_RE = /uploading|processing|loading|\d{1,3}\s?%|đang tải|đang xử lý/i;

class SunoAuto {
  constructor({ getSunoWindow, logDir, onStatus, onPause }) {
    this.getSunoWindow = getSunoWindow; // () => Promise<BrowserWindow>
    this.logDir = logDir; // () => thư mục log
    this.onStatus = onStatus;           // (src, patch) => void
    this.onPause = onPause;             // (info|null) => void
    this.stopRequested = false;
    this.resumeFn = null;
    this.chooserFile = null;
    this.chooserUsed = false;
  }

  // ---------- điều khiển tạm dừng / tiếp tục từ giao diện ----------
  waitUser(info) {
    this.onPause(info);
    return new Promise(res => { this.resumeFn = action => { this.resumeFn = null; this.onPause(null); res(action); }; });
  }
  resume(action) { if (this.resumeFn) this.resumeFn(action || 'continue'); }
  stop() { this.stopRequested = true; this.resume('stop'); }

  // ---------- CDP ----------
  async attach(wc) {
    if (this.wc === wc && wc.debugger.isAttached()) return;
    this.wc = wc;
    if (!wc.debugger.isAttached()) wc.debugger.attach('1.3');
    wc.debugger.removeAllListeners('message');
    wc.debugger.on('message', (_e, method, params) => {
      if (method === 'Page.fileChooserOpened' && this.chooserFile) {
        const file = this.chooserFile;
        this.chooserFile = null;
        this.cmd('DOM.setFileInputFiles', { files: [file], backendNodeId: params.backendNodeId })
          .then(() => { this.chooserUsed = true; })
          .catch(() => {});
      }
    });
    await this.cmd('Page.enable');
    await this.cmd('DOM.enable');
    await this.cmd('Runtime.enable');
  }
  cmd(method, params = {}) { return this.wc.debugger.sendCommand(method, params); }
  async js(expr) {
    await this.wc.executeJavaScript(PAGE_HELPERS, true);
    return this.wc.executeJavaScript(expr, true);
  }
  async click(pt) {
    if (!pt) return false;
    const base = { x: pt.x, y: pt.y, button: 'left', clickCount: 1 };
    await this.cmd('Input.dispatchMouseEvent', { ...base, type: 'mouseMoved', button: 'none' });
    await this.cmd('Input.dispatchMouseEvent', { ...base, type: 'mousePressed' });
    await this.cmd('Input.dispatchMouseEvent', { ...base, type: 'mouseReleased' });
    return true;
  }
  async setInputFile(file) {
    const idx = await this.js('window.__cod.fileInputIndex()');
    if (idx < 0) return false;
    const r = await this.cmd('Runtime.evaluate', { expression: `document.querySelectorAll('input[type=file]')[${idx}]` });
    if (!r.result || !r.result.objectId) return false;
    await this.cmd('DOM.setFileInputFiles', { files: [file], objectId: r.result.objectId });
    return true;
  }

  // ---------- ghi log khi kẹt ----------
  async saveDebug(tag) {
    try {
      fs.mkdirSync(this.logDir(), { recursive: true });
      const stamp = new Date().toISOString().replace(/[:.]/g, '-');
      const base = path.join(this.logDir(), `${stamp}_${tag}`);
      const img = await this.wc.capturePage();
      fs.writeFileSync(base + '.png', img.toPNG());
      const snap = await this.js('window.__cod.snapshot()').catch(e => ({ error: String(e) }));
      fs.writeFileSync(base + '.json', JSON.stringify(snap, null, 2));
      return base;
    } catch { return null; }
  }

  // ---------- các bước ----------
  async openCreatePage(win) {
    const wc = win.webContents;
    if (wc.getURL() !== CREATE_URL && !/suno\.com\/create/.test(wc.getURL())) {
      await wc.loadURL(CREATE_URL).catch(() => {});
    } else {
      await wc.reload();
    }
    for (let i = 0; i < 40 && wc.isLoading(); i++) await sleep(500);
    await sleep(3500);
  }

  async ensureLoggedIn(win) {
    for (;;) {
      if (this.stopRequested) return false;
      const out = await this.js('window.__cod.loggedOut()').catch(() => false);
      if (!out) return true;
      win.show(); win.focus();
      const a = await this.waitUser({ kind: 'login', message: 'Chưa đăng nhập Suno. Anh bấm "Đăng nhập bằng Chrome", đăng nhập xong app sẽ tự chạy tiếp.' });
      if (a === 'stop') return false;
      await this.openCreatePage(win);
    }
  }

  async waitCaptcha(win) {
    if (!(await this.js('window.__cod.captcha()').catch(() => false))) return;
    win.show(); win.focus();
    this.onPause({ kind: 'captcha', message: 'Suno đang hỏi captcha — anh giải trong cửa sổ Suno, app sẽ tự chạy tiếp.' });
    for (let i = 0; i < 600 && !this.stopRequested; i++) {
      await sleep(1000);
      if (this.resumeFn === null && !(await this.js('window.__cod.captcha()').catch(() => false))) break;
    }
    this.onPause(null);
  }

  async uploadOne(file) {
    const win = await this.getSunoWindow();
    await this.attach(win.webContents);
    await this.openCreatePage(win);
    if (!(await this.ensureLoggedIn(win))) return { ok: false, stopped: true };

    // Bước 1: mở hộp chọn file và nạp file
    this.chooserUsed = false;
    this.chooserFile = file;
    await this.cmd('Page.setInterceptFileChooserDialog', { enabled: true });
    let fileSet = false;
    try {
      for (let step = 0; step < 6 && !fileSet && !this.stopRequested; step++) {
        await this.waitCaptcha(win);
        if (this.chooserUsed) { fileSet = true; break; }
        // Hộp thoại upload có sẵn ô chọn file → nạp thẳng
        if ((await this.js('window.__cod.dialogCount()')) > 0 && await this.setInputFile(file)) { fileSet = true; break; }
        const btn = await this.js(`window.__cod.find(${JSON.stringify(OPEN_UPLOAD)}, ${JSON.stringify(DENY.replace('|cover', ''))}, false)`)
          || await this.js(`window.__cod.find(${JSON.stringify(OPEN_AUDIO_MENU)}, null, false)`);
        if (btn) await this.click(btn);
        await sleep(1800);
        if (this.chooserUsed) { fileSet = true; break; }
        if (step >= 2 && await this.setInputFile(file)) { fileSet = true; break; }
      }
    } finally {
      this.chooserFile = null;
      await this.cmd('Page.setInterceptFileChooserDialog', { enabled: false }).catch(() => {});
    }
    if (this.stopRequested) return { ok: false, stopped: true };
    if (!fileSet) return this.stuck(win, 'Không tìm thấy nút Upload Audio của Suno.', 'no-upload-button');

    // Bước 2: xác nhận các hộp thoại (tick ô đồng ý, bấm Upload/Continue/Save...)
    const start = Date.now();
    let lastActivity = Date.now(), clickedConfirm = false, lastClickAt = 0, sawDialog = false;
    while (!this.stopRequested) {
      await sleep(1500);
      await this.waitCaptcha(win);
      const notice = await this.js('window.__cod.notices()').catch(() => '');
      if (ERROR_RE.test(notice)) {
        const log = await this.saveDebug('error');
        return { ok: false, error: notice.slice(0, 200), log };
      }
      const busy = BUSY_RE.test(notice);
      if (busy) lastActivity = Date.now();
      const dlg = await this.js('window.__cod.dialogCount()').catch(() => 0);
      if (dlg > 0) {
        sawDialog = true;
        const box = await this.js('window.__cod.uncheckedBox()');
        if (box) { await this.click(box); lastActivity = Date.now(); await sleep(600); continue; }
        if (!busy && Date.now() - lastClickAt > 3500) {
          const ok = await this.js(`window.__cod.find(${JSON.stringify(CONFIRM)}, ${JSON.stringify(DENY)}, true)`);
          if (ok) { await this.click(ok); clickedConfirm = true; lastClickAt = lastActivity = Date.now(); continue; }
        }
      } else if (!busy && Date.now() - start > 5000 && (clickedConfirm || !sawDialog)) {
        // Hộp thoại đã đóng, không còn đang tải → coi như xong
        if (/upload(ed)?.*(success|complete)|uploaded|đã tải lên/i.test(notice) || clickedConfirm || !sawDialog) return { ok: true };
      }
      if (Date.now() - lastActivity > 90000) return this.stuck(win, 'Suno không phản hồi như dự kiến.', 'timeout');
    }
    return { ok: false, stopped: true };
  }

  async stuck(win, reason, tag) {
    const log = await this.saveDebug(tag);
    win.show(); win.focus();
    const a = await this.waitUser({ kind: 'stuck', message: `${reason} Anh làm tay bước còn lại trong cửa sổ Suno rồi bấm "Đã xong", hoặc "Bỏ qua bài này".`, log });
    if (a === 'continue') return { ok: true, manual: true };
    if (a === 'stop') return { ok: false, stopped: true };
    return { ok: false, error: 'Đã bỏ qua', log };
  }

  // ---------- chạy cả danh sách ----------
  async run(items, { confirmFirst }) {
    this.stopRequested = false;
    let done = 0;
    for (const it of items) {
      if (this.stopRequested) { this.onStatus(it.src, { up: 'Đã dừng' }); continue; }
      this.onStatus(it.src, { up: 'Đang upload lên Suno…' });
      let r;
      try { r = await this.uploadOne(it.dst); } catch (e) { r = { ok: false, error: e.message, log: await this.saveDebug('exception') }; }
      if (r.stopped) { this.onStatus(it.src, { up: 'Đã dừng' }); continue; }
      this.onStatus(it.src, r.ok
        ? { up: r.manual ? '✔ Đã upload (anh làm tay)' : '✔ Đã upload lên Suno', upOk: true }
        : { up: '✖ Lỗi upload: ' + (r.error || '') + (r.log ? ' — log: ' + r.log : ''), upOk: false });
      done++;
      if (r.ok && confirmFirst && done === 1 && items.length > 1) {
        const a = await this.waitUser({ kind: 'check', message: 'Bài đầu đã lên. Anh mở Library trên Suno kiểm tra, ổn thì bấm "Tiếp tục" để upload các bài còn lại.' });
        if (a === 'stop' || a === 'skip') { this.stopRequested = true; continue; }
      }
      if (it !== items[items.length - 1] && !this.stopRequested) await sleep(8000 + Math.random() * 7000);
    }
    try { if (this.wc && this.wc.debugger.isAttached()) this.wc.debugger.detach(); } catch {}
    this.wc = null;
  }
}

module.exports = { SunoAuto, CREATE_URL };
