const { test } = require('node:test');
const assert = require('node:assert');
const api = require('../android/assets/jw-ntu.js');

const cases = [
  ['1-16周', [1,2,3,4,5,6,7,8,9,10,11,12,13,14,15,16]],
  ['1-16周(单)', [1,3,5,7,9,11,13,15]],
  ['1-16周(双)', [2,4,6,8,10,12,14,16]],
  ['1-16周单', [1,3,5,7,9,11,13,15]],
  ['1-16周双', [2,4,6,8,10,12,14,16]],
  ['第1-16周', [1,2,3,4,5,6,7,8,9,10,11,12,13,14,15,16]],
  ['3-14双周', [4,6,8,10,12,14]],
  ['11-13周(单),14-18周', [11,13,14,15,16,17,18]],
  ['7周,15周', [7,15]],
  ['5,9,13周', [5,9,13]],
  ['1~16周', [1,2,3,4,5,6,7,8,9,10,11,12,13,14,15,16]],
  ['1-16周(单周)', [1,3,5,7,9,11,13,15]],
  ['逢双周(2-16)', [2,4,6,8,10,12,14,16]],
];

test('parseWeeks 覆盖教务系统常见周次写法', () => {
  for (const [raw, expected] of cases) {
    const got = api.parseWeeks(raw);
    assert.deepEqual(got, expected, raw + ' -> ' + JSON.stringify(got));
  }
});

test('parse 不因周次写法异常而丢课', () => {
  const rows = [
    { kcmc: '测试课A', xqj: '1', jcs: '1-2', zcd: '逢双周(2-16)', cdmc: '教1', xm: '老师' },
    { kcmc: '测试课B', xqj: '2', jcs: '3-4', zcd: '未知写法', cdmc: '教2', xm: '老师' },
  ];
  const r = api.parse({ kbList: rows }, null, { year: '2026', term: '3' });
  assert.equal(r.courses.length, 2, '两门课都要保留');
  assert.ok(r.courses.some(c => c.name === '测试课A' && c.weeks.length > 0));
  assert.ok(r.courses.some(c => c.name === '测试课B' && c.note && c.note.includes('周次')));
});
