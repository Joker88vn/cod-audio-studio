// Đăng nhập Suno bằng Chrome/Edge thật (Google chặn đăng nhập trong cửa sổ Electron),
// sau đó chép cookie đăng nhập suno.com sang phiên "persist:cod-suno" của app.
const fs = require('fs');
const path = require('path');
const { spawn } = require('child_process');
const http = require('http');

const getJson = url => new Promise((res, rej) => {
  const req = http.get(url, r => { let d = ''; r.on('data', c => d += c); r.on('end', () => { try { res(JSON.parse(d)); } catch (e) { rej(e); } }); });
  req.on('error', rej);
  req.setTimeout(5000, () => req.destroy(Error('timeout')));
});

const sleep = ms => new Promise(r => setTimeout(r, ms));

function findBrowser() {
  const env = process.env;
  if (env.COD_BROWSER && fs.existsSync(env.COD_BROWSER)) return env.COD_BROWSER;
  const c = [
    [env.PROGRAMFILES, 'Google\\Chrome\\Application\\chrome.exe'],
    [env['PROGRAMFILES(X86)'], 'Google\\Chrome\\Application\\chrome.exe'],
    [env.LOCALAPPDATA, 'Google\\Chrome\\Application\\chrome.exe'],
    [env['PROGRAMFILES(X86)'], 'Microsoft\\Edge\\Application\\msedge.exe'],
    [env.PROGRAMFILES, 'Microsoft\\Edge\\Application\\msedge.exe']
  ];
  for (const [base, rel] of c) {
    if (!base) continue;
    const p = path.join(base, rel);
    if (fs.existsSync(p)) return p;
  }
  return null;
}

// Gọi 1 lệnh DevTools ở cấp trình duyệt qua WebSocket
async function cdpBrowser(port, method, params = {}) {
  const ver = await getJson(`http://127.0.0.1:${port}/json/version`);
  return new Promise((resolve, reject) => {
    const ws = new WebSocket(ver.webSocketDebuggerUrl);
    const t = setTimeout(() => { try { ws.close(); } catch {} reject(Error('CDP timeout')); }, 10000);
    ws.onopen = () => ws.send(JSON.stringify({ id: 1, method, params }));
    ws.onmessage = ev => {
      const m = JSON.parse(ev.data);
      if (m.id !== 1) return;
      clearTimeout(t); ws.close();
      m.error ? reject(Error(m.error.message)) : resolve(m.result);
    };
    ws.onerror = () => { clearTimeout(t); reject(Error('Không kết nối được trình duyệt')); };
  });
}

const sunoCookies = all => all.filter(c => /(^|\.)suno\.com$/i.test(c.domain.replace(/^\./, '')));
const isLoggedIn = cookies => cookies.some(c => c.name.startsWith('__client_uat') && c.value && c.value !== '0')
  || cookies.some(c => c.name.startsWith('__session') && c.value.length > 20);

async function importCookies(targetSession, cookies) {
  const map = { Strict: 'strict', Lax: 'lax', None: 'no_restriction' };
  let n = 0;
  for (const c of cookies) {
    const host = c.domain.replace(/^\./, '');
    const d = {
      url: `https://${host}${c.path || '/'}`,
      name: c.name, value: c.value, path: c.path || '/',
      secure: !!c.secure, httpOnly: !!c.httpOnly
    };
    if (c.domain.startsWith('.')) d.domain = c.domain;
    if (c.expires && c.expires > 0) d.expirationDate = c.expires;
    if (c.sameSite && map[c.sameSite]) d.sameSite = map[c.sameSite];
    try { await targetSession.cookies.set(d); n++; } catch {}
  }
  await targetSession.cookies.flushStore();
  return n;
}

let running = null;

// Mở Chrome riêng, chờ anh đăng nhập Suno, chép cookie vào app.
// onMsg(text) để báo lên giao diện. Trả về số cookie đã chép.
async function loginWithChrome({ profileDir, targetSession, onMsg }) {
  if (running) { running.force = true; return running.promise; }
  const exe = findBrowser();
  if (!exe) throw Error('Không tìm thấy Google Chrome hoặc Microsoft Edge trên máy.');
  const port = 9300 + Math.floor(Math.random() * 500);
  fs.mkdirSync(profileDir, { recursive: true });
  const proc = spawn(exe, [
    `--remote-debugging-port=${port}`, `--user-data-dir=${profileDir}`,
    '--no-first-run', '--no-default-browser-check', '--new-window', 'https://suno.com/create'
  ], { detached: false, stdio: 'ignore' });
  let exited = false;
  proc.on('exit', () => { exited = true; });
  const state = { force: false };
  running = state;
  state.promise = (async () => {
    try {
      onMsg('Đã mở Chrome. Anh đăng nhập Suno (bằng Google như bình thường) trong cửa sổ Chrome đó. Đăng nhập xong app sẽ tự chép, hoặc bấm lại "Đăng nhập bằng Chrome".');
      const deadline = Date.now() + 15 * 60 * 1000;
      let lastCookies = [];
      while (Date.now() < deadline) {
        await sleep(2000);
        try {
          const r = await cdpBrowser(port, 'Storage.getCookies');
          lastCookies = sunoCookies(r.cookies || []);
          if (isLoggedIn(lastCookies) || (state.force && lastCookies.length)) {
            await sleep(3000); // chờ Suno ghi đủ cookie
            const r2 = await cdpBrowser(port, 'Storage.getCookies').catch(() => r);
            const n = await importCookies(targetSession, sunoCookies(r2.cookies || []));
            await cdpBrowser(port, 'Browser.close').catch(() => {});
            return n;
          }
        } catch (e) {
          if (exited) {
            if (lastCookies.length) return importCookies(targetSession, lastCookies);
            throw Error('Cửa sổ Chrome đã đóng trước khi đăng nhập xong.');
          }
        }
      }
      throw Error('Hết thời gian chờ đăng nhập (15 phút).');
    } finally {
      running = null;
      if (!exited) { try { proc.kill(); } catch {} }
    }
  })();
  return state.promise;
}

module.exports = { loginWithChrome, findBrowser };
