/* 验证自动导入脚本 jw-auto.js 的三个阶段：
 *   1. 课表页  → __KB_RESULT__（含课程、开学日期）
 *   2. 门户页  → __KB_LINK__（找到「我的课表」并按分数排序）
 *   3. 无关页  → __KB_NONE__
 *
 * 前置：Edge --headless=new --remote-debugging-port=9222；python -m http.server 8137
 * 用法：node tests/jwauto.test.mjs
 */
import { setTimeout as sleep } from 'node:timers/promises';
import { readFileSync } from 'node:fs';

const PORT = 9222;
const BASE = 'http://127.0.0.1:8137';
const JS = readFileSync('android/assets/jw-auto.js', 'utf8');

const page = await (await fetch(
  `http://127.0.0.1:${PORT}/json/new?${encodeURIComponent(BASE + '/tests/fixture-portal.html?v=' + Date.now())}`,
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
  if (r.result?.exceptionDetails) throw new Error(JSON.stringify(r.result.exceptionDetails).slice(0, 400));
  return r.result?.result?.value;
}

const out = [];
const check = (n, ok, extra = '') => {
  out.push(ok);
  console.log((ok ? 'PASS  ' : 'FAIL  ') + n + (extra ? '  -> ' + extra : ''));
};

/** 装 prompt 钩子，注入脚本，取回结果 */
async function runOn(url) {
  await send('Page.navigate', { url: url + (url.includes('?') ? '&' : '?') + 'v=' + Date.now() });
  await sleep(1100);
  await ev(`
    window.__P__ = null;
    window.prompt = function (m) {
      if (typeof m === 'string' && m.indexOf('__KB_') === 0) window.__P__ = m;
      return '';
    };
    'ok'
  `);
  await ev(JS);
  await sleep(150);
  return ev('window.__P__');
}

await send('Runtime.enable');
await send('Network.enable');
await send('Network.setCacheDisabled', { cacheDisabled: true });

// ---------- 阶段 1：课表页 ----------
const r1 = await runOn(BASE + '/tests/fixture-zf.html');
check('课表页返回 __KB_RESULT__', typeof r1 === 'string' && r1.startsWith('__KB_RESULT__'),
  r1 ? r1.slice(0, 40) + '…' : String(r1));
const res = JSON.parse(r1.replace('__KB_RESULT__', ''));
check('解析成功', res.ok === true);
check('课程数 6', (res.courses || []).length === 6, (res.courses || []).map(c => c.name).join('/'));
check('来源识别为正方', res.source === '正方', res.source);
const math = (res.courses || []).find(c => c.name === '高等数学A(一)');
check('高等数学 day=1 start=1 span=2', math && math.day === 1 && math.start === 1 && math.span === 2,
  math ? JSON.stringify(math) : 'missing');
check('地点 教1-201', math && math.room === '教1-201', math && math.room);
check('一格两课已拆开',
  !!(res.courses || []).find(c => c.name === '形势与政策') &&
  !!(res.courses || []).find(c => c.name === '大学化学实验'));
const chem = (res.courses || []).find(c => c.name === '大学化学实验');
check('双周原文保留', chem && chem.weeks === '3-14双周', chem && chem.weeks);
check('当前周次 = 12', res.currentWeek === 12, 'currentWeek=' + res.currentWeek);
check('反推开学日期', /^\d{4}-\d{2}-\d{2}$/.test(res.termStart || ''), res.termStart);
const ts = new Date(res.termStart + 'T00:00:00');
check('开学日期是周一', ts.getDay() === 1, res.termStart + ' dow=' + ts.getDay());

// ---------- 阶段 2：门户页 ----------
const r2 = await runOn(BASE + '/tests/fixture-portal.html');
check('门户页返回 __KB_LINK__', typeof r2 === 'string' && r2.startsWith('__KB_LINK__'),
  r2 ? r2.slice(0, 40) + '…' : String(r2));
const link = JSON.parse(r2.replace('__KB_LINK__', ''));
const cands = link.candidates || [];
check('找到候选链接', cands.length > 0, 'n=' + cands.length);
check('第一名是「我的课表」', cands[0] && /课表/.test(cands[0].text), cands[0] && cands[0].text);
check('课表链接是绝对地址', cands[0] && /^https?:\/\//.test(cands[0].url), cands[0] && cands[0].url);
check('教师课表排在本科课表后面',
  cands.length > 1 && !/教师/.test(cands[0].text),
  cands.map(c => c.text).join(' | '));
check('空教室查询不算课表',
  !cands.some(c => /空教室/.test(c.text)),
  cands.map(c => c.text).join(' | '));

// ---------- 阶段 3：无关页 ----------
const r3 = await runOn(BASE + '/README.md');
check('无关页返回 __KB_NONE__', typeof r3 === 'string' && r3.startsWith('__KB_NONE__'),
  r3 ? r3.slice(0, 60) : String(r3));
const none = JSON.parse(r3.replace('__KB_NONE__', ''));
check('给出了原因', typeof none.reason === 'string' && none.reason.length > 0, none.reason);

// ---------- 边界：表格很多但没课表 ----------
const r4 = await runOn(BASE + '/index.html');
check('课表 App 自身页面不误判为课表',
  typeof r4 === 'string' && (r4.startsWith('__KB_NONE__') || r4.startsWith('__KB_LINK__')),
  r4 ? r4.slice(0, 40) : String(r4));

const failed = out.filter(x => !x).length;
console.log('\n===== ' + (out.length - failed) + '/' + out.length + ' 通过 =====');
ws.close();
process.exit(failed ? 1 : 0);
