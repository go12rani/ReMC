#!/usr/bin/env node
// Renders every <section class="slide"> of a card-news deck to PNG at exactly 1080x1350, checks the layout,
// and writes an overview sheet of all slides.
//
//   node render.js <deck.html> [--out <dir>] [--prefix <name>]
//
// Output: <out>/<prefix>-01.png … and <out>/_overview.png (not for posting; for reviewing all slides at once).
// Exit code 3 = layout warnings (images are still written): fix them and render again.
// Checks: fonts loaded, slide size, content running into the bottom handle or past the side margins,
// text overflowing a fixed-size box. Elements inside [data-bleed] (phone mocks) and the frame are exempt.
const path = require('path');
const fs = require('fs');

let chromium;
try { ({ chromium } = require('playwright')); } catch (e) {
  console.error('playwright not found: run `npm i playwright` (or use a global install) and try again');
  process.exit(1);
}

const args = process.argv.slice(2);
const opt = (name, def) => { const i = args.indexOf(name); return i >= 0 ? args[i + 1] : def; };
const deck = args.find((a, i) => !a.startsWith('--') && !(i > 0 && args[i - 1].startsWith('--')));
if (!deck) { console.error('usage: node render.js <deck.html> [--out <dir>] [--prefix <name>]'); process.exit(1); }
const deckPath = path.resolve(deck);
const outDir = path.resolve(opt('--out', path.join(path.dirname(deckPath), 'out')));
const prefix = opt('--prefix', 'card');
const W = 1080, H = 1350, SIDE = 40, FOOT_GAP = 16;

(async () => {
  fs.mkdirSync(outDir, { recursive: true });
  const browser = await chromium.launch();
  const page = await browser.newPage({ viewport: { width: 1200, height: 1500 }, deviceScaleFactor: 1 });
  const errors = [];
  page.on('pageerror', (e) => errors.push(String(e)));
  page.on('requestfailed', (r) => errors.push('failed to load ' + r.url()));
  await page.goto('file://' + deckPath);
  await page.evaluate(() => document.fonts.ready);
  const warnings = [...errors];

  const fontOk = await page.evaluate(() => ['500', '700', '800'].every((w) => document.fonts.check(`${w} 40px Pretendard`)));
  if (!fontOk) warnings.push('Pretendard is not loaded — is fonts/ next to cards.css?');

  const slides = await page.$$('section.slide');
  if (!slides.length) warnings.push('no <section class="slide"> found');
  const files = [];
  for (let i = 0; i < slides.length; i++) {
    const n = String(i + 1).padStart(2, '0');
    const found = await slides[i].evaluate((s, c) => {
      const out = [];
      const r = s.getBoundingClientRect();
      if (Math.round(r.width) !== c.W || Math.round(r.height) !== c.H) out.push(`slide is ${r.width}x${r.height}, not ${c.W}x${c.H}`);
      const feet = [...s.querySelectorAll('.handle')].map((h) => h.getBoundingClientRect().top - r.top);
      const limit = (feet.length ? Math.min(...feet) : c.H - 60) - c.FOOT_GAP;
      const name = (el) => {
        const t = (el.textContent || '').replace(/\s+/g, ' ').trim().slice(0, 28);
        return `<${el.tagName.toLowerCase()}${el.className && typeof el.className === 'string' ? '.' + el.className.trim().replace(/\s+/g, '.') : ''}> "${t}"`;
      };
      const bad = new Set();
      for (const el of s.querySelectorAll('*')) {
        if (el.closest('.top, .handle, [data-bleed]')) continue;
        const b = el.getBoundingClientRect();
        if (!b.width || !b.height) continue;
        const top = b.top - r.top, bottom = b.bottom - r.top, left = b.left - r.left, right = b.right - r.left;
        let why = null;
        if (bottom > limit && top < c.H) why = `bottom at ${Math.round(bottom)}px runs into the handle (keep above ${Math.round(limit)}px)`;
        else if (right > c.W - c.SIDE || left < c.SIDE) why = `sticks out sideways (x ${Math.round(left)}–${Math.round(right)})`;
        else if (el.children.length || el.textContent.trim()) {
          // a box with a fixed height (cards in a grid): does its content need more room than it has?
          const prev = el.style.height;
          el.style.height = 'auto';
          const natural = el.getBoundingClientRect().height;
          el.style.height = prev;
          if (natural > b.height + 2) why = `content needs ${Math.round(natural)}px but the box is ${Math.round(b.height)}px tall`;
          else if (el.scrollWidth > el.clientWidth + 2 && el.clientWidth) why = `text too wide for its box (${el.scrollWidth} > ${el.clientWidth}px)`;
        }
        if (why) bad.add({ el, why });
      }
      // report only the outermost offender of each problem
      const list = [...bad];
      for (const x of list) if (!list.some((y) => y !== x && y.el.contains(x.el) && y.why.split(' ')[0] === x.why.split(' ')[0])) out.push(`${name(x.el)} ${x.why}`);
      return out;
    }, { W, H, SIDE, FOOT_GAP });
    found.forEach((w) => warnings.push(`slide ${n}: ${w}`));
    const file = path.join(outDir, `${prefix}-${n}.png`);
    await slides[i].screenshot({ path: file });
    files.push(file);
    console.log(file);
  }

  // overview: all slides at 1/4 size, 4 per row
  if (files.length) {
    const cols = Math.min(4, files.length), rows = Math.ceil(files.length / cols), tw = 270, th = 338, gap = 12;
    const sheet = await browser.newPage({ viewport: { width: cols * tw + (cols + 1) * gap, height: rows * (th + 26) + (rows + 1) * gap }, deviceScaleFactor: 1 });
    const imgs = files.map((f, i) => `<figure><img src="data:image/png;base64,${fs.readFileSync(f).toString('base64')}"><figcaption>${String(i + 1).padStart(2, '0')}</figcaption></figure>`).join('');
    await sheet.setContent(`<style>body{margin:0;padding:${gap}px;background:#ddd;display:grid;grid-template-columns:repeat(${cols},${tw}px);gap:${gap}px;font:600 14px sans-serif}
      figure{margin:0}img{width:${tw}px;height:${th}px;display:block}figcaption{height:26px;line-height:26px;color:#333}</style>${imgs}`);
    const ov = path.join(outDir, '_overview.png');
    await sheet.screenshot({ path: ov, fullPage: true });
    console.log(ov);
  }
  await browser.close();

  if (warnings.length) {
    console.log('\nLAYOUT WARNINGS — fix and render again:');
    warnings.forEach((w) => console.log('  - ' + w));
    process.exitCode = 3;
  } else console.log('\nlayout check: OK');
})();
