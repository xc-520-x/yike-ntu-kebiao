/* 真机验证「教务抓取脚本」：在真实浏览器里注入 jw-inject.js，喂正方课表 fixture，
 * 拦截 prompt 收回解析结果，逐项比对。
 *
 * 前置：Edge --headless=new --remote-debugging-port=9222；python -m http.server 8137
 * 用法：node tests/jwinject.test.mjs
 */
import { setTimeout as sleep } from 'node:timers/promises';
import { readFileSync } from 'node:fs';

const PORT = 9222;
const BASE = 'http://127.0.0.1:8137';
const JS = readFileSync('android/assets/jw-inject.js', 'utf8');

const page = await (await fetch(
  `http://127.0.0.1:${PORT}/json/new?${encodeURIComponent(BASE + '/tests/fixture-zf.html?v=' + Date.now())}`,
  { method: 'PUT' })).json();

const ws = new WebSocket(page.webSocketDebuggerUrl);
await new Promise((r, j) => { ws.onopen = r; ws.onerror = j; });
let id = 0;
const pending = new Map();
ws.onmessage = e => {
  const m = JSON.parse(e.data);
  if (m.id && pending.has(m.id)) { pending.get(m.id)(m); pending.delete(m.id); }
};
const send = (method, params = {}) => {
  const mid = ++id;
  ws.send(JSON.stringify({ id: mid, method, params }));
  return new Promise(r => pending.set(mid, r));
};
async function ev(expression) {
  const r = await send('Runtime.evaluate', { expression, returnByValue: true, awaitPromise: true });
  if (r.result?.exceptionDetails) {
    throw new Error(JSON.stringify(r.result.exceptionDetails).slice(0, 400));
  }
  return r.result?.result?.value;
}

const out = [];
const check = (n, ok, extra = '') => {
  out.push(ok);
  console.log((ok ? 'PASS  ' : 'FAIL  ') + n + (extra ? '  -> ' + extra : ''));
};

await send('Runtime.enable');
await send('Network.enable');
await send('Network.setCacheDisabled', { cacheDisabled: true });
await send('Page.navigate', { url: BASE + '/tests/fixture-zf.html?v=' + Date.now() });
await sleep(1400);

// 拦截 prompt，把结果存起来
await ev(`
  window.__RESULT__ = null;
  window.prompt = function (msg) {
    if (typeof msg === 'string' && msg.indexOf('__KB_IMPORT__') === 0) {
      window.__RESULT__ = msg.substring('__KB_IMPORT__'.length);
    }
    return '';
  };
  'ok'
`);

// 注入抓取脚本（与 App 里 evaluateJavascript 完全一样的执行方式）
await ev(JS);
await sleep(200);

const raw = await ev('window.__RESULT__');
check('脚本执行并回传了结果', typeof raw === 'string' && raw.length > 2,
  raw ? raw.slice(0, 80) + '…' : String(raw));

const res = JSON.parse(raw);
check('解析成功', res.ok === true, res.error || '');
check('识别出教务来源', res.source === '正方', 'source=' + res.source);

const byName = n => (res.courses || []).find(c => c.name === n);
check('课程数 = 6', (res.courses || []).length === 6,
  (res.courses || []).map(c => c.name).join('/'));

const math = byName('高等数学A(一)');
check('高等数学 day=1 start=1 span=2',
  math && math.day === 1 && math.start === 1 && math.span === 2,
  math ? JSON.stringify(math) : 'missing');
check('高等数学 地点正确', math && math.room === '教1-201', math && math.room);
check('高等数学 教师正确', math && math.teacher === '张建国', math && math.teacher);
check('高等数学 周次保留原文', math && math.weeks === '1-16周', math && math.weeks);

const pe = byName('体育(篮球)');
check('体育 day=2 start=3 span=2', pe && pe.day === 2 && pe.start === 3 && pe.span === 2,
  pe ? JSON.stringify(pe) : 'missing');
check('体育馆被识别为地点', pe && pe.room === '体育馆', pe && pe.room);

const cir = byName('电路分析');
check('电路 day=3 start=3 span=2', cir && cir.day === 3 && cir.start === 3);

check('一格两课已拆开（形势与政策 + 大学化学实验）',
  !!byName('形势与政策') && !!byName('大学化学实验'));
const chem = byName('大学化学实验');
check('化学 双周原文保留', chem && chem.weeks === '3-14双周', chem && chem.weeks);
check('化学 地点正确', chem && chem.room === '实验楼B204', chem && chem.room);

// 开学日期反推：fixture 里有「第 12 周」，算出的 termStart 必须是周一
check('识别出当前周次', res.currentWeek === 12, 'currentWeek=' + res.currentWeek);
check('反推出开学日期', /^\d{4}-\d{2}-\d{2}$/.test(res.termStart || ''), res.termStart);
const ts = new Date(res.termStart + 'T00:00:00');
check('开学日期是周一', ts.getDay() === 1, res.termStart + ' dow=' + ts.getDay());
// 从 termStart 数 12 周，应该落在本周
const mondayThisWeek = (() => {
  const n = new Date();
  return new Date(n.getFullYear(), n.getMonth(), n.getDate() - ((n.getDay() + 6) % 7));
})();
const diffWeeks = Math.round((mondayThisWeek - ts) / 86400000 / 7) + 1;
check('反推结果与「第 12 周」自洽', diffWeeks === 12, '算得第 ' + diffWeeks + ' 周');
check('识别出学期名', typeof res.term === 'string' && res.term.length > 0, res.term);

// 没有表头的页面上要给出可读错误，而不是崩
await send('Page.navigate', { url: BASE + '/README.md?v=' + Date.now() });
await sleep(900);
await ev(`window.__RESULT__=null; window.prompt=function(m){if(String(m).indexOf('__KB_IMPORT__')===0){window.__RESULT__=String(m).substring(13);} return '';}; 'ok'`);
await ev(JS);
await sleep(200);
const raw2 = await ev('window.__RESULT__');
let res2 = null;
try { res2 = JSON.parse(raw2); } catch (e) { }
check('非课表页面返回失败而不是崩溃', !!res2 && res2.ok === false,
  res2 ? res2.error : String(raw2));
check('失败时给出提示文案', !!res2 && typeof res2.error === 'string' && res2.error.length > 0,
  res2 && res2.error);

const failed = out.filter(x => !x).length;
console.log('\n===== ' + (out.length - failed) + '/' + out.length + ' 通过 =====');
ws.close();
process.exit(failed ? 1 : 0);
