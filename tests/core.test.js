/* 纯逻辑单测：node --test tests/ */
const test = require('node:test');
const assert = require('node:assert');
const K = require('../assets/core.js');
const P = require('../assets/preset-ntu.js');

const TERM = P.meta.termStart; // 学期开学周一，从权威预设读取，避免写死旧值

test('weekOf: 开学第一周为 1，跨月正确', () => {
  // 用相对开学周一的偏移断言，开学日改了也能验证同一套周数逻辑
  const monday = K.parseDate(TERM);
  const plusDays = n => K.fmtDate(K.addDays(monday, n));
  assert.equal(K.weekOf(TERM, TERM), 1);
  assert.equal(K.weekOf(plusDays(6), TERM), 1);   // 周日仍属第 1 周
  assert.equal(K.weekOf(plusDays(7), TERM), 2);   // 下周一
  assert.equal(K.weekOf(plusDays(7 * 11 + 3), TERM), 12); // 第 12 周周四
});

test('dateOfWeekDay: 第 12 周周三 = 开学日 + 11 周 + 2 天', () => {
  const expected = K.fmtDate(K.addDays(K.parseDate(TERM), 11 * 7 + 2));
  assert.equal(K.fmtDate(K.dateOfWeekDay(K.parseDate(TERM), 12, 3)), expected);
});

test('expandWeeks: 区间 / 单双周 / 枚举 / 越界', () => {
  assert.deepEqual(K.expandWeeks('1-4'), [1, 2, 3, 4]);
  assert.deepEqual(K.expandWeeks('1-8单'), [1, 3, 5, 7]);
  assert.deepEqual(K.expandWeeks('3-14双'), [4, 6, 8, 10, 12, 14]);
  assert.deepEqual(K.expandWeeks('5,9,13'), [5, 9, 13]);
  assert.deepEqual(K.expandWeeks('1-40', 20).slice(-1), [20]);
  assert.deepEqual(K.expandWeeks(''), []);
});

test('expandWeeks: 兼容教务系统的「周」后缀写法', () => {
  assert.deepEqual(K.expandWeeks('1-16周'), Array.from({ length: 16 }, (_, i) => i + 1));
  assert.deepEqual(K.expandWeeks('3-14双周'), [4, 6, 8, 10, 12, 14]);
  assert.deepEqual(K.expandWeeks('5,9,13周'), [5, 9, 13]);
  assert.deepEqual(K.expandWeeks('第1-4周'), [1, 2, 3, 4]);
});

test('weeksLabel: 压缩成人类写法', () => {
  assert.equal(K.weeksLabel([1, 2, 3, 4]), '1-4周');
  assert.equal(K.weeksLabel(K.expandWeeks('1-16单')), '1-15单');
  assert.equal(K.weeksLabel([5, 9, 13]), '5,9,13周');
  // 字符串/对象也能吃，避免新建课程时传进来是 '1-20'
  assert.equal(K.weeksLabel('1-20'), '1-20周');
  assert.equal(K.weeksLabel({ from: 2, to: 8, parity: 'even' }), '2-8双');
});

test('layoutDay: 同格两门课并排，不重叠的一列', () => {
  const a = { id: 'a', day: 1, start: 1, span: 2 };
  const b = { id: 'b', day: 1, start: 1, span: 2 };
  const c = { id: 'c', day: 1, start: 3, span: 2 };
  const out = K.layoutDay([a, b, c]);
  const get = id => out.find(x => x.id === id);
  assert.equal(get('a').cols, 2);
  assert.equal(get('b').cols, 2);
  assert.notEqual(get('a').col, get('b').col);
  assert.equal(get('c').cols, 1);
});

test('toICS: 生成合法 VEVENT，含 RRULE 与转义', () => {
  const data = {
    meta: { termStart: TERM, school: '南通大学' },
    periods: P.periods,
    courses: [
      K.normalizeCourse({ name: '高等数学A(一)', teacher: '张建国', room: '教1-201', day: 1, start: 1, span: 2, weeks: '1-4' }),
      K.normalizeCourse({ name: '实验,化学', day: 5, start: 7, span: 2, weeks: '3-8双' }),
    ],
  };
  const ics = K.toICS(data);
  assert.match(ics, /^BEGIN:VCALENDAR/);
  assert.match(ics, /SUMMARY:高等数学A\(一\)/);
  assert.match(ics, /RRULE:FREQ=WEEKLY;COUNT=4/);
  assert.match(ics, /SUMMARY:实验\\,化学/);
  // DTSTART 用 preset 的开学日期和第 1 节开始时间，跟随官网作息而不是硬编码
  const compactTerm = TERM.replace(/-/g, '');
  const firstStart = P.periods[0].start.replace(':', '');
  assert.match(ics, new RegExp('DTSTART:' + compactTerm + 'T' + firstStart));
  assert.equal((ics.match(/BEGIN:VEVENT/g) || []).length, 4); // 1-4 一段 + 4,6,8 三段
});

test('fromICS: 与 toICS 往返，周次覆盖一致', () => {
  const courses = [
    K.normalizeCourse({ name: '大学物理', teacher: '陈涛', room: '理科楼401', day: 2, start: 5, span: 2, weeks: '1-8' }),
    K.normalizeCourse({ name: '体育', day: 3, start: 3, span: 2, weeks: '1-8双' }),
  ];
  const ics = K.toICS({ meta: { termStart: TERM }, periods: P.periods, courses });
  const back = K.fromICS(ics, TERM, P.periods);
  const cov = list => [...new Set(list.flatMap(c => c.weeks))].sort((a, b) => a - b);
  assert.deepEqual(cov(back), cov(courses));
  const phys = back.find(c => c.name === '大学物理');
  assert.equal(phys.day, 2);
  assert.equal(phys.start, 5);
  assert.equal(phys.span, 2);
  assert.equal(phys.room, '理科楼401');
  assert.equal(phys.teacher, '陈涛');
});

test('parseZFCell: 解析教务单元格', () => {
  const r = K.parseZFCell('高等数学A(一)<br>张建国<br>1-16周<br>教1-201');
  assert.equal(r.name, '高等数学A(一)');
  assert.equal(r.teacher, '张建国');
  assert.equal(r.weeks, '1-16周');
  assert.equal(r.room, '教1-201');
});

test('parsePaste: 空行分块', () => {
  const list = K.parsePaste('高等数学A(一)\n张建国\n1-16周\n教1-201\n\n大学英语\n李敏\n1-16周\n文科楼302');
  assert.equal(list.length, 2);
  assert.equal(list[1].name, '大学英语');
  assert.equal(list[1].room, '文科楼302');
});

test('nextClass: 跳过已开始的课，跨天找下一节', () => {
  const data = {
    meta: { termStart: TERM },
    periods: P.periods,
    courses: [
      K.normalizeCourse({ name: '高数', day: 4, start: 1, span: 2, weeks: '1-16' }),
      K.normalizeCourse({ name: '概率论', day: 4, start: 5, span: 2, weeks: '1-16' }),
    ],
  };
  // 2026-11-26 周四 09:00 → 第 5 节；开始时间按当前作息（冬令时 11:20）从 preset 读取
  const nx = K.nextClass(data, new Date(2026, 10, 26, 9, 0));
  const p5 = P.periods[4].start.split(':').map(Number);
  assert.equal(nx.course.name, '概率论');
  assert.equal(nx.start.getHours(), p5[0]);
  assert.equal(nx.start.getMinutes(), p5[1]);
});

test('预设数据自洽：12 节、时间递增、演示课表可展开', () => {
  assert.equal(P.periods.length, 12);
  for (let i = 1; i < P.periods.length; i++) {
    assert.ok(P.periods[i].start > P.periods[i - 1].start, '作息时间必须递增');
  }
  P.demoCourses.forEach(c => {
    const n = K.normalizeCourse(c);
    assert.ok(n.weeks.length > 0, c.name + ' 周次为空');
    assert.ok(n.start + n.span - 1 <= 12, c.name + ' 超出节次');
  });
});
