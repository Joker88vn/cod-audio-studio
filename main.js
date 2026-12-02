const { app, BrowserWindow, ipcMain, dialog, shell, clipboard, session } = require('electron');
const path = require('path');
const fs = require('fs');
const { spawn } = require('child_process');
const { SunoAuto, CREATE_URL } = require('./suno-auto');
const { loginWithChrome } = require('./chrome-login');

let win, suno, busy = false, uploading = false;
const out = () => path.join(app.getPath('music'), 'COD Audio Studio', 'Output');
const logDir = () => path.join(out(), '_suno_logs');
const CHROME_UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/142.0.0.0 Safari/537.36';
const SUNO_PREFS = { partition: 'persist:cod-suno', contextIsolation: true, nodeIntegration: false, sandbox: true };

function create() {
  win = new BrowserWindow({ width: 1100, height: 800, webPreferences: { preload: path.join(__dirname, 'preload.js'), contextIsolation: true, nodeIntegration: false, sandbox: true } });
  win.loadFile('index.html');
}
app.whenReady().then(() => {
  // UA giống Chrome thường để Suno / Google cho đăng nhập trong cửa sổ của app
  session.fromPartition('persist:cod-suno').setUserAgent(CHROME_UA);
  create();
});
app.on('window-all-closed', () => app.quit());

const send = (ch, v) => { if (win && !win.isDestroyed()) win.webContents.send(ch, v); };

async function getSunoWindow() {
  if (suno && !suno.isDestroyed()) return suno;
  suno = new BrowserWindow({ width: 1200, height: 900, title: 'Suno', webPreferences: SUNO_PREFS });
  suno.webContents.setWindowOpenHandler(({ url }) => url.startsWith('https://')
    ? { action: 'allow', overrideBrowserWindowOptions: { webPreferences: SUNO_PREFS } }
    : { action: 'deny' });
  await suno.loadURL(CREATE_URL).catch(() => {});
  return suno;
}

const auto = new SunoAuto({
  getSunoWindow,
  logDir,
  onStatus: (src, patch) => send('status', { src, ...patch }),
  onPause: info => send('pause', info)
});

ipcMain.handle('pick', async () => {
  const r = await dialog.showOpenDialog(win, { properties: ['openFile', 'multiSelections'], filters: [{ name: 'Audio', extensions: ['mp3', 'wav', 'flac', 'm4a', 'aac', 'ogg', 'opus', 'wma', 'aiff'] }] });
  return r.canceled ? [] : r.filePaths;
});
ipcMain.handle('folder', async () => { fs.mkdirSync(out(), { recursive: true }); return shell.openPath(out()); });
ipcMain.handle('suno', async () => { const w = await getSunoWindow(); w.show(); w.focus(); });
ipcMain.handle('external', () => shell.openExternal(CREATE_URL));
ipcMain.handle('copy', (_e, p) => { if (typeof p === 'string' && path.dirname(p) === out()) clipboard.writeText(p); });

// Bộ lọc FFmpeg: đổi cao độ bằng resample (asetrate), rồi bù tốc độ bằng atempo.
// 2× / +12 = resample thuần (giống v1.0, không qua atempo).
function buildFilter(speed, pitch) {
  const r = Math.pow(2, pitch / 12);
  const parts = ['aresample=44100'];
  if (pitch !== 0) parts.push(`asetrate=${Math.round(44100 * r)}`, 'aresample=44100');
  let t = speed / r;
  if (Math.abs(t - 1) > 1e-6) {
    while (t > 2) { parts.push('atempo=2'); t /= 2; }
    while (t < 0.5) { parts.push('atempo=0.5'); t /= 0.5; }
    parts.push(`atempo=${t.toFixed(6)}`);
  }
  return parts.join(',');
}

ipcMain.handle('run', async (e, files, fx) => {
  const speed = fx && [1, 2, 4].includes(fx.speed) ? fx.speed : 2;
  const pitch = fx && Number.isInteger(fx.pitch) && Math.abs(fx.pitch) <= 12 ? fx.pitch : 12;
  const filter = buildFilter(speed, pitch);
  const tag = `_x${speed}_${pitch > 0 ? '+' : ''}${pitch}st`;
  if (busy) throw Error('Đang xử lý');
  if (!Array.isArray(files) || files.length > 10) throw Error('Tối đa 10 bài');
  busy = true;
  try {
    fs.mkdirSync(out(), { recursive: true });
    const ff = require('ffmpeg-static').replace('app.asar' + path.sep, 'app.asar.unpacked' + path.sep);
    for (const src of files) {
      let dst;
      try {
        if (typeof src !== 'string' || !fs.statSync(src).isFile()) throw Error('File không hợp lệ');
        const base = path.parse(src).name + tag;
        dst = path.join(out(), base + '.wav');
        let n = 1;
        while (fs.existsSync(dst)) dst = path.join(out(), base + '_' + n++ + '.wav');
        e.sender.send('status', { src, state: 'Đang xử lý' });
        await new Promise((resolve, reject) => {
          let err = '';
          const p = spawn(ff, ['-nostdin', '-n', '-i', src, '-vn', '-af', filter, '-ac', '2', '-c:a', 'pcm_s16le', dst], { windowsHide: true });
          p.stderr.on('data', d => { err = (err + d).slice(-2000); });
          p.on('error', reject);
          p.on('close', c => c === 0 ? resolve() : reject(Error(err)));
        });
        e.sender.send('status', { src, state: 'Đã lưu WAV', dst });
      } catch (err) {
        if (dst && fs.existsSync(dst)) fs.unlinkSync(dst);
        e.sender.send('status', { src, state: 'Lỗi: ' + err.message, dst: null });
      }
    }
    return out();
  } finally { busy = false; }
});

// Upload tự động lên Suno
ipcMain.handle('upload', async (_e, items, opts) => {
  if (uploading) throw Error('Đang upload');
  if (!Array.isArray(items) || items.length > 10) throw Error('Tối đa 10 bài');
  const list = items.filter(i => i && typeof i.dst === 'string' && path.dirname(i.dst) === out() && fs.existsSync(i.dst));
  if (!list.length) throw Error('Không có file WAV nào để upload');
  uploading = true;
  try { await auto.run(list, { confirmFirst: !!(opts && opts.confirmFirst) }); }
  finally { uploading = false; }
});
ipcMain.handle('resume', (_e, action) => auto.resume(['continue', 'skip', 'stop'].includes(action) ? action : 'continue'));
ipcMain.handle('stop', () => auto.stop());
ipcMain.handle('logs', async () => { fs.mkdirSync(logDir(), { recursive: true }); return shell.openPath(logDir()); });

// Đăng nhập bằng Chrome thật rồi chép phiên đăng nhập vào app (Google chặn đăng nhập trong cửa sổ app)
ipcMain.handle('chrome-login', async () => {
  const n = await loginWithChrome({
    profileDir: path.join(app.getPath('userData'), 'chrome-login-profile'),
    targetSession: session.fromPartition('persist:cod-suno'),
    onMsg: m => send('loginmsg', m)
  });
  if (suno && !suno.isDestroyed()) await suno.loadURL(CREATE_URL).catch(() => {});
  else { const w = await getSunoWindow(); w.show(); }
  auto.resume('continue');
  return n;
});

module.exports = { buildFilter };
