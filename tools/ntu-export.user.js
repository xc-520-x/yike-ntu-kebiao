// ==UserScript==
// @name         南通大学课表导出 → 净课表
// @namespace    ntu-kebiao
// @version      1.0.0
// @description  在教务系统课表页面一键抓取课程，导出为净课表可导入的 JSON（也支持正方/强智通用表格）
// @author       lead
// @match        *://*.ntu.edu.cn/*
// @match        *://jwgl.ntu.edu.cn/*
// @match        *://ehall.ntu.edu.cn/*
// @grant        GM_setValue
// @grant        GM_getValue
// @run-at       document-idle
// ==/UserScript==

(function () {
  'use strict';

  const DEFAULT_PERIODS = [
    ['08:00', '08:45'], ['08:55', '09:40'], ['10:00', '10:45'], ['10:55', '11:40'],
    ['13:30', '14:15'], ['14:25', '15:10'], ['15:30', '16:15'], ['16:25', '17:10'],
    ['18:30', '19:15'], ['19:25', '20:10'], ['20:20', '21:05'], ['21:15', '22:00'],
  ].map(([start, end], i) => ({ i: i + 1, start, end }));

  const DAY_RE = /(星期|周)([一二三四五六日天])/;

  function toast(msg, ms) {
    const t = document.createElement('div');
    t.textContent = msg;
    Object.assign(t.style, {
      position: 'fixed', left: '50%', bottom: '92px', transform: 'translateX(-50%)',
      background: '#111827', color: '#fff', padding: '10px 16px', borderRadius: '999px',
      font: '14px/1.4 system-ui, sans-serif', zIndex: 2147483647, boxShadow: '0 8px 24px rgba(0,0,0,.3)',
    });
    document.body.appendChild(t);
    setTimeout(() => t.remove(), ms || 2600);
  }

  function pickTable() {
    const tables = [...document.querySelectorAll('table')].filter(t => {
      const txt = t.innerText || '';
      return DAY_RE.test(txt) && t.querySelectorAll('td').length >= 8;
    });
    tables.sort((a, b) => b.querySelectorAll('td').length - a.querySelectorAll('td').length);
    return tables[0] || null;
  }

  // 把 table 展开成二维网格，处理 rowspan/colspan
  function buildGrid(table) {
    const grid = [];
    const rows = [...table.rows];
    rows.forEach((row, r) => {
      grid[r] = grid[r] || [];
      let c = 0;
      [...row.cells].forEach(cell => {
        while (grid[r][c]) c++;
        const rs = Math.max(1, cell.rowSpan || 1);
        const cs = Math.max(1, cell.colSpan || 1);
        for (let i = 0; i < rs; i++) {
          grid[r + i] = grid[r + i] || [];
          for (let j = 0; j < cs; j++) grid[r + i][c + j] = { cell, r, c, rs, cs };
        }
        c += cs;
      });
    });
    return grid;
  }

  function dayOf(text) {
    const m = DAY_RE.exec(text || '');
    if (!m) return 0;
    const map = { 一: 1, 二: 2, 三: 3, 四: 4, 五: 5, 六: 6, 日: 7, 天: 7 };
    return map[m[2]] || 0;
  }

  function cellLines(cell) {
    const html = cell.innerHTML
      .replace(/<br\s*\/?>/gi, '\n')
      .replace(/<\/(div|p|li)>/gi, '\n')
      .replace(/<[^>]+>/g, '');
    const ta = document.createElement('textarea');
    ta.innerHTML = html;
    return ta.value.split('\n').map(s => s.replace(/\u00a0/g, ' ').trim()).filter(Boolean);
  }

  function parseCell(cell) {
    const lines = cellLines(cell);
    if (!lines.length) return [];
    // 正方：一格多门课用 ---- 分隔
    const blocks = [];
    let cur = [];
    lines.forEach(l => {
      if (/^[-—=]{3,}$/.test(l)) { if (cur.length) blocks.push(cur); cur = []; }
      else cur.push(l);
    });
    if (cur.length) blocks.push(cur);

    return blocks.map(lines2 => {
      // 第一行永远是课程名，其余行再分类，避免课名里含「实验/楼」被误判成地点
      const name = lines2[0] || '';
      let weeks = '', room = '';
      const others = [];
      const PLACE = /(楼|栋|馆|场|室|教\d|机房|体育馆|操场|[A-Za-z]?\d{3,4})/;
      lines2.slice(1).forEach(l => {
        if (!weeks && /\d/.test(l) && /周/.test(l)) { weeks = l; return; }
        if (!room && PLACE.test(l)) { room = l; return; }
        others.push(l);
      });
      return { name, teacher: others.join(' '), room, weeks };
    }).filter(c => c.name && !/^(节次|时间|上午|下午|晚上)$/.test(c.name));
  }

  function guessTermStart() {
    const body = document.body.innerText || '';
    const m = /第\s*(\d{1,2})\s*周/.exec(body);
    const today = new Date();
    const dow = (today.getDay() + 6) % 7;
    const week = m ? +m[1] : 1;
    const d = new Date(today.getFullYear(), today.getMonth(), today.getDate() - dow - (week - 1) * 7);
    return d;
  }
  const fmt = d => d.getFullYear() + '-' + String(d.getMonth() + 1).padStart(2, '0') + '-' + String(d.getDate()).padStart(2, '0');

  function extract() {
    const table = pickTable();
    if (!table) throw new Error('这页没找到课表表格，先打开「我的课表」页面');
    const grid = buildGrid(table);

    // 找表头行：包含「星期一」的那一行
    let headerRow = -1, dayCol = {};
    for (let r = 0; r < grid.length && headerRow < 0; r++) {
      const cols = {};
      (grid[r] || []).forEach((cellRef, c) => {
        if (!cellRef) return;
        const d = dayOf(cellRef.cell.innerText);
        if (d) cols[c] = d;
      });
      if (Object.keys(cols).length >= 5) { headerRow = r; dayCol = cols; }
    }
    if (headerRow < 0) throw new Error('没识别出星期表头');

    // 节次行：表头之后、第一个有课程内容的行
    const courses = [];
    const seen = new Set();
    for (let r = headerRow + 1; r < grid.length; r++) {
      (grid[r] || []).forEach((cellRef, c) => {
        if (!cellRef || !dayCol[c]) return;
        if (cellRef.r !== r) return; // 只处理单元格左上角
        const day = dayCol[c];
        const start = r - headerRow;
        parseCell(cellRef.cell).forEach(c => {
          const key = [c.name, day, start, cellRef.rs, c.weeks].join('|');
          if (seen.has(key)) return;
          seen.add(key);
          courses.push(Object.assign(c, { day, start, span: Math.min(6, Math.max(1, cellRef.rs)) }));
        });
      });
    }
    if (!courses.length) throw new Error('表格里没解析出课程');
    return courses;
  }

  function buildPayload() {
    const courses = extract();
    const start = guessTermStart();
    const payload = {
      app: 'ntu-kebiao',
      version: 1,
      meta: {
        school: '南通大学',
        campus: (typeof GM_getValue === 'function' ? GM_getValue('campus') : '') || '啬园校区',
        term: (document.title || '').replace(/\s*[-|].*$/, '') || '本学期',
        termStart: fmt(start),
        totalWeeks: 20,
      },
      periods: DEFAULT_PERIODS,
      courses,
    };
    const unparsed = courses.filter(c => !c.weeks).length;
    return { payload, unparsed };
  }

  function download(name, text) {
    const a = document.createElement('a');
    a.href = URL.createObjectURL(new Blob([text], { type: 'application/json' }));
    a.download = name;
    document.body.appendChild(a);
    a.click();
    setTimeout(() => { URL.revokeObjectURL(a.href); a.remove(); }, 800);
  }

  function run() {
    try {
      const { payload, unparsed } = buildPayload();
      const text = JSON.stringify(payload, null, 2);
      download('南通大学-课表-' + payload.meta.termStart + '.json', text);
      if (navigator.clipboard) navigator.clipboard.writeText(text).catch(() => {});
      toast('已导出 ' + payload.courses.length + ' 门课，JSON 已下载并复制' +
        (unparsed ? '（' + unparsed + ' 门没识别出周次，导入后手动补）' : ''), 4000);
      console.log('[净课表] 导出结果', payload);
    } catch (e) {
      toast('导出失败：' + e.message, 4000);
      console.error('[净课表]', e);
    }
  }

  function mount() {
    if (document.getElementById('ntu-kb-btn')) return;
    const btn = document.createElement('button');
    btn.id = 'ntu-kb-btn';
    btn.textContent = '导出到净课表';
    Object.assign(btn.style, {
      position: 'fixed', right: '18px', bottom: '24px', zIndex: 2147483646,
      padding: '10px 16px', borderRadius: '999px', border: '0', cursor: 'pointer',
      background: 'linear-gradient(135deg,#2563eb,#7c3aed)', color: '#fff',
      font: '600 14px/1 system-ui, sans-serif', boxShadow: '0 8px 22px rgba(37,99,235,.4)',
    });
    btn.onclick = run;
    document.body.appendChild(btn);
  }

  if (document.readyState === 'complete') setTimeout(mount, 800);
  else window.addEventListener('load', () => setTimeout(mount, 800));
  // 单页应用切页后按钮可能被清掉
  setInterval(mount, 3000);

  // 供自动化测试/控制台调用
  window.__NTU_EXPORT__ = { extract, buildPayload, pickTable, parseCell, buildGrid };
})();
