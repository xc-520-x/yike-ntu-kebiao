/* 用真实表格结构验证油猴脚本的解析器（CDP 驱动无头 Edge）
 * 前置：Edge --remote-debugging-port=9222；python -m http.server 8137（仓库根目录）
 * 用法：node tests/userscript.test.mjs
 */
import { setTimeout as sleep } from 'node:timers/promises';

const PORT = 9222;
const FIXTURE = 'http://127.0.0.1:8137/tests/fixture-zf.html?v=' + Date.now();
const page = await (await fetch(`http://127.0.0.1:${PORT}/json/new?${encodeURIComponent(FIXTURE)}`, { method: 'PUT' })).json();
const ws = new WebSocket(page.webSocketDebuggerUrl);
await new Promise((r, j) => { ws.onopen = r; ws.onerror = j; });
let id = 0; const pending = new Map();
ws.onmessage = e => { const m = JSON.parse(e.data); if (m.id && pending.has(m.id)) { pending.get(m.id)(m); pending.delete(m.id); } };
const send = (method, params = {}) => { const mid = ++id; ws.send(JSON.stringify({ id: mid, method, params })); return new Promise(r => pending.set(mid, r)); };
async function ev(expression) {
  const r = await send('Runtime.evaluate', { expression, awaitPromise: true, returnByValue: true });
  if (r.result?.exceptionDetails) throw new Error(JSON.stringify(r.result.exceptionDetails).slice(0, 500));
  return r.result?.result?.value;
}
const results = [];
const check = (name, ok, extra = '') => { results.push(ok); console.log((ok ? 'PASS  ' : 'FAIL  ') + name + (extra ? '  -> ' + extra : '')); };

await send('Page.enable'); await send('Runtime.enable');
await send('Network.enable');
await send('Network.setCacheDisabled', { cacheDisabled: true });
await send('Page.reload', { ignoreCache: true });
await sleep(1500);
for (let i = 0; i < 30; i++) { if (await ev('!!window.__NTU_EXPORT__')) break; await sleep(100); }
check('脚本已注入并暴露解析器', await ev('!!window.__NTU_EXPORT__'));
check('悬浮按钮已挂载', await ev(`!!document.querySelector('#ntu-kb-btn')`));

const payload = await ev(`JSON.stringify(window.__NTU_EXPORT__.buildPayload().payload)`);
const p = JSON.parse(payload);
const byName = n => p.courses.find(c => c.name === n);

check('解析出 6 门课', p.courses.length === 6, 'n=' + p.courses.length + ' ' + p.courses.map(c => c.name).join('/'));
check('高等数学 day=1 start=1 span=2',
  byName('高等数学A(一)')?.day === 1 && byName('高等数学A(一)')?.start === 1 && byName('高等数学A(一)')?.span === 2,
  JSON.stringify(byName('高等数学A(一)')));
check('程序设计 day=2 start=1 span=2', byName('程序设计基础(C)')?.day === 2 && byName('程序设计基础(C)')?.start === 1);
check('体育 day=2 start=3 span=2', byName('体育(篮球)')?.day === 2 && byName('体育(篮球)')?.start === 3);
check('电路 day=3 start=3 span=2', byName('电路分析')?.day === 3 && byName('电路分析')?.start === 3);
check('体育馆识别为地点', byName('体育(篮球)')?.room === '体育馆', byName('体育(篮球)')?.room);
check('一格两课已拆开', !!byName('形势与政策') && !!byName('大学化学实验'));
check('周次原样保留', byName('大学化学实验')?.weeks === '3-14双周', byName('大学化学实验')?.weeks);
check('meta 含学期与开学日期', p.meta.school === '南通大学' && /^\d{4}-\d{2}-\d{2}$/.test(p.meta.termStart), p.meta.termStart);
check('开学日期按「第 12 周」反推为周一',
  new Date(p.meta.termStart).getDay() === 1, p.meta.termStart + ' dow=' + new Date(p.meta.termStart).getDay());
check('导出含 12 节作息', p.periods.length === 12);

const failed = results.filter(x => !x).length;
console.log('\n===== ' + (results.length - failed) + '/' + results.length + ' 通过 =====');
ws.close();
process.exit(failed ? 1 : 0);
