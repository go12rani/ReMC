'use strict';
// ReMC LAN web panel. Talks to WebPanel.kt; every POST carries X-ReMC: 1 (CSRF guard on the server side).
const $ = (id) => document.getElementById(id);
const api = async (path, body) => {
  const opt = body === undefined ? {} : { method: 'POST', headers: { 'Content-Type': 'application/json', 'X-ReMC': '1' }, body: JSON.stringify(body) };
  const r = await fetch(path, opt);
  const j = await r.json().catch(() => ({}));
  if (r.status === 401 && path !== '/api/login') { showLogin(); throw new Error(j.error || '로그인 필요'); }
  if (!r.ok) throw new Error(j.error || ('HTTP ' + r.status));
  return j;
};

const STATE = {
  STOPPED: ['꺼짐', 'var(--ink2)'], PREPARING: ['준비 중 (다운로드·설치)', 'var(--warning)'],
  STARTING: ['켜는 중', 'var(--warning)'], RUNNING: ['실행 중', 'var(--good)'], STOPPING: ['끄는 중', 'var(--warning)'],
};
const THERMAL = (t) => t <= 1 ? 'var(--good)' : t === 2 ? 'var(--warning)' : t === 3 ? 'var(--serious)' : 'var(--critical)';
const mb = (v) => v >= 1024 ? (v / 1024).toFixed(1) + 'GB' : v + 'MB';
const dur = (s) => s < 60 ? s + '초' : s < 3600 ? Math.floor(s / 60) + '분' : s < 86400 ? Math.floor(s / 3600) + '시간 ' + Math.floor(s % 3600 / 60) + '분' : Math.floor(s / 86400) + '일 ' + Math.floor(s % 86400 / 3600) + '시간';

let timer = null, since = 0, last = null;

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
  const s = { values: [], fmt: (x) => String(x), period: 5, max: null, pts: [] };
  s.draw = () => {
    const w = svg.clientWidth || 200, h = svg.clientHeight || 44, pad = 5;
    svg.setAttribute('viewBox', `0 0 ${w} ${h}`);
    base.setAttribute('x1', 0); base.setAttribute('x2', w); base.setAttribute('y1', h - pad); base.setAttribute('y2', h - pad);
    const vs = s.values; if (!vs.length) { line.setAttribute('points', ''); end.style.display = 'none'; return; }
    const max = s.max || Math.max(1, ...vs);
    s.pts = vs.map((v, i) => [pad + (vs.length === 1 ? w - 2 * pad : (w - 2 * pad) * i / (vs.length - 1)), pad + (h - 2 * pad) * (1 - Math.min(1, v / max))]);
    line.setAttribute('points', s.pts.map((p) => p.join(',')).join(' '));
    const lp = s.pts[s.pts.length - 1]; end.style.display = ''; end.setAttribute('cx', lp[0]); end.setAttribute('cy', lp[1]);
  };
  const show = (ev) => {
    if (s.pts.length < 2) return;
    const r = svg.getBoundingClientRect();
    const i = Math.max(0, Math.min(s.pts.length - 1, Math.round((ev.clientX - r.left) / r.width * (s.pts.length - 1))));
    const [x] = s.pts[i];
    cross.style.display = ''; cross.setAttribute('x1', x); cross.setAttribute('x2', x); cross.setAttribute('y1', 0); cross.setAttribute('y2', svg.clientHeight);
    const ago = (s.values.length - 1 - i) * s.period;
    tip.hidden = false;
    tip.textContent = s.fmt(s.values[i]) + ' · ' + (ago === 0 ? '지금' : ago >= 60 ? Math.round(ago / 60) + '분 전' : ago + '초 전');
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

function render(st) {
  last = st;
  const [label, color] = STATE[st.state] || [st.state, 'var(--ink2)'];
  $('state').textContent = label; $('dot').style.background = color;
  const sel = $('serverSel');
  const names = st.servers.map((s) => s.name).join('\n');
  if (sel.dataset.names !== names) {
    sel.replaceChildren(...st.servers.map((s) => { const o = document.createElement('option'); o.value = s.name; o.textContent = s.name + ' — ' + s.label; return o; }));
    sel.dataset.names = names;
  }
  if (st.server && document.activeElement !== sel) sel.value = st.server.name;
  sel.disabled = st.state !== 'STOPPED';
  $('serverLabel').textContent = st.server ? st.server.label : '서버가 없습니다. 폰에서 먼저 만드세요.';
  $('start').disabled = st.state !== 'STOPPED' || !st.eula;
  $('stop').disabled = !(st.state === 'STARTING' || st.state === 'RUNNING' || st.state === 'PREPARING');
  $('restart').disabled = !(st.state === 'RUNNING');
  if (!st.eula) $('actionErr').textContent = '폰에서 먼저 Minecraft EULA 에 동의해야 합니다.';

  $('lan').textContent = st.lan.length ? '같은 Wi-Fi: ' + st.lan.join(', ') : '같은 Wi-Fi: (주소 없음)';
  $('ext').textContent = st.external ? '외부(playit): ' + st.external : '외부 접속: 설정 안 됨 또는 대기 중';

  const hist = st.history || [];
  const p = st.players;
  tiles.players.v.textContent = p ? `${p.online} / ${p.max}` : '—';
  tiles.players.s.textContent = p ? (p.names.length ? p.names.join(', ') : '아무도 없음') : '서버가 켜지면 표시';
  Object.assign(tiles.players.spark, { values: hist.map((h) => h[3]), fmt: (x) => x + '명', period: st.periodSec }); tiles.players.spark.draw();

  tiles.tps.v.textContent = st.tps != null ? st.tps.toFixed(1) : '—';
  tiles.tps.s.textContent = st.tps != null ? (st.tps >= 18 ? '정상 (20이 최대)' : '렉 있음 (20이 정상)') : 'Paper·Purpur 에서만 표시';

  tiles.cpu.v.textContent = st.state === 'STOPPED' ? '—' : Math.round(st.cpu) + '%';
  tiles.cpu.s.textContent = `폰 전체 ${st.cores}코어 기준`;
  Object.assign(tiles.cpu.spark, { values: hist.map((h) => h[1]), fmt: (x) => Math.round(x) + '%', period: st.periodSec, max: 100 }); tiles.cpu.spark.draw();

  tiles.mem.v.textContent = st.rssMb ? mb(st.rssMb) : '—';
  tiles.mem.s.textContent = `자바 힙 최대 ${mb(st.heapMb)}`;
  Object.assign(tiles.mem.spark, { values: hist.map((h) => h[2]), fmt: (x) => mb(x), period: st.periodSec }); tiles.mem.spark.draw();

  tiles.uptime.v.textContent = st.uptimeSec != null ? dur(st.uptimeSec) : '—';
  tiles.uptime.s.textContent = st.server ? st.server.name : '';

  const ph = st.phone;
  tiles.temp.v.textContent = ph.tempC != null ? ph.tempC.toFixed(1) + '°C' : '—';
  tiles.temp.s.replaceChildren(dotEl(THERMAL(ph.thermal)), document.createTextNode(' 발열 상태: ' + ph.thermalLabel));
  tiles.battery.v.textContent = ph.battery >= 0 ? ph.battery + '%' : '—';
  tiles.battery.s.textContent = ph.charging ? '충전 중' : '충전기 연결 안 됨 — 서버용 폰은 충전 권장';
  tiles.ram.v.textContent = '여유 ' + mb(ph.ramAvailMb);
  tiles.ram.s.textContent = '전체 ' + mb(ph.ramTotalMb);
  meter(tiles.ram.meter, 1 - ph.ramAvailMb / ph.ramTotalMb);
  tiles.disk.v.textContent = ph.storageFreeMb >= 0 ? '여유 ' + mb(ph.storageFreeMb) : '—';
  tiles.disk.s.textContent = st.folderMb != null ? '이 서버 폴더 ' + mb(st.folderMb) : '';
  meter(tiles.disk.meter, st.folderMb != null && ph.storageFreeMb > 0 ? st.folderMb / (st.folderMb + ph.storageFreeMb) : 0);
}
function dotEl(color) { const d = document.createElement('span'); d.className = 'dot'; d.style.background = color; return d; }

async function tick() {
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
  } catch (e) { /* 401 handled in api(); network blips are retried on the next tick */ }
}
window.addEventListener('resize', () => { if (last) render(last); });

api('/api/session').then((s) => s.authed ? showApp() : showLogin()).catch(showLogin);
