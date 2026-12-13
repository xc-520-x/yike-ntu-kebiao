/* 全链路：教务表格 → 油猴导出 JSON → 净课表导入 → 渲染
 * 用法：node tests/integration.mjs（需 Edge CDP 9222 + 本地 8137 服务）
 */
import { setTimeout as sleep } from 'node:timers/promises';
const PORT = 9222;
const BASE = 'http://127.0.0.1:8137';

const page = await (await fetch(`http://127.0.0.1:${PORT}/json/new?${encodeURIComponent(BASE + '/tests/fixture-zf.html?v=' + Date.now())}`, { method: 'PUT' })).json();
const ws = new WebSocket(page.webSocketDebuggerUrl);
await new Promise(r => ws.onopen = r);
let id = 0; const pending = new Map();
ws.onmessage = e => { const m = JSON.parse(e.data); if (m.id && pending.has(m.id)) { pending.get(m.id)(m); pending.delete(m.id); } };
const send = (m, p = {}) => { const i = ++id; ws.send(JSON.stringify({ id: i, method: m, params: p })); return new Promise(r => pending.set(i, r)); };
async function ev(x) {
  const r = await send('Runtime.evaluate', { expression: x, returnByValue: true, awaitPromise: true });
  if (r.result?.exceptionDetails) throw new Error(JSON.stringify(r.result.exceptionDetails).slice(0, 400));
  return r.result?.result?.value;
}
const out = [];
const check = (n, ok, extra = '') => { out.push(ok); console.log((ok ? 'PASS  ' : 'FAIL  ') + n + (extra ? '  -> ' + extra : '')); };

await send('Runtime.enable'); await send('Network.enable');
await send('Network.setCacheDisabled', { cacheDisabled: true });
await send('Page.navigate', { url: BASE + '/tests/fixture-zf.html?v=' + Date.now() });
await sleep(1200);
// 清掉 Service Worker 与 Cache Storage，避免测到旧版本脚本
await ev(`(async () => {
  if (navigator.serviceWorker) {
    const rs = await navigator.serviceWorker.getRegistrations();
    for (const r of rs) await r.unregister();
  }
  const ks = await caches.keys();
  for (const k of ks) await caches.delete(k);
  return true;
})()`);
await send('Page.reload', { ignoreCache: true });
await sleep(1500);
const json = await ev(`JSON.stringify(window.__NTU_EXPORT__.buildPayload().payload)`);
check('教务页导出 JSON', typeof json === 'string' && json.length > 300, 'bytes=' + (json || '').length);

await send('Page.navigate', { url: BASE + '/index.html' });
await sleep(1500);
for (let i = 0; i < 30; i++) { if (await ev('!!window.__KB_APP__')) break; await sleep(100); }
check('净课表加载', await ev('!!window.__KB_APP__'));

// 清空后导入，验证替换模式
const res = await ev(`(() => {
  const r = window.__KB_APP__.importText(${JSON.stringify(json)}, 'replace');
  window.__KB_APP__.renderAll();
  return JSON.stringify(r);
})()`);
const r = JSON.parse(res);
check('导入成功', r.ok === true, res);
check('导入 6 门课', await ev(`window.__KB_APP__.state.data.courses.length`) === 6);

const ty = await ev(`JSON.stringify(window.__KB_APP__.state.data.courses.find(c=>c.name==='体育(篮球)'))`);
const sport = JSON.parse(ty);
check('体育 地点/星期/节次正确', sport.room === '体育馆' && sport.day === 2 && sport.start === 3 && sport.span === 2, ty);
check('周次已展开成数组', Array.isArray(sport.weeks) && sport.weeks[0] === 1 && sport.weeks.length === 16, String(sport.weeks.length));

const chem = JSON.parse(await ev(`JSON.stringify(window.__KB_APP__.state.data.courses.find(c=>c.name==='大学化学实验'))`));
check('双周课展开为 4,6,8,10,12,14', JSON.stringify(chem.weeks) === '[4,6,8,10,12,14]', JSON.stringify(chem.weeks));

const rendered = await ev(`(() => {
  const A = window.__KB_APP__;
  const active = A.state.data.courses.filter(c => KB.courseActiveInWeek(c, A.state.week));
  const actual = [...document.querySelectorAll('.blk')];
  const signature = c => c.name + ' @' + (c.room || '地点未填写');
  const expectedNames = active.map(signature).sort();
  const actualNames = actual.map(b => b.getAttribute('aria-label')).sort();
  const placement = active.every(c => actual.some(b => b.getAttribute('aria-label') === signature(c) &&
    parseFloat(b.style.top) === (c.start - 1) * A.state.rowH + 3 &&
    parseFloat(b.style.height) === c.span * A.state.rowH - 6 &&
    b.querySelector('.rm')?.textContent === '■@' + c.room));
  A.switchView('courses');
  const rows = [...document.querySelectorAll('#allCourses .course-item')];
  const allComplete = A.state.data.courses.every(c => rows.some(b =>
    b.querySelector('.ci-head h3')?.textContent === c.name &&
    b.querySelector('.ci-room')?.textContent === (c.room ? '@' + c.room : '地点未填写') &&
    (c.teacher ? b.textContent.includes(c.teacher) : true) &&
    b.querySelector('.ci-weeks')?.textContent === KB.weeksLabel(c.weeks)));
  return { week: A.state.week, expectedNames, actualNames, placement, listCount: rows.length, allComplete };
})()`);
check('当前周课块逐条匹配有效课程', JSON.stringify(rendered.actualNames) === JSON.stringify(rendered.expectedNames), JSON.stringify(rendered));
check('当前周课块节次高度及地点正确', rendered.placement, 'week=' + rendered.week);
check('全部课程列表保留6条完整名称地点教师周次', rendered.listCount === 6 && rendered.allComplete, JSON.stringify({ count: rendered.listCount, allComplete: rendered.allComplete }));

const failed = out.filter(x => !x).length;
console.log('\n===== ' + (out.length - failed) + '/' + out.length + ' 通过 =====');
ws.close();
process.exit(failed ? 1 : 0);
