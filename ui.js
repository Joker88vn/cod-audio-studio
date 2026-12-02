const $ = s => document.getElementById(s);
let items = [], running = false, uploading = false;
let fx = { speed: 2, pitch: 12 };
try { const v = JSON.parse(localStorage.getItem('cod-fx') || 'null'); if (v && [1, 2, 4].includes(v.speed) && Number.isInteger(v.pitch) && Math.abs(v.pitch) <= 12) fx = v; } catch {}
const sign = n => (n > 0 ? '+' : '') + n;
function renderFx() {
  for (const b of document.querySelectorAll('#speed button')) b.classList.toggle('on', Number(b.dataset.v) === fx.speed);
  $('pitch').value = fx.pitch;
  $('pitchVal').textContent = sign(fx.pitch);
  $('fxNote').textContent = fx.speed === 1 && fx.pitch === 0 ? 'Giữ nguyên tốc độ và cao độ — chỉ chuyển sang WAV.'
    : `Tốc độ ${fx.speed}× · cao độ ${sign(fx.pitch)} nửa cung (chỉnh độc lập)`;
  try { localStorage.setItem('cod-fx', JSON.stringify(fx)); } catch {}
  const lock = running || uploading;
  for (const b of document.querySelectorAll('#speed button, #reset')) b.disabled = lock;
  $('pitch').disabled = lock;
}

function render() {
  $('list').replaceChildren();
  for (const i of items) {
    const row = document.createElement('div');
    const name = document.createElement('b');
    name.textContent = i.src.split(/[\\/]/).pop();
    const st = document.createElement('p'); st.className = 'muted'; st.textContent = i.state;
    row.append(name, st);
    if (i.up) { const u = document.createElement('p'); u.className = 'muted ' + (i.upOk === true ? 'ok' : i.upOk === false ? 'bad' : ''); u.textContent = 'Suno: ' + i.up; row.append(u); }
    if (i.dst) {
      const b = document.createElement('button'); b.textContent = 'Sao chép đường dẫn';
      b.onclick = async () => { await cod.copy(i.dst); $('msg').textContent = 'Đã sao chép: ' + i.dst; };
      row.append(b);
    }
    $('list').append(row);
  }
  const ok = $('rights').checked;
  $('run').disabled = running || uploading || !items.length || !ok;
  $('retry').disabled = running || uploading || !ok || !items.some(i => i.dst && i.upOk !== true);
  $('stop').disabled = !uploading;
  $('clear').disabled = running || uploading;
  renderFx();
}

function add(files) {
  if (running || uploading) return;
  for (const src of files) if (src && !items.some(i => i.src === src) && items.length < 10) items.push({ src, state: 'Chờ xử lý' });
  render();
}

async function upload(list) {
  if (!list.length) { $('msg').textContent = 'Không có bài nào để upload.'; return; }
  uploading = true; render();
  for (const i of list) { i.up = 'Chờ upload'; i.upOk = undefined; }
  render();
  try {
    await cod.upload(list.map(i => ({ src: i.src, dst: i.dst })), { confirmFirst: $('first').checked });
    const n = list.filter(i => i.upOk === true).length;
    $('msg').textContent = `Upload xong: ${n}/${list.length} bài. Kiểm tra trong Library của Suno.`;
  } catch (e) { $('msg').textContent = e.message; }
  finally { uploading = false; showPause(null); render(); }
}

function showPause(info) {
  $('pause').style.display = info ? 'block' : 'none';
  $('pauseMsg').textContent = info ? info.message + (info.log ? '\nLog: ' + info.log : '') : '';
  $('pSkip').style.display = info && info.kind === 'stuck' ? '' : 'none';
  $('pContinue').style.display = info && info.kind === 'captcha' ? 'none' : '';
}

$('drop').onclick = async () => add(await cod.pick());
$('drop').ondragover = e => e.preventDefault();
$('drop').ondrop = e => { e.preventDefault(); add([...e.dataTransfer.files].map(f => cod.filePath(f))); };
$('clear').onclick = () => { items = []; render(); };
$('rights').onchange = render;
$('folder').onclick = () => cod.folder();
$('suno').onclick = () => cod.suno();
$('pSuno').onclick = () => cod.suno();
$('browser').onclick = () => cod.external();
$('logs').onclick = () => cod.logs();
$('stop').onclick = () => cod.stop();
$('pStop').onclick = () => cod.stop();
$('pContinue').onclick = () => cod.resume('continue');
$('pSkip').onclick = () => cod.resume('skip');
$('retry').onclick = () => upload(items.filter(i => i.dst && i.upOk !== true));
cod.pause(showPause);
for (const b of document.querySelectorAll('#speed button')) b.onclick = () => { fx.speed = Number(b.dataset.v); renderFx(); };
$('pitch').oninput = () => { fx.pitch = Number($('pitch').value); renderFx(); };
$('reset').onclick = () => { fx = { speed: 2, pitch: 12 }; renderFx(); };
async function chromeLogin() {
  $('loginMsg').textContent = 'Đang mở Chrome…';
  try { const n = await cod.chromeLogin(); $('loginMsg').textContent = `✔ Đã đăng nhập Suno vào app (${n} cookie). Bấm "Mở Suno trong ứng dụng" để kiểm tra.`; }
  catch (e) { $('loginMsg').textContent = '✖ ' + e.message.replace(/^Error invoking remote method '[^']+': (Error: )?/, ''); }
}
$('clogin').onclick = chromeLogin;
$('pLogin').onclick = chromeLogin;
cod.loginMsg(m => { $('loginMsg').textContent = m; });
cod.status(v => { const i = items.find(x => x.src === v.src); if (i) Object.assign(i, v); render(); });

$('run').onclick = async () => {
  running = true;
  for (const i of items) { delete i.dst; i.up = ''; i.upOk = undefined; i.state = 'Chờ xử lý'; }
  render();
  try {
    const folder = await cod.run(items.map(i => i.src), fx);
    $('msg').textContent = 'Đã xử lý xong, WAV lưu ở: ' + folder;
  } catch (e) { $('msg').textContent = e.message; running = false; render(); return; }
  running = false; render();
  if ($('auto').checked) await upload(items.filter(i => i.dst));
  else await cod.suno();
};
render();
