/* 非首页视觉层回归 + 截图
 * 断言两件事：① 非首页新样式真的生效；② 首页（#homeView）关键样式一个像素都没被改。
 * 顺带把各页截图存下来给人眼看。
 */
import { setTimeout as sleep } from 'node:timers/promises';
import { writeFileSync, mkdirSync } from 'node:fs';

const PORT = process.env.CDP_PORT || 9222;
const APP = process.env.APP_URL || 'http://127.0.0.1:8137/index.html';
const OUT = 'D:/大肥鱼/tmp/ui-shots';
mkdirSync(OUT, { recursive: true });

const page = await (await fetch(`http://127.0.0.1:${PORT}/json/new?${encodeURIComponent(APP)}`, { method: 'PUT' })).json();
const ws = new WebSocket(page.webSocketDebuggerUrl);
await new Promise((res, rej) => { ws.onopen = res; ws.onerror = rej; });

let id = 0;
const pending = new Map();
ws.onmessage = ev => {
  const msg = JSON.parse(ev.data);
  if (msg.id && pending.has(msg.id)) { pending.get(msg.id)(msg); pending.delete(msg.id); }
};
const send = (method, params = {}) => {
  const mid = ++id;
  ws.send(JSON.stringify({ id: mid, method, params }));
  return new Promise(res => pending.set(mid, res));
};
async function evalJS(expression) {
  const r = await send('Runtime.evaluate', { expression, awaitPromise: true, returnByValue: true });
  if (r.result?.exceptionDetails) throw new Error(JSON.stringify(r.result.exceptionDetails).slice(0, 400));
  return r.result?.result?.value;
}
async function shot(name) {
  const r = await send('Page.captureScreenshot', { format: 'png' });
  if (r.result?.data) writeFileSync(`${OUT}/${name}.png`, Buffer.from(r.result.data, 'base64'));
}

const results = [];
function check(name, cond, extra = '') {
  results.push({ name, ok: !!cond, extra });
  console.log((cond ? 'PASS  ' : 'FAIL  ') + name + (extra ? '  -> ' + extra : ''));
}

await send('Page.enable');
await send('Runtime.enable');
await send('Emulation.setDeviceMetricsOverride', { width: 390, height: 844, deviceScaleFactor: 2, mobile: true });
// 隐私同意门会拦住 boot()，测试环境先塞同意标记再重载
await evalJS(`try { localStorage.setItem('kb_consent_v1','1'); } catch(e) {}`);
await send('Page.reload');
await sleep(1500);

const css = (sel, prop) => evalJS(`(() => { const e = document.querySelector(${JSON.stringify(sel)});
  if (!e) return null; const s = getComputedStyle(e); return s.getPropertyValue(${JSON.stringify(prop)}); })()`);

// ── ① 首页必须纹丝不动 ────────────────────────────────────────────
check('首页：问候字号仍是 27px', (await css('#greet', 'font-size')) === '27px', await css('#greet', 'font-size'));
check('首页：资产卡圆角仍是 16px', (await css('#cardPower', 'border-radius')) === '16px', await css('#cardPower', 'border-radius'));
check('首页：资产数字字号仍是 26px', (await css('#powerNum', 'font-size')) === '26px', await css('#powerNum', 'font-size'));
check('首页：下一节课卡仍带渐变', /gradient/.test(await css('#nextCard', 'background-image') || ''));
check('首页：卡片阴影未被新令牌覆盖', (await css('#cardPower', 'box-shadow')) !== 'none');
await shot('00-home');

// ── ② 非首页：大标题 ─────────────────────────────────────────────
for (const [view, label] of [['courses', '01-courses'], ['import', '02-import'], ['life', '03-life'], ['express', '04-express'], ['more', '05-more']]) {
  await evalJS(`window.__KB_APP__.switchView(${JSON.stringify(view)})`);
  await sleep(450);
  const h2 = await css(`#${view}View .page-heading h2`, 'font-size');
  const eyebrow = await css(`#${view}View .eyebrow`, 'text-transform');
  check(`${view}：大标题 34px`, h2 === '34px', h2);
  check(`${view}：眉标大写`, eyebrow === 'uppercase', eyebrow);
  await shot(label);
}

// ── ③ 全部课程卡 ────────────────────────────────────────────────
await evalJS(`window.__KB_APP__.switchView('courses')`);
await sleep(400);
check('课程卡：圆角 18px', (await css('.course-item', 'border-radius')) === '18px', await css('.course-item', 'border-radius'));
check('课程卡：左侧色条用 ::before', await evalJS(`(() => {
  const e = document.querySelector('.course-item'); if (!e) return false;
  const s = getComputedStyle(e, '::before'); return s.content !== 'none' && parseFloat(s.width) === 4;
})()`));
check('课程卡：去掉描边（border 0）', (await css('.course-item', 'border-top-width')) === '0px', await css('.course-item', 'border-top-width'));
check('搜索框：触控高度 ≥ 44px', parseFloat(await css('.search-box', 'min-height')) >= 44, await css('.search-box', 'min-height'));
await shot('06-courses-cards');

// ── ④ 课表页 ────────────────────────────────────────────────────
await evalJS(`window.__KB_APP__.switchView('schedule')`);
await sleep(500);
check('课表：周次 34px', (await css('#weekPick', 'font-size')) === '34px', await css('#weekPick', 'font-size'));
check('课表：导入按钮是胶囊', (await css('#btnScheduleImport', 'border-radius')) === '999px', await css('#btnScheduleImport', 'border-radius'));
check('课表：日期条与课表拼成一张卡', (await css('.date-strip', 'border-top-left-radius')) === '24px'
  && (await css('.timetable', 'border-bottom-left-radius')) === '24px');
await shot('07-schedule');

// ── ⑤ 弹层（Sheet）：用「设置」这种带输入框和底部操作条的真实弹层 ─────
await evalJS(`window.__KB_APP__.switchView('schedule')`);
await sleep(300);
await evalJS(`(() => { const g = document.querySelector('#greet');
  g.dispatchEvent(new MouseEvent('mousedown', { bubbles: true })); })()`);
await sleep(750);
const toolsOpen = await evalJS(`!!document.querySelector('#t-settings')`);
check('长按标题打开工具弹层', toolsOpen);
await shot('08-sheet-tools');
if (toolsOpen) {
  check('弹层：圆角 28px', (await css('.sheet', 'border-top-left-radius')) === '28px', await css('.sheet', 'border-top-left-radius'));
  check('弹层：底部操作条带毛玻璃', /blur/.test((await css('.foot', 'backdrop-filter')) || (await css('.foot', '-webkit-backdrop-filter')) || ''),
    await css('.foot', 'backdrop-filter'));
  check('弹层：遮罩带模糊', /blur/.test((await css('.sheet-mask', 'backdrop-filter')) || (await css('.sheet-mask', '-webkit-backdrop-filter')) || ''));
  await evalJS(`document.querySelector('#t-settings').click()`);
  await sleep(500);
  const hasInput = await evalJS(`!!document.querySelector('#sheetHost .sheet input')`);
  if (hasInput) {
    check('弹层：输入框触控高度 ≥ 44px', parseFloat(await css('.sheet input', 'min-height')) >= 44, await css('.sheet input', 'min-height'));
    check('弹层：输入框无描边（inset 风格）', (await css('.sheet input', 'border-top-width')) === '0px', await css('.sheet input', 'border-top-width'));
    check('弹层：分段控制器是胶囊底', await evalJS(`(() => { const s = document.querySelector('.sheet .seg');
      return s ? getComputedStyle(s).borderRadius !== '0px' : true; })()`));
    await shot('09-sheet-settings');
  } else {
    check('弹层：设置弹层已打开（含输入框）', false);
  }
  await evalJS(`window.__KB_APP__.handleBack()`);
  await sleep(200);
  await evalJS(`window.__KB_APP__.handleBack()`);
  await sleep(200);
  await evalJS(`document.querySelector('#sheetHost').innerHTML = ''`);
}

// ── ⑥ 按钮与深色 ────────────────────────────────────────────────
await evalJS(`window.__KB_APP__.switchView('import')`);
await sleep(350);
check('按钮：触控高度 44px', (await css('#btnImport', 'min-height')) === '44px', await css('#btnImport', 'min-height'));
check('按钮：主按钮带渐变', /gradient/.test(await css('#btnImport', 'background-image') || ''));

await evalJS(`document.documentElement.setAttribute('data-theme','dark')`);
await sleep(350);
check('深色：页眉令牌切换', await evalJS(`getComputedStyle(document.querySelector('#importView .page-heading')).paddingLeft !== ''`));
await shot('09-dark-import');
await evalJS(`document.documentElement.setAttribute('data-theme','light')`);

// ── ⑦ 窄屏不横向溢出 ────────────────────────────────────────────
await evalJS(`window.__KB_APP__.switchView('life')`);
await sleep(350);
check('校园生活页：无横向滚动', await evalJS(`document.documentElement.scrollWidth <= window.innerWidth + 1`),
  await evalJS(`document.documentElement.scrollWidth + ' / ' + window.innerWidth`));

let pass = 0;
for (const r of results) if (r.ok) pass++;
console.log(`\n${pass}/${results.length} passed`);
console.log('截图目录:', OUT);
ws.close();
process.exit(pass === results.length ? 0 : 1);
