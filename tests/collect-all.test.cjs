const { test } = require('node:test');
const assert = require('node:assert');
const api = require('../android/assets/jw-ntu.js');

const term = { year: '2026', term: '3' };

test('递归收集 kbList 之外的课程数组，不漏课', () => {
  const data = {
    kbList: [ { kcmc:'正课A', xqj:'1', jcs:'1-2', zcd:'1-16周', cdmc:'教1' } ],
    data: {
      jxhjkcList: [ { kcmc:'实践课B', xqj:'2', jcs:'3-4', zcd:'5-12周', cdmc:'实验室' } ],
      extra: { rows: [ { courseName:'旁支课C', dayOfWeek:'3', jc:'5-6节', weeks:'1-8周', room:'教3' } ] },
    },
  };
  const r = api.parse(data, null, term);
  const names = r.courses.map(c => c.name);
  assert.ok(names.includes('正课A'), 'kbList');
  assert.ok(names.includes('实践课B'), '嵌套 jxhjkcList');
  assert.ok(names.includes('旁支课C'), '更深层 rows');
  assert.equal(r.courses.length, 3);
  assert.ok(r.stats.apiRows >= 3);
});

test('节次解析失败的课程不丢，兜底第1-2节并标注', () => {
  const data = { kbList: [ { kcmc:'怪节次课', xqj:'1', jcs:'第X节', zcd:'1-16周', cdmc:'教1' } ] };
  const r = api.parse(data, null, term);
  assert.equal(r.courses.length, 1, '课程必须保留');
  assert.equal(r.courses[0].start, 1);
  assert.equal(r.courses[0].span, 2);
  assert.ok(r.courses[0].note.includes('节次'), r.courses[0].note);
  assert.equal(r.stats.missingPeriod, 1);
  assert.ok(r.warnings.some(w => w.includes('节次')));
});

test('周次和节次都缺的课程也保留在全部课程', () => {
  const data = { kbList: [ { kcmc:'信息不全课', xqj:'1', cdmc:'教1' } ] };
  const r = api.parse(data, null, term);
  assert.equal(r.courses.length, 1);
  assert.equal(r.courses[0].weeks.length, 0);
  assert.ok(r.courses[0].note.includes('周次'));
});

test('未知响应仍报错，不把失败当空课表', () => {
  assert.throws(() => api.parse({ somethingElse: 1 }, null, term), /没有可识别的课程记录/);
});
