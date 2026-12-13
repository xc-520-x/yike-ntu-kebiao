/* 净课表 · 纯逻辑层（无 DOM，可在 Node 里直接 require 做单测）
 * 目标：周次计算 / 单双周展开 / 重叠排布 / ICS 导入导出 / 教务文本解析
 */
(function (root, factory) {
  const api = factory();
  if (typeof module === 'object' && module.exports) module.exports = api;
  else root.KB = Object.assign(root.KB || {}, api);
})(typeof globalThis !== 'undefined' ? globalThis : this, function () {
  'use strict';

  /* ---------- 日期 ---------- */
  function parseDate(s) {
    if (s instanceof Date) return new Date(s.getFullYear(), s.getMonth(), s.getDate());
    const m = /^(\d{4})-(\d{1,2})-(\d{1,2})$/.exec(String(s).trim());
    if (!m) throw new Error('日期格式应为 YYYY-MM-DD: ' + s);
    return new Date(+m[1], +m[2] - 1, +m[3]);
  }
  function pad(n) { return String(n).padStart(2, '0'); }
  function fmtDate(d) { return d.getFullYear() + '-' + pad(d.getMonth() + 1) + '-' + pad(d.getDate()); }
  function addDays(d, n) { const x = new Date(d); x.setDate(x.getDate() + n); return x; }
  // 周一 = 0 ... 周日 = 6
  function dowIndex(d) { return (d.getDay() + 6) % 7; }
  function mondayOf(d) { return addDays(parseDate(d), -dowIndex(parseDate(d))); }
  function weekOf(date, termStart) {
    const a = mondayOf(termStart), b = mondayOf(date);
    return Math.floor((b - a) / 86400000 / 7) + 1;
  }
  function dateOfWeekDay(termStart, week, day) { // day: 1..7
    return addDays(mondayOf(termStart), (week - 1) * 7 + (day - 1));
  }

  /* ---------- 周次 ---------- */
  // 支持: "1-16" / "1-16单" / "1-16双" / "1,3,5" / "3-15单" / 数组 / {from,to,parity}
  function expandWeeks(spec, maxWeek) {
    maxWeek = maxWeek || 30;
    if (spec == null || spec === '') return [];
    if (Array.isArray(spec)) {
      return [...new Set(spec.map(Number).filter(n => n >= 1 && n <= maxWeek))].sort((a, b) => a - b);
    }
    if (typeof spec === 'object') spec = `${spec.from}-${spec.to}${spec.parity === 'odd' ? '单' : spec.parity === 'even' ? '双' : ''}`;
    const out = new Set();
    String(spec).split(/[,，、\s]+/).filter(Boolean).forEach(part => {
      // 兼容教务系统写法：1-16周 / 第1-16周 / 3-14双周 / 5,9,13周
      part = part.replace(/^第/, '').replace(/[（(](单|双)[)）]/g, '$1').replace(/周次|周/g, '');
      let parity = 0;
      if (/单$/.test(part)) { parity = 1; part = part.replace(/单$/, ''); }
      else if (/双$/.test(part)) { parity = 2; part = part.replace(/双$/, ''); }
      const m = /^(\d+)\s*[-~－—]\s*(\d+)$/.exec(part);
      if (m) {
        let a = +m[1], b = +m[2];
        if (a > b) [a, b] = [b, a];
        for (let i = a; i <= Math.min(b, maxWeek); i++) {
          if (parity === 1 && i % 2 === 0) continue;
          if (parity === 2 && i % 2 === 1) continue;
          out.add(i);
        }
      } else if (/^\d+$/.test(part)) {
        const i = +part;
        if (i >= 1 && i <= maxWeek) out.add(i);
      }
    });
    return [...out].sort((a, b) => a - b);
  }

  function weeksLabel(weeks) {
    if (typeof weeks === 'string' || (weeks && !Array.isArray(weeks))) weeks = expandWeeks(weeks, 30);
    if (!weeks || !weeks.length) return '未设置周次';
    const a = [...weeks].sort((x, y) => x - y);
    const runs = [];
    let s = a[0], p = a[0];
    for (let i = 1; i < a.length; i++) {
      if (a[i] === p + 1) { p = a[i]; continue; }
      runs.push([s, p]); s = p = a[i];
    }
    runs.push([s, p]);
    // 只有「每段都是单独一周、且相邻段正好差 2」才能压成单双周写法
    const sameParity = runs.length > 1 && runs.every(r => r[0] === r[1]) &&
      runs.every((r, i) => i === 0 || r[0] === runs[i - 1][1] + 2);
    if (sameParity) {
      return `${runs[0][0]}-${runs[runs.length - 1][1]}${runs[0][0] % 2 ? '单' : '双'}`;
    }
    return runs.map(([x, y]) => (x === y ? String(x) : `${x}-${y}`)).join(',') + '周';
  }

  function courseActiveInWeek(course, week) {
    return Array.isArray(course.weeks) && course.weeks.indexOf(week) !== -1;
  }

  /* ---------- 重叠排布 ---------- */
  // 同一天内按 (start, span) 计算并列列号；返回 [{...course, col, cols}]
  function layoutDay(list) {
    const items = list.slice().sort((a, b) => a.start - b.start || b.span - a.span);
    const clusters = [];
    let cur = null;
    items.forEach(it => {
      const end = it.start + it.span;
      if (!cur || it.start >= cur.end) { cur = { items: [it], end }; clusters.push(cur); }
      else { cur.items.push(it); cur.end = Math.max(cur.end, end); }
    });
    const out = [];
    clusters.forEach(cl => {
      const cols = [];
      const placed = [];
      cl.items.forEach(it => {
        const end = it.start + it.span;
        let ci = cols.findIndex(c => c.every(x => x.start + x.span <= it.start || x.start >= end));
        if (ci === -1) { cols.push([]); ci = cols.length - 1; }
        cols[ci].push(it);
        placed.push({ it, col: ci });
      });
      placed.forEach(p => out.push(Object.assign({}, p.it, { col: p.col, cols: cols.length })));
    });
    return out;
  }

  /* ---------- 课程规范化 ---------- */
  // 原超级课程表实测 13 色中心值（逆向报告，未随仓库发布），柔和低饱和；非本周灰为第 14 色。
  const PALETTE = ['#5ee5e7', '#3ced94', '#58e837', '#a0e912', '#f7d83e', '#ffba30',
    '#ff9166', '#ff8080', '#ff8cd1', '#cd79f9', '#9c7dff', '#71a2fe', '#6ac8f7'];
  function hashColor(name) {
    let h = 0;
    for (const ch of String(name || '')) h = (h * 31 + ch.codePointAt(0)) % 100000;
    return PALETTE[h % PALETTE.length];
  }
  let _seq = 0;
  function uid() { return 'c' + Date.now().toString(36) + (_seq++).toString(36) + Math.random().toString(36).slice(2, 5); }

  function normalizeCourse(raw) {
    const c = Object.assign({}, raw);
    c.id = c.id || uid();
    c.name = String(c.name || '未命名课程').trim();
    c.teacher = String(c.teacher || '').trim();
    c.room = String(c.room || '').trim();
    c.note = String(c.note || '').trim();
    c.day = Math.min(7, Math.max(1, parseInt(c.day, 10) || 1));
    c.start = Math.min(20, Math.max(1, parseInt(c.start, 10) || 1));
    c.span = Math.min(21 - c.start, Math.max(1, parseInt(c.span, 10) || 2));
    c.weeks = expandWeeks(c.weeks, 30);
    c.color = c.color || hashColor(c.name);
    return c;
  }

  /* ---------- ICS ---------- */
  function icsStamp(d) {
    return d.getFullYear() + pad(d.getMonth() + 1) + pad(d.getDate()) + 'T' +
      pad(d.getHours()) + pad(d.getMinutes()) + '00';
  }
  function icsEsc(s) {
    return String(s || '').replace(/\\/g, '\\\\').replace(/;/g, '\\;').replace(/,/g, '\\,').replace(/\r?\n/g, '\\n');
  }
  function icsUnesc(s) {
    return String(s || '').replace(/\\n/gi, '\n').replace(/\\,/g, ',').replace(/\\;/g, ';').replace(/\\\\/g, '\\');
  }
  function runsOf(weeks) {
    const a = [...weeks].sort((x, y) => x - y), runs = [];
    let s = a[0], p = a[0];
    for (let i = 1; i < a.length; i++) {
      if (a[i] === p + 1) { p = a[i]; continue; }
      runs.push([s, p]); s = p = a[i];
    }
    if (a.length) runs.push([s, p]);
    return runs;
  }
  // data: {meta:{termStart}, periods:[{start,end}], courses:[]}
  function toICS(data, now) {
    const termStart = parseDate(data.meta.termStart);
    const L = ['BEGIN:VCALENDAR', 'VERSION:2.0', 'PRODID:-//JingKeBiao//NTU//CN',
      'CALSCALE:GREGORIAN', 'X-WR-CALNAME:' + icsEsc(data.meta.school || '课表'),
      'X-WR-TIMEZONE:Asia/Shanghai'];
    const stamp = icsStamp(now || new Date());
    // 预解析作息时间，避免每个课程每个周段都 split+map（导出 27 门课时重复上百次）
    const starts = data.periods.map(p => { const [h, m] = p.start.split(':').map(Number); return [h, m]; });
    const ends = data.periods.map(p => { const [h, m] = p.end.split(':').map(Number); return [h, m]; });
    const weekLabels = new Map();
    data.courses.forEach(c => {
      if (!c.weeks || !c.weeks.length) return;
      const label = weeksLabel(c.weeks);
      weekLabels.set(c, label);
      runsOf(c.weeks).forEach(([w1, w2]) => {
        const i1 = c.start - 1, i2 = Math.min(c.start + c.span - 2, data.periods.length - 1);
        const hm1 = starts[i1], hm2 = ends[i2];
        if (!hm1 || !hm2) return;
        const d = dateOfWeekDay(termStart, w1, c.day);
        const ds = new Date(d.getFullYear(), d.getMonth(), d.getDate(), hm1[0], hm1[1]);
        const de = new Date(d.getFullYear(), d.getMonth(), d.getDate(), hm2[0], hm2[1]);
        L.push('BEGIN:VEVENT');
        L.push('UID:' + c.id + '-w' + w1 + '@ntu-kebiao');
        L.push('DTSTAMP:' + stamp + 'Z');
        L.push('DTSTART:' + icsStamp(ds));
        L.push('DTEND:' + icsStamp(de));
        L.push('SUMMARY:' + icsEsc(c.name));
        if (c.room) L.push('LOCATION:' + icsEsc(c.room));
        const desc = [c.teacher ? '教师: ' + c.teacher : '', c.note ? '备注: ' + c.note : '',
          '周次: ' + weekLabels.get(c)].filter(Boolean).join('\n');
        if (desc) L.push('DESCRIPTION:' + icsEsc(desc));
        if (w2 > w1) L.push(`RRULE:FREQ=WEEKLY;COUNT=${w2 - w1 + 1}`);
        L.push('END:VEVENT');
      });
    });
    L.push('END:VCALENDAR');
    return L.join('\r\n') + '\r\n';
  }

  function parseICSDate(v) {
    const m = /^(\d{4})(\d{2})(\d{2})T(\d{2})(\d{2})(\d{2})?(Z)?$/.exec(String(v).trim());
    if (!m) return null;
    return { y: +m[1], mo: +m[2], d: +m[3], h: +m[4], mi: +m[5], utc: !!m[7] };
  }

  // 把 ICS 事件还原成课程（以 termStart 为第 1 周基准）
  function fromICS(text, termStart, periods) {
    const lines = String(text).replace(/\r\n/g, '\n').replace(/\n[ \t]/g, '').split('\n');
    const events = [];
    let cur = null;
    lines.forEach(line => {
      const up = line.toUpperCase();
      if (up === 'BEGIN:VEVENT') { cur = {}; return; }
      if (up === 'END:VEVENT') { if (cur) events.push(cur); cur = null; return; }
      if (!cur) return;
      const i = line.indexOf(':');
      if (i < 0) return;
      const key = line.slice(0, i).toUpperCase().split(';')[0];
      const val = line.slice(i + 1);
      cur[key] = val;
    });
    const ts = parseDate(termStart);
    const courses = [];
    events.forEach(ev => {
      const sd = parseICSDate(ev.DTSTART), ed = parseICSDate(ev.DTEND);
      if (!sd) return;
      let date = new Date(sd.y, sd.mo - 1, sd.d);
      if (sd.utc) date = new Date(date.getTime() + new Date().getTimezoneOffset() * -60000 * 0 + 8 * 3600000);
      const week = weekOf(date, ts);
      if (week < 1) return;
      const day = dowIndex(date) + 1;
      let span = 2;
      let startPeriod = 1;
      if (ed && periods) {
        const eh = ed.h * 60 + ed.mi, sh = sd.h * 60 + sd.mi;
        // 用时间反查节次
        let idx = periods.findIndex(p => {
          const [h, m] = p.start.split(':').map(Number);
          return Math.abs((h * 60 + m) - sh) <= 10;
        });
        if (idx >= 0) startPeriod = idx + 1;
        let endIdx = periods.findIndex(p => {
          const [h, m] = p.end.split(':').map(Number);
          return Math.abs((h * 60 + m) - eh) <= 10;
        });
        if (endIdx >= startPeriod - 1) span = endIdx - startPeriod + 2;
      }
      let weeks = [week];
      if (ev.RRULE) {
        const count = /COUNT=(\d+)/i.exec(ev.RRULE);
        const interval = /INTERVAL=(\d+)/i.exec(ev.RRULE);
        const n = count ? +count[1] : 1;
        const step = interval ? +interval[1] : 1;
        weeks = [];
        for (let k = 0; k < n; k++) weeks.push(week + k * step);
      }
      const desc = icsUnesc(ev.DESCRIPTION || '');
      const tm = /教师[:：]\s*([^\n]+)/.exec(desc);
      courses.push(normalizeCourse({
        name: icsUnesc(ev.SUMMARY || '导入课程'),
        room: icsUnesc(ev.LOCATION || ''),
        teacher: tm ? tm[1].trim() : '',
        day, start: startPeriod, span, weeks,
      }));
    });
    return courses;
  }

  /* ---------- 教务文本解析（正方/强智 课表单元格） ---------- */
  // 输入形如: "高等数学A(一)\n张三\n1-16周\n教1-201" 或 <br> 分隔
  function parseZFCell(text) {
    const parts = String(text)
      .replace(/<br\s*\/?>/gi, '\n')
      .replace(/&nbsp;/gi, ' ')
      .replace(/<[^>]+>/g, '')
      .split('\n').map(s => s.trim()).filter(Boolean);
    if (!parts.length) return null;
    let weeks = '', room = '', teacher = '', name = parts[0];
    parts.slice(1).forEach(p => {
      if (/周/.test(p) && /\d/.test(p)) weeks = p;
      else if (/^[\u4e00-\u9fa5A-Za-z0-9\-（）()楼栋教区室\s]+$/.test(p) && /[0-9]/.test(p) && !room) room = p;
      else if (!teacher) teacher = p;
      else if (!room) room = p;
    });
    return { name, teacher, weeks, room };
  }

  // 整段粘贴解析：以空行分隔课程块，每块 4 行 = 名称/教师/周次/地点
  function parsePaste(text) {
    const blocks = String(text).split(/\n\s*\n/).map(b => b.trim()).filter(Boolean);
    const out = [];
    blocks.forEach(b => {
      const lines = b.split('\n').map(s => s.trim()).filter(Boolean);
      if (!lines.length) return;
      const c = { name: lines[0] };
      lines.slice(1).forEach(l => {
        if (/周/.test(l) && /\d/.test(l)) c.weeks = l;
        else if (/^[^\s]+$/.test(l) && !c.teacher) c.teacher = l;
        else if (!c.room) c.room = l;
      });
      out.push(c);
    });
    return out;
  }

  /* ---------- 下一节课 ---------- */
  function nextClass(data, now) {
    now = now || new Date();
    const termStart = parseDate(data.meta.termStart);
    const curWeek = weekOf(now, termStart);
    for (let w = curWeek; w <= curWeek + 1; w++) {
      for (let d = 1; d <= 7; d++) {
        const date = dateOfWeekDay(termStart, w, d);
        const dayCourses = data.courses.filter(c => c.day === d && courseActiveInWeek(c, w))
          .sort((a, b) => a.start - b.start);
        for (const c of dayCourses) {
          const p = data.periods[c.start - 1];
          if (!p) continue;
          const [h, m] = p.start.split(':').map(Number);
          const st = new Date(date.getFullYear(), date.getMonth(), date.getDate(), h, m);
          if (st > now) return { course: c, start: st, week: w, date };
        }
      }
    }
    return null;
  }

  function todayList(data, now) {
    now = now || new Date();
    const termStart = parseDate(data.meta.termStart);
    const w = weekOf(now, termStart), d = dowIndex(now) + 1;
    return data.courses.filter(c => c.day === d && courseActiveInWeek(c, w)).sort((a, b) => a.start - b.start);
  }

  return {
    parseDate, fmtDate, addDays, dowIndex, mondayOf, weekOf, dateOfWeekDay,
    expandWeeks, weeksLabel, courseActiveInWeek, layoutDay,
    normalizeCourse, hashColor, uid, PALETTE,
    toICS, fromICS, parseZFCell, parsePaste, nextClass, todayList, runsOf,
  };
});
