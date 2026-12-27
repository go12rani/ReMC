// End-to-end check of the LAN web panel with a real browser (run by WebPanelTest.browserEndToEnd).
// usage: node web-panel.js <base url> <password> <screenshot dir>
const { chromium } = require('playwright');
const [base, password, shots] = process.argv.slice(2);

(async () => {
  const browser = await chromium.launch();
  const problems = [];
  const run = async (name, opts, fn) => {
    const ctx = await browser.newContext(opts);
    const page = await ctx.newPage();
    page.on('pageerror', (e) => problems.push(`${name}: pageerror ${e.message}`));
    // 4xx answers are expected here (wrong password, invalid values); real problems are JS errors
    page.on('console', (m) => { if (m.type() === 'error' && !/status of 4\d\d/.test(m.text())) problems.push(`${name}: console ${m.text()}`); });
    try { await fn(page); } finally { await ctx.close(); }
  };
  const state = (page) => page.locator('#state').textContent();
  const step = (s) => console.log('step:', s);

  await run('desktop', { viewport: { width: 1200, height: 900 }, colorScheme: 'light' }, async (page) => {
    await page.goto(base);
    await page.locator('#pw').waitFor({ state: 'visible' });
    step('wrong password');
    await page.fill('#pw', 'nope');
    await page.press('#pw', 'Enter');
    await page.waitForFunction(() => document.getElementById('loginErr').textContent.includes('틀렸습니다'));
    await page.screenshot({ path: `${shots}/web-login.png` });
    step('login');
    await page.fill('#pw', password);
    await page.press('#pw', 'Enter');
    await page.locator('#app').waitFor({ state: 'visible' });
    await page.waitForFunction(() => document.getElementById('state').textContent === '꺼짐');
    const options = await page.locator('#serverSel option').allTextContents();
    if (options.length !== 2) throw new Error('server list: ' + options.join(' | '));
    if (!(await page.locator('#restart').isDisabled())) throw new Error('restart should be disabled while stopped');
    step('picking another server sticks across refreshes');
    const other = (await page.locator('#serverSel option').evaluateAll((o) => o.map((x) => x.value))).find((v) => v !== '웹 테스트');
    await page.selectOption('#serverSel', other);
    await page.locator('#serverSel').blur();
    await page.waitForTimeout(4500);
    if ((await page.inputValue('#serverSel')) !== other) throw new Error('the chosen server jumped back');
    await page.selectOption('#serverSel', '웹 테스트');
    step('settings follow the server state');
    await page.click('#settingsCard > summary');
    await page.waitForFunction(() => document.getElementById('settingsNote').textContent.includes('다음에 서버를 켤 때'));
    step('start');
    await page.click('#start');
    await page.waitForFunction(() => document.getElementById('state').textContent === '실행 중', null, { timeout: 30000 });
    if (!(await page.locator('#serverSel').isDisabled())) throw new Error('server select should lock while running');
    step('command');
    await page.fill('#cmd', 'say 웹에서 인사');
    await page.press('#cmd', 'Enter');
    await page.waitForFunction(() => document.getElementById('console').textContent.includes('[Server] 웹에서 인사'), null, { timeout: 10000 });
    await page.fill('#cmd', 'fake-join Alex');
    await page.press('#cmd', 'Enter');
    step('players tile');
    await page.waitForFunction(() => [...document.querySelectorAll('.tile')].some((t) => t.textContent.includes('Alex')), null, { timeout: 20000 });
    await page.screenshot({ path: `${shots}/web-running-light.png`, fullPage: true });
    step('game settings');
    await page.waitForFunction(() => document.getElementById('settingsNote').textContent.includes('실행 중'), null, { timeout: 5000 });
    await page.locator('#set-difficulty').waitFor();
    if (!(await page.locator('#saveSettings').isDisabled())) throw new Error('save should start disabled');
    await page.selectOption('#set-difficulty', 'hard');
    await page.fill('#set-max-players', '0');
    await page.click('#saveSettings');
    await page.waitForFunction(() => document.getElementById('settingsMsg').textContent.includes('최대 인원'));
    if ((await page.getAttribute('#set-max-players', 'aria-invalid')) !== 'true') throw new Error('invalid field should be marked');
    // world tuning starts folded; an invalid value inside a folded group unfolds it
    if (await page.locator('#set-view-distance').isVisible()) throw new Error('world group should start folded');
    await page.fill('#set-max-players', '9');
    await page.click('#settingsForm summary:text-is("월드")');
    const vd = await page.inputValue('#set-view-distance');
    await page.fill('#set-view-distance', '99');
    await page.click('#settingsForm summary:text-is("월드")');
    await page.click('#saveSettings');
    await page.waitForFunction(() => document.getElementById('settingsMsg').textContent.includes('시야'));
    if (!(await page.locator('#set-view-distance').isVisible())) throw new Error('error should unfold the world group');
    await page.fill('#set-view-distance', vd);
    await page.fill('#set-motd', '웹에서 바꾼 설명');
    await page.click('#saveSettings');
    await page.waitForFunction(() => document.getElementById('settingsMsg').textContent.includes('저장했습니다'));
    if (await page.locator('#restartApply').isHidden()) throw new Error('restart button should appear (max-players needs a restart)');
    if ((await page.inputValue('#set-max-players')) !== '9') throw new Error('value not kept after reload');
    await page.locator('#settingsCard').screenshot({ path: `${shots}/web-settings.png` });
    step('players');
    await page.click('#playersCard > summary');
    await page.waitForFunction(() => document.getElementById('playerLists').textContent.includes('Alex'));
    await page.click('#playerLists button:has-text("Alex")');
    if ((await page.inputValue('#pname')) !== 'Alex') throw new Error('clicking a name should fill the field');
    page.once('dialog', (d) => d.accept());
    await page.selectOption('#paction', 'OP');
    await page.click('#playerForm button[type=submit]');
    await page.waitForFunction(() => document.getElementById('playerMsg').textContent.includes('op Alex'));
    await page.waitForFunction(() => [...document.querySelectorAll('#playerLists > div')].some((d) => d.textContent.startsWith('관리자') && d.textContent.includes('Alex')), null, { timeout: 10000 });
    await page.locator('#playersCard').screenshot({ path: `${shots}/web-players.png` });
    step('restart to apply');
    await page.click('#restartApply');
    await page.waitForFunction(() => document.getElementById('console').textContent.includes('max-players=9 difficulty=hard'), null, { timeout: 40000 });
    step('console lines are printed once');
    for (let i = 0; i < 6; i++) { await page.fill('#cmd', `say once-${i}`); await page.press('#cmd', 'Enter'); await page.evaluate(() => { tick(); tick(); }); }
    await page.waitForFunction(() => document.getElementById('console').textContent.includes('[Server] once-5'), null, { timeout: 10000 });
    await page.waitForTimeout(2500);
    const text = await page.locator('#console').textContent();
    for (let i = 0; i < 6; i++) if (text.split(`[Server] once-${i}`).length !== 2) throw new Error(`once-${i} printed ${text.split(`[Server] once-${i}`).length - 1} times`);
    if (await page.locator('#restartApply').isVisible()) throw new Error('nothing waits for a restart any more');
    step('stop');
    await page.click('#stop');
    await page.waitForFunction(() => document.getElementById('state').textContent === '꺼짐', null, { timeout: 30000 });
    step('logout');
    await page.click('#logout');
    await page.locator('#pw').waitFor({ state: 'visible' });
  });

  await run('phone-dark', { viewport: { width: 390, height: 844 }, colorScheme: 'dark', deviceScaleFactor: 2 }, async (page) => {
    await page.goto(base);
    await page.fill('#pw', password);
    await page.press('#pw', 'Enter');
    await page.locator('#app').waitFor({ state: 'visible' });
    await page.waitForTimeout(500);
    const overflow = await page.evaluate(() => document.documentElement.scrollWidth > window.innerWidth);
    if (overflow) problems.push('phone-dark: horizontal scroll');
    await page.screenshot({ path: `${shots}/web-stopped-dark-phone.png`, fullPage: true });
  });

  await browser.close();
  if (problems.length) { console.log(problems.join('\n')); process.exit(2); }
  console.log('OK');
})().catch((e) => { console.log('FAILED:', e.message); process.exit(1); });
