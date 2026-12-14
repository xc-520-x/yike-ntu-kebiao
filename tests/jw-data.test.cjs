/* 成绩 / 考试 / 空教室解析回归：直接用真实响应样本跑，防止字段名漂移 */
const test = require('node:test');
const assert = require('node:assert');
const fs = require('node:fs');
const path = require('node:path');

const JW = require('../android/assets/jw-data.js');
const FIX = path.join(__dirname, 'fixtures');
const load = name => JSON.parse(fs.readFileSync(path.join(FIX, name), 'utf8'));

test('成绩：真实响应解析出课程、学分、绩点、学期分组', () => {
  const r = JW.parseGrades(load('cj.json'));
  assert.equal(r.count, 1);
  const it = r.terms[0].items[0];
  assert.equal(it.name, '军事训练');
  assert.equal(it.credit, 2);
  assert.equal(it.point, 2.5);
  assert.equal(it.score, 75);
  assert.equal(it.teacher, '鲁旭锋');
  assert.equal(it.assess, '考查');
  assert.equal(r.terms[0].key, '2026-3');
  assert.equal(r.terms[0].gpa, 2.5);
  assert.equal(r.terms[0].credits, 2);
  assert.equal(r.terms[0].passed, 1);
  assert.equal(r.terms[0].failed, 0);
});

test('成绩：等级制（cj=中等、bfzcj 为空）不参与均分但计入学分', () => {
  const r = JW.parseGrades({
    items: [{ kcmc: '体育', xf: '1', jd: '3.0', bfzcj: '', cj: '中等', xnm: '2026', xqm: '3' }]
  });
  const t = r.terms[0];
  assert.equal(t.items[0].score, null);
  assert.equal(t.items[0].scoreText, '中等');
  assert.equal(t.avg, null);
  assert.equal(t.credits, 1);
  assert.equal(t.gpa, 3);
});

test('成绩：多学期按新→旧排序', () => {
  const r = JW.parseGrades({
    items: [
      { kcmc: 'A', xf: '2', jd: '3', xnm: '2025', xqm: '12' },
      { kcmc: 'B', xf: '2', jd: '4', xnm: '2026', xqm: '3' }
    ]
  });
  assert.deepEqual(r.terms.map(t => t.key), ['2026-3', '2025-12']);
  assert.equal(r.total.count, 2);
  assert.equal(r.total.gpa, null);
});

test('考试：真实响应解析出日期、时间、考场、座位', () => {
  const r = JW.parseExams(load('ks.json'));
  assert.equal(r.count, 2);
  // 按考试时间升序：2026-12-21 18:30 在 2027-01-04 13:30 之前
  assert.deepEqual(r.items.map(x => x.date), ['2026-12-21', '2027-01-04']);
  r.items.forEach(x => {
    assert.match(x.date, /^\d{4}-\d{2}-\d{2}$/);
    assert.match(x.start, /^\d{2}:\d{2}$/);
    assert.match(x.end, /^\d{2}:\d{2}$/);
    assert.ok(x.room && x.seat);
  });
  const bio = r.items.find(x => x.name === '细胞生物学');
  assert.equal(bio.start, '18:30');
  assert.equal(bio.end, '20:30');
  assert.equal(bio.room, 'B207(Q)');
  assert.equal(bio.teacher, '陈颖');
  const chem = r.items.find(x => x.name === '医用基础化学');
  assert.equal(chem.start, '13:30');
  assert.equal(chem.end, '15:30');
  assert.equal(chem.campus, '启秀校区');
  assert.equal(chem.room, 'C310(Q)');
  assert.equal(chem.seat, '49');
  assert.match(chem.teacher, /孙全威/);
});

test('考试时间：多种写法都能拆出日期与起止', () => {
  assert.deepEqual(JW.parseExamTime('2027-01-04(13:30-15:30)'),
    { date: '2027-01-04', start: '13:30', end: '15:30', text: '2027-01-04(13:30-15:30)' });
  assert.equal(JW.parseExamTime('2027-01-04 8:00~10:00').start, '08:00');
  assert.equal(JW.parseExamTime('2027-01-04').date, '2027-01-04');
  assert.equal(JW.parseExamTime('').date, '');
});

test('空教室：只留 sfkjy=是 且非虚拟场地', () => {
  const raw = load('cd.json');
  const r = JW.parseRooms(raw);
  assert.equal(r.scanned, raw.items.length);
  // 接口返回的集合本身已按节次过滤过占用；sfkjy 是「可否借用」的静态属性。
  // 旧逻辑反过来筛（留 sfkjy=否）会把 84 间借不了的实验室当空教室。
  const want = raw.items.filter(x => String(x.sfkjy).trim() === '是'
    && String(x.cdlbmc).trim() !== '虚拟场地').length;
  assert.equal(r.count, want);
  assert.ok(r.count > 0, '样本里应有空教室');
  assert.ok(r.count < r.scanned, '不能把不可借用的房间也当空教室');
  assert.ok(r.items.every(x => x.category !== '虚拟场地'), '虚拟场地占位行要剔掉');
  // 排序稳定：同校区同楼栋相邻
  const keys = r.items.map(x => x.campus + '|' + x.building);
  assert.deepEqual(keys, keys.slice().sort((a, b) => a.localeCompare(b)));
  const one = r.items[0];
  assert.ok(one.room && one.building && one.campus);
  assert.equal(typeof one.seats, 'number');
});

test('空教室：请求体字段齐全，位图与星期正确', () => {
  const body = JW.roomBody({ campus: '2', year: 2026, term: '3', week: 13, days: [1, 3], periods: [1, 2] });
  const q = new URLSearchParams(body);
  for (const f of JW.ROOM_FIELDS) assert.ok(q.has(f), '缺少字段 ' + f);
  assert.equal(q.get('xqh_id'), '2');
  assert.equal(q.get('xnm'), '2026');
  assert.equal(q.get('xqm'), '3');
  assert.equal(q.get('gnmkdm'), 'N2155');
  assert.equal(q.get('jyfs'), '0');
  assert.equal(q.get('zcd'), String(2 ** 12));   // 第 13 周
  assert.equal(q.get('jcd'), String(3));          // 第 1、2 节
  assert.equal(q.get('xqj'), '1,3');
  // 空值字段也要带（正方按 form 序列化，缺字段会 500）
  assert.equal(q.get('cdlb_id'), '');
  assert.equal(q.get('sfkpk'), '');
});

test('学期口径：9 月–次年 1 月算第 1 学期', () => {
  assert.deepEqual(JW.currentTerm(new Date(2026, 8, 1)), { year: 2026, code: '3', key: '2026-3', label: '2026–2027 学年 第1学期' });
  assert.equal(JW.currentTerm(new Date(2026, 0, 5)).code, '3');
  assert.equal(JW.currentTerm(new Date(2026, 2, 5)).code, '12');
  assert.equal(JW.currentTerm(new Date(2026, 1, 5)).year, 2025);
});

test('异常响应：空体/HTML/无数组一律返回空而不是抛错', () => {
  assert.deepEqual(JW.parseGrades(null), { count: 0, terms: [], total: JW.parseGrades({}).total });
  assert.equal(JW.parseExams({ items: [] }).count, 0);
  assert.equal(JW.parseRooms({}).count, 0);
  assert.equal(JW.rows('<html>').length, 0);
});
