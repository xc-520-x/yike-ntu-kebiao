/* 国家法定节假日与调休（2026 年），离线内置；数据来自 timor.tech/api/holiday/year/2026。
 * file:// 下不能用 fetch 读 JSON，所以做成 JS 常量。2027 年数据公布后可替换本文件。
 */
(function (root) {
  'use strict';
  // key = MM-DD，off=true 放假，false 调休上班
  const HOLIDAYS_2026 = {
    '01-01': ['元旦', true], '01-02': ['元旦', true], '01-03': ['元旦', true], '01-04': ['元旦后补班', false],
    '02-14': ['春节前补班', false], '02-15': ['春节', true], '02-16': ['除夕', true], '02-17': ['初一', true],
    '02-18': ['初二', true], '02-19': ['初三', true], '02-20': ['初四', true], '02-21': ['初五', true],
    '02-22': ['初六', true], '02-23': ['初七', true], '02-28': ['春节后补班', false],
    '04-04': ['清明节', true], '04-05': ['清明节', true], '04-06': ['清明节', true],
    '05-01': ['劳动节', true], '05-02': ['劳动节', true], '05-03': ['劳动节', true],
    '05-04': ['劳动节', true], '05-05': ['劳动节', true], '05-09': ['劳动节后补班', false],
    '06-19': ['端午节', true], '06-20': ['端午节', true], '06-21': ['端午节', true],
    '09-20': ['国庆节前补班', false], '09-25': ['中秋节', true], '09-26': ['中秋节', true], '09-27': ['中秋节', true],
    '10-01': ['国庆节', true], '10-02': ['国庆节', true], '10-03': ['国庆节', true], '10-04': ['国庆节', true],
    '10-05': ['国庆节', true], '10-06': ['国庆节', true], '10-07': ['国庆节', true], '10-10': ['国庆节后补班', false],
  };
  function lookup(date) {
    if (!date) return null;
    const year = date.getFullYear();
    if (year !== 2026) return null; // 其他年份暂无内置数据，不猜测
    const key = String(date.getMonth() + 1).padStart(2, '0') + '-' + String(date.getDate()).padStart(2, '0');
    const row = HOLIDAYS_2026[key];
    return row ? { name: row[0], off: row[1], key } : null;
  }
  const api = { HOLIDAYS_2026, lookup, years: [2026] };
  if (typeof module === 'object' && module.exports) module.exports = api;
  else root.NTU_HOLIDAYS = api;
})(typeof globalThis !== 'undefined' ? globalThis : this);
