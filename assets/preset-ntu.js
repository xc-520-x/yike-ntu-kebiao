/* 南通大学预设数据：作息时间 / 学期 / 校区。
 * 作息来自南通大学官网《教学作息时间表》：
 * https://www.ntu.edu.cn/2018/0228/c763a35845/page.htm
 * 5–9 月夏令时、10–4 月冬令时， diverges 从第 6 节起（下午整体推后 30 分钟）。
 * 按当前日期自动选表；开学第一周日期与每节时间仍可在「设置」里改。
 */
(function (root, factory) {
  const api = factory();
  if (typeof module === 'object' && module.exports) module.exports = api;
  else root.NTU_PRESET = api;
})(typeof globalThis !== 'undefined' ? globalThis : this, function () {
  'use strict';

  // 冬令时：10 月–4 月。上午 1–5 节两套相同。
  const WINTER = [
    { i: 1, start: '07:50', end: '08:30' },
    { i: 2, start: '08:40', end: '09:20' },
    { i: 3, start: '09:35', end: '10:15' },
    { i: 4, start: '10:30', end: '11:10' },
    { i: 5, start: '11:20', end: '12:00' },
    { i: 6, start: '13:30', end: '14:10' },
    { i: 7, start: '14:20', end: '15:00' },
    { i: 8, start: '15:20', end: '16:00' },
    { i: 9, start: '16:10', end: '16:50' },
    { i: 10, start: '18:30', end: '19:10' },
    { i: 11, start: '19:20', end: '20:00' },
    { i: 12, start: '20:10', end: '20:50' },
  ];
  // 夏令时：5 月–9 月。下午 6–12 节整体推后 30 分钟。
  const SUMMER = [
    { i: 1, start: '07:50', end: '08:30' },
    { i: 2, start: '08:40', end: '09:20' },
    { i: 3, start: '09:35', end: '10:15' },
    { i: 4, start: '10:30', end: '11:10' },
    { i: 5, start: '11:20', end: '12:00' },
    { i: 6, start: '14:00', end: '14:40' },
    { i: 7, start: '14:50', end: '15:30' },
    { i: 8, start: '15:50', end: '16:30' },
    { i: 9, start: '16:40', end: '17:20' },
    { i: 10, start: '19:00', end: '19:40' },
    { i: 11, start: '19:50', end: '20:30' },
    { i: 12, start: '20:40', end: '21:20' },
  ];
  const SUMMER_MONTHS = [5, 6, 7, 8, 9];
  // 默认按当前月份选；用户可钉住某一套（学校临时调时不用改代码）。
  function periodsFor(month, mode) {
    const summer = mode === 'summer' || (mode !== 'winter' && SUMMER_MONTHS.indexOf(month) >= 0);
    return (summer ? SUMMER : WINTER).map(p => Object.assign({}, p));
  }
  const periods = periodsFor(new Date().getMonth() + 1, 'auto');

  const meta = {
    school: '南通大学',
    campus: '啬园校区',
    term: '2026-2027 学年第一学期',
    termStart: '2026-08-31',
    totalWeeks: 20,
    periodsPerDay: 12,
  };

  // 演示用课表（首次启动写入，可一键清空后导入自己的）
  const demoCourses = [
    { name: '高等数学A(一)', teacher: '张建国', room: '教1-201', day: 1, start: 1, span: 2, weeks: '1-16' },
    { name: '大学英语(三)', teacher: '李敏', room: '文科楼302', day: 1, start: 3, span: 2, weeks: '1-16' },
    { name: '程序设计基础(C)', teacher: '王磊', room: '教2-105', day: 2, start: 1, span: 2, weeks: '1-16' },
    { name: '大学物理', teacher: '陈涛', room: '理科楼401', day: 2, start: 5, span: 2, weeks: '1-16' },
    { name: '体育(篮球)', teacher: '赵鹏', room: '体育馆', day: 3, start: 3, span: 2, weeks: '1-16' },
    { name: '电路分析', teacher: '刘洋', room: '工科楼203', day: 3, start: 5, span: 2, weeks: '1-16' },
    { name: '思想道德与法治', teacher: '孙丽', room: '教1-301', day: 4, start: 1, span: 2, weeks: '1-12' },
    { name: '概率论与数理统计', teacher: '周强', room: '理科楼205', day: 4, start: 5, span: 2, weeks: '1-16' },
    { name: '数据结构', teacher: '吴斌', room: '教2-301', day: 5, start: 3, span: 2, weeks: '1-16' },
    { name: '大学化学实验', teacher: '郑华', room: '实验楼B204', day: 5, start: 7, span: 2, weeks: '3-14双' },
    { name: '形势与政策', teacher: '马晓', room: '教1-101', day: 4, start: 9, span: 2, weeks: '5,9,13' },
  ];

  return { meta, periods, WINTER, SUMMER, SUMMER_MONTHS, periodsFor, demoCourses };
});
