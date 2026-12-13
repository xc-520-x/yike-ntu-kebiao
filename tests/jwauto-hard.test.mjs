/* v2 解析器的困难场景测试：专打之前漏抓的点
 *   1. 一格三门课（多个 div，无 ---- 分隔）
 *   2. 信息在 title 属性里
 *   3. 上午 / 下午分两个表格
 *   4. 地点在教师前面
 *   5. 周次怪写法 + 地点 J1-201
 *
 * 用法：node tests/jwauto-hard.test.mjs
 */
import { setTimeout as sleep } from 'node:timers/promises';
import { readFileSync } from 'node:fs';

const PORT = 9222;
const BASE = 'http://127.0.0.1:8137';
const JS = readFileSync('android/assets/jw-auto.js', 'utf8');

const page = await (await fetch(
  `http://127.0.0.1:${PORT}/json/new?${encodeURIComponent(BASE + '/tests/fixture-zf-hard.html?v=' + Date.now())}`,
  { method: 'PUT' })).json();

const ws = new WebSocket(page.webSocketDebuggerUrl);
await new Promise((r, j) => { ws.onopen = r; ws.onerror = j; });
let id = 0; const pending = new Map();
ws.onmessage = e => { const m = JSON.parse(e.data); if (m.id && pending.has(m.id)) { pending.get(m.id)(m); pending.delete(m.id); } };
const send = (m, p = {}) => { const i = ++id; ws.send(JSON.stringify({ id: i, method: m, params: p })); return new Promise(r => pending.set(i, r)); };
async function ev(x) {
  const r = await send('Runtime.evaluate', { expression: x, returnByValue: true, awaitPromise: true });
  if (r.result?.exceptionDetails) throw new Error(JSON.stringify(r.result.exceptionDetails).slice(0, 500));
  return r.result?.result?.value;
}
const out = [];
const check = (n, ok, extra = '') => { out.push(ok); console.log((ok ? 'PASS  ' : 'FAIL  ') + n + (extra ? '  -> ' + extra : '')); };

await send('Runtime.enable'); await send('Network.enable');
await send('Network.setCacheDisabled', { cacheDisabled: true });
await send('Page.navigate', { url: BASE + '/tests/fixture-zf-hard.html?v=' + Date.now() });
await sleep(1400);

await ev(`window.__P__=null; window.prompt=function(m){if(String(m).indexOf('__KB_')===0)window.__P__=m;return '';}; 'ok'`);
await ev(JS);
await sleep(200);

const raw = await ev('window.__P__');
check('返回 __KB_RESULT__', typeof raw === 'string' && raw.startsWith('__KB_RESULT__'),
  raw ? raw.slice(0, 50) : String(raw));

const res = JSON.parse(raw.replace('__KB_RESULT__', ''));
const cs = res.courses || [];
const byName = n => cs.find(c => c.name === n);

console.log('\n--- 抓到的课程 ---');
cs.forEach(c => console.log(`  ${c.day}/${c.start}+${c.span}  ${c.name}  |  师:${c.teacher || '-'}  |  地:${c.room || '-'}  |  ${c.weeks || '-'}${c.note ? '  | 注:' + c.note : ''}`));
console.log('');

// 1) 一格三门课必须全抓到
check('一格三门课全部抓到（高数/线代/复变）',
  !!byName('高等数学A(一)') && !!byName('线性代数') && !!byName('复变函数'),
  ['高等数学A(一)', '线性代数', '复变函数'].map(n => n + ':' + (byName(n) ? 'Y' : 'N')).join(' '));

const m = byName('高等数学A(一)');
check('高数 周次/地点/教师 都对',
  m && m.weeks === '1-16周' && m.room === '教1-201' && m.teacher === '张建国',
  m ? JSON.stringify({ w: m.weeks, r: m.room, t: m.teacher }) : 'missing');
check('线代 周次正确', byName('线性代数') && byName('线性代数').weeks === '1-8周',
  byName('线性代数') && byName('线性代数').weeks);

// 2) title 属性里的信息要读出来
const phy = byName('大学物理实验');
check('title 里的课名读到（大学物理实验）', !!phy, phy ? phy.name : 'missing');
check('title 里的地点读到（物理实验中心B203）', phy && /B203/.test(phy.room || ''),
  phy ? phy.room : 'missing');
check('title 里的教师读到（陈涛）', phy && phy.teacher === '陈涛', phy ? phy.teacher : 'missing');

// 3) 第二个表格（下午）的课也要抓到
check('下午表格的课抓到（计算机网络）', !!byName('计算机网络'),
  byName('计算机网络') ? `day=${byName('计算机网络').day} start=${byName('计算机网络').start}` : 'missing');
check('下午表格的课抓到（体育羽毛球）', !!byName('体育(羽毛球)'),
  byName('体育(羽毛球)') ? `day=${byName('体育(羽毛球)').day}` : 'missing');
check('计算机网络 地点正确', byName('计算机网络') && byName('计算机网络').room === '教3-401',
  byName('计算机网络') && byName('计算机网络').room);

// 4) 地点在前、教师在后、课名夹中间
const cir = byName('电路分析');
check('乱序格子仍能认出课名（电路分析）', !!cir, cir ? cir.name : 'missing');
check('乱序格子 地点认对（工科楼203）', cir && cir.room === '工科楼203', cir ? cir.room : 'missing');
check('乱序格子 教师认对（刘洋）', cir && cir.teacher === '刘洋', cir ? cir.teacher : 'missing');

// 5) 周次怪写法 + J1-201 地点
const se = byName('软件工程');
check('怪周次原文保留（1~16周(单)）', se && se.weeks === '1~16周(单)', se ? se.weeks : 'missing');
check('J1-201 认成地点', se && se.room === 'J1-201', se ? se.room : 'missing');

// 6) 节次要对（不能因为两个表都从第1行数而错位）
check('上午课节次从第1节起', m && m.start === 1, m ? 'start=' + m.start : 'missing');
check('下午课节次从第5节起', byName('计算机网络') && byName('计算机网络').start === 5,
  byName('计算机网络') ? 'start=' + byName('计算机网络').start : 'missing');

// 7) 总数
check('总课程数 = 8', cs.length === 8, 'n=' + cs.length);
check('没有任何课缺课名', cs.every(c => c.name && c.name.length > 0),
  cs.filter(c => !c.name).length + ' 门无名字');
check('没有任何课缺地点', cs.every(c => c.room && c.room.length > 0),
  cs.filter(c => !c.room).map(c => c.name).join(',') || '全部有地点');

// 8) 统计信息
check('stats 报告用了 2 个表格', res.stats && res.stats.used === 2,
  res.stats ? JSON.stringify(res.stats) : 'missing');

const failed = out.filter(x => !x).length;
console.log('\n===== ' + (out.length - failed) + '/' + out.length + ' 通过 =====');
ws.close();
process.exit(failed ? 1 : 0);
