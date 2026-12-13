/* 端到端冒烟测试：用 CDP 驱动无头 Edge 真实点按钮，验证交互链路
 * 前置：Edge --headless=new --remote-debugging-port=9222；python -m http.server 8137
 * 用法：node tests/e2e.mjs
 */
import { setTimeout as sleep } from 'node:timers/promises';

const PORT = process.env.CDP_PORT || 9222;
const APP = process.env.APP_URL || 'http://127.0.0.1:8137/index.html';

// 新开一个标签页，避免落到别的页面目标上
const page = await (await fetch(`http://127.0.0.1:${PORT}/json/new?${encodeURIComponent(APP)}`, { method: 'PUT' })).json();

const ws = new WebSocket(page.webSocketDebuggerUrl);
await new Promise((res, rej) => { ws.onopen = res; ws.onerror = rej; });

let id = 0;
const pending = new Map();
ws.onmessage = ev => {
  const msg = JSON.parse(ev.data);
  if (msg.id && pending.has(msg.id)) { pending.get(msg.id)(msg); pending.delete(msg.id); }
};
function send(method, params = {}) {
  const mid = ++id;
  ws.send(JSON.stringify({ id: mid, method, params }));
  return new Promise(res => pending.set(mid, res));
}
async function evalJS(expression) {
  const r = await send('Runtime.evaluate', { expression, awaitPromise: true, returnByValue: true });
  if (r.result?.exceptionDetails) throw new Error(JSON.stringify(r.result.exceptionDetails).slice(0, 400));
  return r.result?.result?.value;
}

const results = [];
function check(name, cond, extra = '') {
  results.push({ name, ok: !!cond, extra });
  console.log((cond ? 'PASS  ' : 'FAIL  ') + name + (extra ? '  -> ' + extra : ''));
}

await send('Page.enable');
await send('Runtime.enable');
await send('Network.enable');
await send('Network.setCacheDisabled', { cacheDisabled: true });
await sleep(1200);

// 每次从干净状态开始：清 localStorage + Service Worker 缓存
await evalJS(`(async () => {
  localStorage.clear();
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

for (let i = 0; i < 40; i++) {
  if (await evalJS('!!window.__KB_APP__')) break;
  await sleep(100);
}
check('应用启动，状态已挂载', await evalJS('!!window.__KB_APP__'));

// 资产与课表的实际交互回归：旧版曾把别人的电量预填进新装，余额面板也读错来源。
const assetCase = JSON.parse(await evalJS(`(async () => {
  const A = window.__KB_APP__;
  const original = JSON.parse(JSON.stringify(A.state.data));
  const oldToday = A.state.today, oldWeek = A.state.week;
  const oldNTU = window.NTU;
  let calls = [];
  try {
    const freshPower = document.querySelector('#powerNum').textContent;
    const freshRoom = document.querySelector('#powerSub').textContent;
    window.NTU = {
      powerFetchAsync: (s,b,r,id) => calls.push([s,b,r,id]),
      openScan: () => calls.push('scan'),
    };
    A.renderAssets();
    A.state.data.power = {school:4,building:14,room:5221,label:'本人的测试房'};
    A.refreshPower(true);
    const started = calls.some(x => Array.isArray(x) && x.slice(0,3).join(',') === '4,14,5221');
    A.onPowerResult(calls[0][3],4,14,5221,JSON.stringify({ok:true,balance:23.56}));
    const fresh = document.querySelector('#powerNum').textContent === '23.56 度';
    A.state.data.power = {school:4,building:14,room:5222,label:'新测试房'};
    A.renderAssets();
    const cleared = document.querySelector('#powerNum').textContent === '——';
    A.refreshPower(true);
    A.onPowerResult(calls[0][3],4,14,5221,JSON.stringify({ok:true,balance:999}));
    const staleIgnored = document.querySelector('#powerNum').textContent === '——';
    A.onPowerResult(calls[1][3],4,14,5222,JSON.stringify({ok:true,balance:19}));
    A.onLaundryResult(JSON.stringify({ok:false,error:'NO_LOGIN'}));
    const laundryLogin = document.querySelector('#laundrySub').textContent.includes('登录');
    return JSON.stringify({freshPower,freshRoom,started,fresh,cleared,staleIgnored,laundryLogin});
  } finally {
    A.state.data = original; A.state.today = oldToday; A.state.week = oldWeek;
    if (oldNTU === undefined) delete window.NTU; else window.NTU = oldNTU;
    A.save(); A.renderAll();
  }
})()`));
check('新装不预填宿舍电量', assetCase.freshPower === '——' && assetCase.freshRoom.includes('尚未选择'), JSON.stringify(assetCase));
check('异步电量仅显示所选房间的新值', assetCase.started && assetCase.fresh && assetCase.cleared && assetCase.staleIgnored);
check('洗衣未登录明确提示', assetCase.laundryLogin);
// 校园卡余额入口已全部删除：只剩宿舍电量卡可长按/短按
const longPressResult = JSON.parse(await evalJS(`(async () => {
  const card = document.querySelector('#cardPower');
  card.dispatchEvent(new MouseEvent('mousedown', {bubbles:true}));
  await new Promise(r => setTimeout(r, 610));
  card.dispatchEvent(new MouseEvent('mouseup', {bubbles:true}));
  card.click();
  const panelOpened = document.querySelector('#sheetHost').textContent.includes('宿舍电量');
  const noWalletEntry = !document.querySelector('#sheetHost').textContent.includes('校园卡余额')
    && !document.querySelector('#cardWallet');
  window.__KB_APP__.handleBack();
  return JSON.stringify({panelOpened, noWalletEntry});
})()`));
check('电量卡长按开面板，且已无校园卡余额入口', longPressResult.panelOpened && longPressResult.noWalletEntry, JSON.stringify(longPressResult));

const bootCount = await evalJS('window.__KB_APP__.state.data.courses.length');
check('首次启动载入演示课表（11 门）', bootCount === 11, 'courses=' + bootCount);

check('表头渲染 7 天', await evalJS(`document.querySelectorAll('.date-strip .dhead').length`) === 7);
const blockCount = await evalJS(`document.querySelectorAll('.blk').length`);
check('课块已渲染', blockCount > 5, 'blocks=' + blockCount);
const scheduleFix = JSON.parse(await evalJS(`(() => {
  const A = window.__KB_APP__, old = JSON.parse(JSON.stringify(A.state.data));
  const oldToday = A.state.today, oldWeek = A.state.week;
  try {
    A.state.data.meta.termStart = '2026-08-31';
    A.state.data.courses = [
      KB.normalizeCourse({name:'本周测试课',day:1,start:3,span:2,weeks:'1-20',room:'A101'}),
      KB.normalizeCourse({name:'非本周测试课',day:1,start:3,span:2,weeks:'1',room:'A102'}),
    ];
    A.state.data.settings.showOtherWeeks = true;
    A.state.today = new Date(2026,11,7,7,0);
    A.state.week = 15;
    A.renderAll(); A.renderAll();
    const current = document.querySelector('#blocks .blk:not(.off)');
    const off = document.querySelector('#blocks .blk.off');
    const stacked = !!current && !!off && Number(getComputedStyle(current).zIndex) > Number(getComputedStyle(off).zIndex);
    const link = document.querySelector('#nextCard [data-view="schedule"]');
    if (link) link.click();
    return JSON.stringify({stacked,link:!!link,view:A.state.view});
  } finally {
    A.state.data = old; A.state.today = oldToday; A.state.week = oldWeek;
    A.save(); A.renderAll(); A.switchView('home');
  }
})()`));
check('非本周课在本周课下面', scheduleFix.stacked, JSON.stringify(scheduleFix));
check('多次重绘后完整课表入口仍有效', scheduleFix.link && scheduleFix.view === 'schedule');
check('本周高亮列存在', await evalJS(`!!document.querySelector('.dhead.today')`));

// 当前时间线默认关闭（用户要求去掉下午/晚上中间的横线），开启后也只在上课时段画、课间不画。
const lineCase = await evalJS(`(() => {
  const A = window.__KB_APP__, ps = A.state.data.periods;
  const toMin = s => { const [h, m] = s.split(':').map(Number); return h * 60 + m; };
  const cur = new Date().getHours() * 60 + new Date().getMinutes();
  const inSchool = cur >= toMin(ps[0].start) && cur <= toMin(ps[ps.length - 1].end);
  const hasDefault = !!document.querySelector('.nowline');
  // 临时开启并用固定时间验证：上课时段画、午休不画
  A.state.data.settings.showNowLine = true;
  const mk = (h, m) => { A.state.today = new Date(2026, 11, 8, h, m); A.state.week = KB.weekOf(A.state.today, KB.parseDate(A.state.data.meta.termStart)); };
  mk(11, 30); A.renderAll(); const inClass = !!document.querySelector('.nowline');
  mk(12, 30); A.renderAll(); const breakTime = !!document.querySelector('.nowline');
  A.state.data.settings.showNowLine = false; A.renderAll();
  return JSON.stringify({ inSchool, hasDefault, inClass, breakTime, cur });
})()`);
const lc = JSON.parse(lineCase);
check('时间线默认关闭', lc.hasDefault === false, lineCase);
check('开启后上课时段画线、午休不画', lc.inClass === true && lc.breakTime === false, lineCase);

// 加号从长按标题的工具面板进入（首页右上角已清空）
await evalJS(`(() => {
  const g = document.querySelector('#greet');
  g.dispatchEvent(new MouseEvent('mousedown', { bubbles: true }));
  return new Promise(r => setTimeout(() => { document.querySelector('#t-add')?.click(); r(1); }, 700));
})()`);
await sleep(200);
check('加号弹出添加菜单', await evalJS(`!!document.querySelector('#add-jw') && !!document.querySelector('#add-manual')`));
check('头部教务导入按钮已移除（入口只在加号菜单）', await evalJS(`!document.querySelector('#btnJwHead')`));
await evalJS(`document.querySelector('#add-manual').click()`);
await sleep(200);
check('加课抽屉打开', await evalJS(`!!document.querySelector('#f-name')`));
// 返回键：抽屉打开时先关抽屉，而不是退出 App
const back1 = await evalJS(`window.__KB_APP__.handleBack()`);
check('返回键先关抽屉', back1 === 'closed-sheet' && await evalJS(`!document.querySelector('#f-name')`), String(back1));
// 重新打开抽屉继续后面的加课流程（长按标题 → 添加课程）
await evalJS(`(() => {
  const g = document.querySelector('#greet');
  g.dispatchEvent(new MouseEvent('mousedown', { bubbles: true }));
  return new Promise(r => setTimeout(() => { document.querySelector('#t-add')?.click(); r(1); }, 700));
})()`);
await sleep(150);
await evalJS(`document.querySelector('#add-manual').click()`);
await sleep(150);
await evalJS(`(() => {
  document.querySelector('#f-name').value = 'E2E 测试课';
  document.querySelector('#f-teacher').value = '测试老师';
  document.querySelector('#f-room').value = '教9-101';
  document.querySelector('#f-day').value = '6';
  document.querySelector('#f-start').value = '11';
  document.querySelector('#f-span').value = '2';
  document.querySelector('#f-weeks').value = '1-8';
  document.querySelector('#f-save').click();
})()`);
await sleep(300);
const afterAdd = await evalJS(`window.__KB_APP__.state.data.courses.length`);
check('保存后课程数 +1', afterAdd === bootCount + 1, 'courses=' + afterAdd);
check('抽屉已关闭', await evalJS(`!document.querySelector('#f-name')`));
const addedCourse = await evalJS(`(() => {
  const A = window.__KB_APP__;
  const c = A.state.data.courses.find(c => c.name === 'E2E 测试课');
  const week = A.state.week;
  const expectedActive = KB.courseActiveInWeek(c, week);
  const visible = [...document.querySelectorAll('.blk')].some(b => b.getAttribute('aria-label') === 'E2E 测试课 @教9-101');
  A.switchView('courses');
  const row = [...document.querySelectorAll('#allCourses .course-item')].find(b => b.querySelector('h3')?.textContent === c.name);
  const complete = row && row.textContent.includes(c.room) && row.textContent.includes(c.teacher) && row.textContent.includes(KB.weeksLabel(c.weeks));
  A.state.week = 3; A.renderAll(); A.switchView('schedule');
  const block = [...document.querySelectorAll('.blk')].find(b => b.getAttribute('aria-label') === 'E2E 测试课 @教9-101');
  const placement = block && parseFloat(block.style.top) === 10 * A.state.rowH + 3 &&
    parseFloat(block.style.height) === 2 * A.state.rowH - 6 && block.style.left.includes('71.428') &&
    block.querySelector('.rm')?.textContent === '教9-101';
  A.state.week = week; A.renderAll();
  return { week, expectedActive, visible, complete: !!complete, placement: !!placement, day: c.day, start: c.start, span: c.span, weeks: c.weeks };
})()`);
check('新课是否在当前周出现严格遵守1-8周', addedCourse.visible === addedCourse.expectedActive, JSON.stringify(addedCourse));
// 课程卡结构：周次标签 + 地点单独一行 + 星期节次一行
const cardShape = await evalJS(`(() => {
  window.__KB_APP__.switchView('courses');
  const b = document.querySelector('#allCourses .course-item');
  if (!b) return JSON.stringify({ ok: false });
  return JSON.stringify({
    ok: true,
    head: !!b.querySelector('.ci-head h3'),
    weeks: !!b.querySelector('.ci-weeks'),
    room: !!b.querySelector('.ci-room'),
    meta: !!b.querySelector('.ci-meta'),
    noTeacherPlaceholder: !b.innerText.includes('教师未填写'),
    overflow: document.documentElement.scrollWidth > innerWidth,
  });
})()`);
{
  const s = JSON.parse(cardShape);
  check('课程卡结构：周次标签/地点/元信息', s.ok && s.head && s.weeks && s.room && s.meta);
  check('课程卡不再显示「教师未填写」占位', s.noTeacherPlaceholder === true);
  check('课程页无横向溢出', s.overflow === false);
}

check('全部课程显示新课完整名称地点教师周次', addedCourse.complete, JSON.stringify(addedCourse));
check('切到第3周显示周六11-12节及地点', addedCourse.placement && addedCourse.day === 6 && addedCourse.start === 11 && addedCourse.span === 2 && JSON.stringify(addedCourse.weeks) === '[1,2,3,4,5,6,7,8]', JSON.stringify(addedCourse));

// 周次切换（当前周按开学日期动态算，不写死）
const curWeek = await evalJS(`(() => {
  const m = window.__KB_APP__.state.data.meta;
  return KB.weekOf(new Date(), m.termStart);
})()`);
// 向左滑动课表切到下一周（无 <> 按钮）
await evalJS(`(() => {
  const area = document.querySelector('.timetable');
  const opts = { bubbles: true };
  area.dispatchEvent(new MouseEvent('mousedown', Object.assign({ clientX: 300, clientY: 400, button: 0 }, opts)));
  area.dispatchEvent(new MouseEvent('mouseup', Object.assign({ clientX: 220, clientY: 400, button: 0 }, opts)));
})()`);
await sleep(150);
const wk = await evalJS(`window.__KB_APP__.state.week`);
check('左滑切到下一周', wk === curWeek + 1, `cur=${curWeek} got=${wk}`);
check('课表下方周次条已删除', await evalJS(`!document.querySelector('#weekStrip') && !document.querySelector('#otherWeekList')`));
check('周切换按钮已删除', await evalJS(`!document.querySelector('#nextWeek') && !document.querySelector('#prevWeek')`));
check('滑动提示文字已删除', await evalJS(`!document.querySelector('.swipe-hint')`));
await evalJS(`document.querySelector('#btnToday').click()`);
await sleep(150);
const back = await evalJS(`window.__KB_APP__.state.week`);
check('回到本周', back === curWeek, `cur=${curWeek} got=${back}`);

// 导入（JSON 数组）
await evalJS(`document.querySelector('#btnImport').click()`);
await sleep(200);
await evalJS(`(() => {
  const ta = document.querySelector('#i-text');
  ta.value = JSON.stringify([{name:'导入课A', day:2, start:9, span:2, weeks:'1-16', room:'教3-201'},
                             {name:'导入课B', day:7, start:1, span:2, weeks:'2-10双'}]);
  document.querySelector('#i-go').click();
})()`);
await sleep(300);
const preview = await evalJS(`(() => {
  const rows = [...document.querySelectorAll('.preview-list .course-item')];
  return { count: window.__KB_APP__.state.data.courses.length, confirm: !!document.querySelector('#preview-confirm'), rows: rows.map(r => r.textContent), names: rows.map(r => r.querySelector('h3')?.textContent), summary: document.querySelector('.preview-summary')?.textContent };
})()`);
check('JSON识别后只预览不写入', preview.count === afterAdd && preview.confirm && preview.rows.length === 2, JSON.stringify(preview));
check('预览逐条保留两门课程及完整地点', JSON.stringify(preview.names) === '["导入课A","导入课B"]' && preview.rows[0].includes('@教3-201') && preview.summary.includes('未核对完整学期'), JSON.stringify(preview));
await evalJS(`document.querySelector('#preview-confirm').click()`);
await sleep(200);
const afterImport = await evalJS(`window.__KB_APP__.state.data.courses.length`);
check('确认后JSON导入追加2门', afterImport === afterAdd + 2 && await evalJS(`!document.querySelector('#preview-confirm')`), 'courses=' + afterImport);
const weeksB = await evalJS(`JSON.stringify(window.__KB_APP__.state.data.courses.find(c=>c.name==='导入课B').weeks)`);
check('双周次解析为 [2,4,6,8,10]', weeksB === '[2,4,6,8,10]', weeksB);

// ICS 导出 / 回读
const icsLen = await evalJS(`KB.toICS(window.__KB_APP__.state.data).length`);
check('ICS 生成非空', icsLen > 500, 'len=' + icsLen);
check('ICS 结构完整', await evalJS(`/BEGIN:VCALENDAR[\\s\\S]*END:VCALENDAR/.test(KB.toICS(window.__KB_APP__.state.data))`));
const roundtrip = await evalJS(`(() => {
  const d = window.__KB_APP__.state.data;
  const back = KB.fromICS(KB.toICS(d), d.meta.termStart, d.periods);
  return JSON.stringify([...new Set(back.flatMap(c=>c.weeks))].sort((a,b)=>a-b));
})()`);
check('ICS 回读周次覆盖一致', roundtrip === '[1,2,3,4,5,6,7,8,9,10,11,12,13,14,15,16]', roundtrip);

// 刷新后持久化
await evalJS(`location.reload()`);
await sleep(1500);
for (let i = 0; i < 40; i++) { if (await evalJS('!!window.__KB_APP__')) break; await sleep(100); }
const persisted = await evalJS(`window.__KB_APP__.state.data.courses.length`);
check('刷新后数据仍在 localStorage', persisted === afterImport, 'courses=' + persisted);

// 更多页只保留「下一节课」和「今天」，菜单列表已删
await evalJS(`document.querySelector('[data-view="more"]').click()`);
await sleep(200);
check('更多页只剩下一节课与今天',
  await evalJS(`!document.querySelector('#moreView .menu-list') && !!document.querySelector('#nextBody') && !!document.querySelector('#todayList')`));

// 工具入口改为长按标题，功能仍可用
await evalJS(`window.__KB_APP__.switchView('schedule')`);
const tools = await evalJS(`(() => {
  const brand = document.querySelector('#greet');
  brand.dispatchEvent(new MouseEvent('mousedown', { bubbles: true }));
  return new Promise(r => setTimeout(() => {
    const has = !!document.querySelector('#t-settings') && !!document.querySelector('#t-export') && !!document.querySelector('#t-diag') && !!document.querySelector('#t-insight');
    document.querySelector('#t-close')?.click();
    r(has);
  }, 700));
})()`);
check('长按标题可打开工具（设置/导出/诊断/洞察）', tools === true, String(tools));
await evalJS(`document.querySelector('#sheetHost').innerHTML = ''`);

// 响应速度回归：阈值取实测值的数倍，只拦「明显变慢」，不卡正常波动
const perf = await evalJS(`(() => {
  const A = window.__KB_APP__, K = window.KB;
  A.state.data.courses = [];
  for (let i = 0; i < 27; i++) A.state.data.courses.push(K.normalizeCourse({
    name: '压测课' + i, day: (i % 7) + 1, start: (i % 12) + 1, span: (i % 3) + 1,
    weeks: '1-16', room: '教' + i, teacher: '师' + i,
  }));
  A.state.data.meta.totalWeeks = 30;
  A.renderAll();
  const bench = (fn, n = 40) => {
    for (let i = 0; i < 6; i++) fn();
    const t0 = performance.now();
    for (let i = 0; i < n; i++) fn();
    return (performance.now() - t0) / n;
  };
  const r = {
    renderAll: bench(() => A.renderAll()),
    switchView: bench(() => { A.switchView('schedule'); A.switchView('courses'); A.switchView('more'); }),
    weekTurn: bench(() => { A.state.week = A.state.week % 30 + 1; A.renderAll(); }),
  };
  A.switchView('schedule');
  return JSON.stringify(r);
})()`);
const pf = JSON.parse(perf);
check('全量重绘 < 15ms', pf.renderAll < 15, pf.renderAll.toFixed(2) + 'ms');
check('三页来回切换 < 9ms', pf.switchView < 9, pf.switchView.toFixed(2) + 'ms');
check('切周 < 15ms', pf.weekTurn < 15, pf.weekTurn.toFixed(2) + 'ms');

const failed = results.filter(r => !r.ok);
console.log('\n===== ' + (results.length - failed.length) + '/' + results.length + ' 通过 =====');
ws.close();
process.exit(failed.length ? 1 : 0);
