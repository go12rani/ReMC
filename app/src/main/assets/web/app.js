'use strict';
// ReMC LAN web panel. Talks to WebPanel.kt; every POST carries X-ReMC: 1 (CSRF guard on the server side).
const $ = (id) => document.getElementById(id);
const api = async (path, body) => {
  const opt = body === undefined ? {} : { method: 'POST', headers: { 'Content-Type': 'application/json', 'X-ReMC': '1' }, body: JSON.stringify(body) };
  const r = await fetch(path, opt);
  const j = await r.json().catch(() => ({}));
  if (r.status === 401 && path !== '/api/login') { showLogin(); throw new Error(j.error || '로그인 필요'); }
  if (!r.ok) throw Object.assign(new Error(j.error || ('HTTP ' + r.status)), { key: j.key });
  return j;
};

const STATE = {
  STOPPED: ['꺼짐', 'var(--ink2)'], PREPARING: ['준비 중 (다운로드·설치)', 'var(--warning)'],
  STARTING: ['켜는 중', 'var(--warning)'], RUNNING: ['실행 중', 'var(--good)'], STOPPING: ['끄는 중', 'var(--warning)'],
};
const THERMAL = (t) => t <= 1 ? 'var(--good)' : t === 2 ? 'var(--warning)' : t === 3 ? 'var(--serious)' : 'var(--critical)';
const mb = (v) => v >= 1024 ? (v / 1024).toFixed(1) + 'GB' : v + 'MB';
const dur = (s) => s < 60 ? s + '초' : s < 3600 ? Math.floor(s / 60) + '분' : s < 86400 ? Math.floor(s / 3600) + '시간 ' + Math.floor(s % 3600 / 60) + '분' : Math.floor(s / 86400) + '일 ' + Math.floor(s % 86400 / 3600) + '시간';

let timer = null, since = 0, last = null, busy = false;
let picked = null;  // server chosen in the list but not started yet

function showLogin() {
  clearInterval(timer); timer = null;
  $('app').hidden = true; $('login').hidden = false; $('pw').focus();
}
function showApp() {
  $('login').hidden = true; $('app').hidden = false;
  if (!timer) { tick(); timer = setInterval(tick, 2000); }
}

$('loginForm').addEventListener('submit', async (e) => {
  e.preventDefault(); $('loginErr').textContent = '';
  try { await api('/api/login', { password: $('pw').value }); $('pw').value = ''; showApp(); }
  catch (err) { $('loginErr').textContent = err.message; }
});
$('logout').onclick = async () => { await api('/api/logout', {}).catch(() => {}); showLogin(); };

async function act(path, body) {
  $('actionErr').textContent = '';
  try { await api(path, body || {}); tick(); } catch (e) { $('actionErr').textContent = e.message; }
}
$('serverSel').addEventListener('change', () => { picked = $('serverSel').value; if (last) render(last); });
$('start').onclick = () => act('/api/start', { server: $('serverSel').value });
$('stop').onclick = () => act('/api/stop');
$('restart').onclick = () => act('/api/restart');
$('cmdForm').addEventListener('submit', async (e) => {
  e.preventDefault();
  const c = $('cmd').value.trim(); if (!c) return;
  $('cmd').value = '';
  try { await api('/api/command', { cmd: c }); } catch (err) { $('actionErr').textContent = err.message; }
});

// ---------- tiles ----------
const tiles = {};
function tile(key, label, withSpark, withMeter) {
  const el = document.createElement('div'); el.className = 'tile';
  const l = document.createElement('div'); l.className = 'lbl'; l.textContent = label;
  const v = document.createElement('div'); v.className = 'val'; v.textContent = '—';
  const s = document.createElement('div'); s.className = 'sub';
  el.append(l, v, s);
  const t = { el, v, s };
  if (withSpark) { t.spark = spark(el); }
  if (withMeter) { const m = document.createElement('div'); m.className = 'meter'; const i = document.createElement('i'); m.append(i); el.append(m); t.meter = i; }
  $('tiles').append(el); tiles[key] = t;
}
tile('players', '접속자', true);
tile('tps', 'TPS (초당 틱)');
tile('cpu', 'CPU 사용률', true);
tile('mem', '서버 메모리', true);
tile('uptime', '가동 시간');
tile('temp', '폰 온도');
tile('battery', '배터리');
tile('ram', '폰 RAM', false, true);
tile('disk', '저장공간', false, true);

// Single-series sparkline (SVG) with a crosshair + value readout on hover/touch.
function spark(parent) {
  const NS = 'http://www.w3.org/2000/svg';
  const svg = document.createElementNS(NS, 'svg'); svg.setAttribute('class', 'spark'); svg.setAttribute('preserveAspectRatio', 'none');
  const base = document.createElementNS(NS, 'line'); base.setAttribute('class', 'base');
  const line = document.createElementNS(NS, 'polyline'); line.setAttribute('class', 'line');
  const cross = document.createElementNS(NS, 'line'); cross.setAttribute('class', 'cross'); cross.style.display = 'none';
  const end = document.createElementNS(NS, 'circle'); end.setAttribute('class', 'end'); end.setAttribute('r', '4');
  svg.append(base, line, cross, end);
  const tip = document.createElement('div'); tip.className = 'tip'; tip.hidden = true;
  parent.append(svg, tip);
  // x is time: the last `window` ms end at the right edge, so a fresh server draws a short line instead of a fake trend
  const s = { data: [], fmt: (x) => String(x), window: 900000, max: null, pts: [] };
  s.draw = () => {
    const w = svg.clientWidth || 200, h = svg.clientHeight || 44, pad = 5;
    svg.setAttribute('viewBox', `0 0 ${w} ${h}`);
    base.setAttribute('x1', 0); base.setAttribute('x2', w); base.setAttribute('y1', h - pad); base.setAttribute('y2', h - pad);
    const d = s.data; if (!d.length) { line.setAttribute('points', ''); end.style.display = 'none'; s.pts = []; return; }
    const max = s.max || Math.max(1, ...d.map((p) => p[1]));
    const tl = d[d.length - 1][0];
    s.pts = d.map(([t, v]) => [pad + (w - 2 * pad) * (1 - Math.min(1, (tl - t) / s.window)), pad + (h - 2 * pad) * (1 - Math.min(1, v / max))]);
    line.setAttribute('points', s.pts.map((p) => p.join(',')).join(' '));
    const lp = s.pts[s.pts.length - 1]; end.style.display = ''; end.setAttribute('cx', lp[0]); end.setAttribute('cy', lp[1]);
  };
  const show = (ev) => {
    if (!s.pts.length) return;
    const px = ev.clientX - svg.getBoundingClientRect().left;
    let i = 0;
    s.pts.forEach((p, k) => { if (Math.abs(p[0] - px) < Math.abs(s.pts[i][0] - px)) i = k; });
    const [x] = s.pts[i];
    cross.style.display = ''; cross.setAttribute('x1', x); cross.setAttribute('x2', x); cross.setAttribute('y1', 0); cross.setAttribute('y2', svg.clientHeight);
    const ago = Math.round((s.data[s.data.length - 1][0] - s.data[i][0]) / 1000);
    tip.hidden = false;
    tip.textContent = s.fmt(s.data[i][1]) + ' · ' + (ago < 3 ? '지금' : ago >= 60 ? Math.round(ago / 60) + '분 전' : ago + '초 전');
  };
  const hide = () => { cross.style.display = 'none'; tip.hidden = true; };
  svg.addEventListener('pointermove', show); svg.addEventListener('pointerdown', show);
  svg.addEventListener('pointerleave', hide); svg.addEventListener('pointerup', hide);
  return s;
}

function meter(el, frac) {
  frac = Math.max(0, Math.min(1, frac));
  el.style.width = (frac * 100).toFixed(1) + '%';
  el.style.background = frac >= 0.9 ? 'var(--critical)' : frac >= 0.75 ? 'var(--warning)' : 'var(--accent)';
}

const NEED_EULA = '폰에서 먼저 Minecraft EULA 에 동의해야 합니다.';
function render(st) {
  last = st;
  const [label, color] = STATE[st.state] || [st.state, 'var(--ink2)'];
  $('state').textContent = label; $('dot').style.background = color;
  const sel = $('serverSel');
  const names = st.servers.map((s) => s.name + ' — ' + s.label).join('\n');
  if (sel.dataset.names !== names) {
    sel.replaceChildren(...st.servers.map((s) => { const o = document.createElement('option'); o.value = s.name; o.textContent = s.name + ' — ' + s.label; return o; }));
    sel.dataset.names = names;
  }
  if (st.state !== 'STOPPED' || !st.servers.some((s) => s.name === picked)) picked = null;
  if (picked) sel.value = picked;
  else if (st.server && document.activeElement !== sel) sel.value = st.server.name;
  sel.disabled = st.state !== 'STOPPED';
  const shown = st.servers.find((s) => s.name === picked) || st.server;
  $('serverLabel').textContent = shown ? shown.label : '서버가 없습니다. 폰에서 먼저 만드세요.';
  $('start').disabled = st.state !== 'STOPPED' || !st.eula;
  $('stop').disabled = !(st.state === 'STARTING' || st.state === 'RUNNING' || st.state === 'PREPARING');
  $('restart').disabled = !(st.state === 'RUNNING');
  if (!st.eula) $('actionErr').textContent = NEED_EULA;
  else if ($('actionErr').textContent === NEED_EULA) $('actionErr').textContent = '';

  addr($('lan'), '같은 Wi-Fi: ', st.lan.length ? st.lan.join(', ') : null, 'Wi-Fi에 연결되어 있지 않습니다');
  addr($('ext'), '외부(playit): ', st.external, '설정 안 됨 또는 대기 중');

  const hist = st.history || [];
  const win = st.periodSec * 180 * 1000;
  const series = (k) => hist.map((h) => [h[0], h[k]]);
  const p = st.players;
  tiles.players.v.textContent = p ? `${p.online} / ${p.max}` : '—';
  tiles.players.s.textContent = p ? (p.names.length ? p.names.join(', ') : '아무도 없음') : '서버가 켜지면 표시';
  Object.assign(tiles.players.spark, { data: series(3), fmt: (x) => x + '명', window: win }); tiles.players.spark.draw();

  tiles.tps.v.textContent = st.tps != null ? st.tps.toFixed(1) : '—';
  tiles.tps.s.textContent = st.tps != null ? (st.tps >= 18 ? '정상 (20이 최대)' : '렉 있음 (20이 정상)')
    : !(st.server && st.server.tpsSupported) ? 'Paper·Purpur 에서만 표시' : st.state === 'RUNNING' ? '측정 중…' : '서버가 켜지면 표시';

  tiles.cpu.v.textContent = st.state === 'STOPPED' ? '—' : Math.round(st.cpu) + '%';
  tiles.cpu.s.textContent = `폰 전체 ${st.cores}코어 기준`;
  Object.assign(tiles.cpu.spark, { data: series(1), fmt: (x) => Math.round(x) + '%', window: win, max: 100 }); tiles.cpu.spark.draw();

  tiles.mem.v.textContent = st.rssMb ? mb(st.rssMb) : '—';
  tiles.mem.s.textContent = `자바 힙 최대 ${mb(st.heapMb)}`;
  Object.assign(tiles.mem.spark, { data: series(2), fmt: (x) => mb(x), window: win }); tiles.mem.spark.draw();

  tiles.uptime.v.textContent = st.uptimeSec != null ? dur(st.uptimeSec) : '—';
  tiles.uptime.s.textContent = st.server ? st.server.name : '';

  const ph = st.phone;
  tiles.temp.v.textContent = ph.tempC != null ? ph.tempC.toFixed(1) + '°C' : '—';
  tiles.temp.s.replaceChildren(dotEl(THERMAL(ph.thermal)), document.createTextNode(' 발열 상태: ' + ph.thermalLabel));
  tiles.battery.v.textContent = ph.battery >= 0 ? ph.battery + '%' : '—';
  tiles.battery.s.textContent = ph.charging ? '충전 중' : '충전기 연결 안 됨 — 서버용 폰은 충전 권장';
  const ramKnown = ph.ramTotalMb > 0;
  tiles.ram.v.textContent = ramKnown ? '여유 ' + mb(ph.ramAvailMb) : '—';
  tiles.ram.s.textContent = ramKnown ? '전체 ' + mb(ph.ramTotalMb) : '';
  meter(tiles.ram.meter, ramKnown ? 1 - ph.ramAvailMb / ph.ramTotalMb : 0);
  tiles.disk.v.textContent = ph.storageFreeMb >= 0 ? '여유 ' + mb(ph.storageFreeMb) : '—';
  tiles.disk.s.textContent = st.folderMb != null ? '이 서버 폴더 ' + mb(st.folderMb) : '';
  meter(tiles.disk.meter, st.folderMb != null && ph.storageFreeMb > 0 ? st.folderMb / (st.folderMb + ph.storageFreeMb) : 0);
}
// "label: value" with only the value in monospace (Korean in a monospace font looks broken)
function addr(el, label, value, none) {
  const v = document.createElement('span');
  if (value) { v.className = 'mono'; v.textContent = value; } else { v.textContent = none; }
  el.replaceChildren(document.createTextNode(label), v);
}
function dotEl(color) { const d = document.createElement('span'); d.className = 'dot'; d.style.background = color; return d; }

async function tick() {
  // one at a time: two overlapping reads would start from the same `since` and print the same console lines twice
  if (busy) return;
  busy = true;
  try {
    const [st, con] = await Promise.all([api('/api/status'), api('/api/console?since=' + since)]);
    render(st);
    if (con.lines.length) {
      const el = $('console');
      const atBottom = el.scrollTop + el.clientHeight >= el.scrollHeight - 30;
      el.append(document.createTextNode(con.lines.join('\n') + '\n'));
      while (el.textContent.length > 200000) el.removeChild(el.firstChild);
      if (atBottom) el.scrollTop = el.scrollHeight;
    }
    since = con.next;
    if ($('playersCard').open) loadPlayers();
    if ($('settingsCard').open && last && last.server && !dirty().length
      && (settingsFor !== last.server.name || (settings && (settings.running !== (last.state !== 'STOPPED') || (settings.pending && last.state === 'STARTING'))))) loadSettings();
  } catch (e) { /* 401 handled in api(); network blips are retried on the next tick */ }
  finally { busy = false; }
}
window.addEventListener('resize', () => { if (last) render(last); });

// ---------- game settings (server.properties, see GameSettings.kt) ----------
let settings = null, settingsFor = null;
const inputsByKey = {};
const openGroups = new Set();  // folded groups the user opened, kept across reloads
const valueOf = (f) => { const el = inputsByKey[f.key]; return f.kind === 'BOOL' ? String(el.checked) : f.kind === 'INT' ? el.value.trim() : el.value; };
const dirty = () => settings ? settings.fields.filter((f) => inputsByKey[f.key] && valueOf(f) !== f.value) : [];
function updateDirty() {
  const n = dirty().length;
  $('saveSettings').disabled = n === 0;
  if (n) { $('settingsMsg').className = 'small muted'; $('settingsMsg').textContent = `바뀐 설정 ${n}개`; }
}
async function loadSettings() {
  try { settings = await api('/api/settings'); } catch (e) { $('settingsMsg').className = 'small err'; $('settingsMsg').textContent = e.message; return; }
  settingsFor = settings.server;
  const form = $('settingsForm');
  form.replaceChildren();
  // most-used first: 기본·접속 open; world tuning and new-world-only keys folded
  for (const [i, g] of settings.groups.entries()) {
    const folded = i >= 2;
    const fs = document.createElement(folded ? 'details' : 'fieldset');
    if (folded) {
      fs.className = 'fold sub';
      const sm = document.createElement('summary'); sm.textContent = g; fs.append(sm);
      fs.open = openGroups.has(g);
      fs.addEventListener('toggle', () => { if (fs.open) openGroups.add(g); else openGroups.delete(g); });
    } else { const lg = document.createElement('legend'); lg.textContent = g; fs.append(lg); }
    if (g === '새 월드를 만들 때만') { const n = document.createElement('div'); n.className = 'small muted'; n.textContent = '이미 만들어진 월드에는 적용되지 않습니다.'; fs.append(n); }
    for (const f of settings.fields.filter((x) => x.group === g)) {
      const row = document.createElement('label'); row.className = 'field';
      const name = document.createElement('span'); name.textContent = f.label;
      let el;
      if (f.kind === 'BOOL') { el = document.createElement('input'); el.type = 'checkbox'; el.checked = f.value === 'true'; }
      else if (f.kind === 'INT') { el = document.createElement('input'); el.type = 'number'; el.min = f.min; el.max = f.max; el.value = f.value; }
      else if (f.kind === 'CHOICE') { el = document.createElement('select'); for (const [v, l] of f.choices) { const o = document.createElement('option'); o.value = v; o.textContent = l; el.append(o); } el.value = f.value; }
      else { el = document.createElement('input'); el.type = 'text'; el.maxLength = f.maxLen; el.value = f.value; }
      el.name = f.key; el.id = 'set-' + f.key;
      el.addEventListener('input', () => { el.removeAttribute('aria-invalid'); updateDirty(); });
      el.addEventListener('change', updateDirty);
      inputsByKey[f.key] = el;
      row.append(name, el);
      const help = (f.auto ? '폰 RAM에 맞춘 자동값입니다. ' : '') + f.help;
      if (help.trim()) { const h = document.createElement('span'); h.className = 'help'; h.textContent = help; row.append(h); }
      fs.append(row);
    }
    form.append(fs);
  }
  $('settingsNote').textContent = `'${settings.server}' 서버 · ` + (settings.running
    ? '실행 중: 난이도·화이트리스트·게임 모드는 바로 적용되고, 나머지는 다시 시작하면 적용됩니다.'
    : '저장하면 다음에 서버를 켤 때 적용됩니다.');
  $('restartApply').hidden = !(settings.running && settings.pending);
  $('settingsMsg').textContent = '';
  updateDirty();
}
$('settingsCard').addEventListener('toggle', () => { if ($('settingsCard').open) loadSettings(); });
$('settingsForm').addEventListener('submit', (e) => e.preventDefault());
$('saveSettings').onclick = async () => {
  const values = {};
  for (const f of dirty()) values[f.key] = valueOf(f);
  const msg = $('settingsMsg');
  try {
    const r = await api('/api/settings', { server: settingsFor, values });
    const live = r.live.length ? ` (${r.live.join(', ')} 바로 적용)` : '';
    await loadSettings();
    msg.className = 'small ok';
    msg.textContent = `저장했습니다${live}` + (r.needsRestart ? ' — 나머지는 다시 시작하면 적용됩니다.' : '');
  } catch (e) {
    msg.className = 'small err'; msg.textContent = e.message;
    const el = e.key && inputsByKey[e.key];
    if (el) { const d = el.closest('details'); if (d) d.open = true; el.setAttribute('aria-invalid', 'true'); el.focus(); }
  }
};
$('restartApply').onclick = async () => { await act('/api/restart'); $('restartApply').hidden = true; $('settingsMsg').textContent = '다시 시작합니다…'; };

// ---------- players ----------
let actionsLoaded = false;
async function loadPlayers() {
  let pl;
  try { pl = await api('/api/players'); } catch (e) { return; }
  if (!actionsLoaded) {
    $('paction').replaceChildren(...pl.actions.map(([v, l]) => { const o = document.createElement('option'); o.value = v; o.textContent = l; return o; }));
    actionsLoaded = true;
  }
  const lists = [['지금 접속 중', pl.running ? pl.online : null], ['관리자 (OP)', pl.ops], ['화이트리스트', pl.whitelist], ['차단됨', pl.banned]];
  $('playerLists').replaceChildren(...lists.map(([title, names]) => {
    const box = document.createElement('div');
    const h = document.createElement('h3'); h.textContent = title; box.append(h);
    const ul = document.createElement('ul');
    if (!names) { const li = document.createElement('li'); li.className = 'muted small'; li.textContent = '서버가 꺼져 있습니다'; ul.append(li); }
    else if (!names.length) { const li = document.createElement('li'); li.className = 'muted small'; li.textContent = '없음'; ul.append(li); }
    for (const n of names || []) {
      const li = document.createElement('li'); const b = document.createElement('button'); b.type = 'button'; b.textContent = n;
      b.onclick = () => { $('pname').value = n; $('pname').focus(); }; li.append(b); ul.append(li);
    }
    box.append(ul); return box;
  }));
  for (const el of $('playerForm').elements) el.disabled = !pl.running;
  if (!pl.running) $('playerMsg').textContent = '서버가 켜져 있을 때 바꿀 수 있습니다.';
  else if ($('playerMsg').textContent === '서버가 켜져 있을 때 바꿀 수 있습니다.') $('playerMsg').textContent = '';
}
$('playersCard').addEventListener('toggle', () => { if ($('playersCard').open) loadPlayers(); });
$('playerForm').addEventListener('submit', async (e) => {
  e.preventDefault();
  const name = $('pname').value.trim(), action = $('paction').value;
  const msg = $('playerMsg');
  if ((action === 'BAN' || action === 'OP') && !confirm(action === 'BAN' ? `${name} 을(를) 차단할까요?` : `${name} 에게 관리자 권한(모든 명령)을 줄까요?`)) return;
  try { const r = await api('/api/player', { name, action }); msg.className = 'small ok'; msg.textContent = '보냈습니다: ' + r.command; setTimeout(loadPlayers, 1200); }
  catch (err) { msg.className = 'small err'; msg.textContent = err.message; }
});

api('/api/session').then((s) => s.authed ? showApp() : showLogin()).catch(showLogin);
