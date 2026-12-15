/* 净课表 · 交互层 */
(function () {
  'use strict';
  const K = window.KB;
  const P = window.NTU_PRESET;
  const STORE = 'ntu.kebiao.v1';
  const TIME_VERSION = 2; // 作息时间版本：2 = 南通大学官网冬/夏令时（5–9 月夏令）
  const DAY_NAMES = ['周一', '周二', '周三', '周四', '周五', '周六', '周日'];

  const state = {
    data: null,
    week: 1,
    today: new Date(),
    rowH: 62,
    fired: Object.create(null),
  };

  /* ───────── 存储 ───────── */
  function defaultData() {
    return {
      meta: Object.assign({}, P.meta),
      periods: P.periods.map(p => Object.assign({}, p)),
      courses: P.demoCourses.map(c => K.normalizeCourse(c)),
      settings: { theme: 'light', remindMin: 0, showOtherWeeks: false, seasonMode: 'auto', timeVersion: TIME_VERSION },
    };
  }
  function load() {
    let d = null;
    try { d = JSON.parse(localStorage.getItem(STORE) || 'null'); } catch (e) { d = null; }
    if (!d || !d.courses) d = defaultData();
    d.meta = Object.assign({}, P.meta, d.meta || {});
    d.settings = Object.assign({ theme: 'light', remindMin: 0, showOtherWeeks: false, seasonMode: 'auto', timeVersion: 1 }, d.settings || {});
    // 旧版本存的作息时间整体错位；按版本迁移到官网时间，保留课程和学期设置。
    if ((d.settings.timeVersion || 1) < TIME_VERSION || !Array.isArray(d.periods) || d.periods.length < 6) {
      d.periods = P.periodsFor(state.today.getMonth() + 1, d.settings.seasonMode || 'auto');
      d.settings.timeVersion = TIME_VERSION;
    }
    d.courses = (d.courses || []).map(c => K.normalizeCourse(c));
    state.data = d;
  }
  function save() {
    try { localStorage.setItem(STORE, JSON.stringify(state.data)); } catch (e) { toast('保存失败：' + e.message); }
  }

  /* ───────── 工具 ───────── */
  const $ = s => document.querySelector(s);
  const el = (tag, cls, html) => {
    const n = document.createElement(tag);
    if (cls) n.className = cls;
    if (html != null) n.innerHTML = html;
    return n;
  };
  let toastTimer = null;
  function toast(msg) {
    const t = $('#toast');
    t.textContent = msg;
    t.classList.add('show');
    clearTimeout(toastTimer);
    toastTimer = setTimeout(() => t.classList.remove('show'), 2200);
  }
  function md(d) { return (d.getMonth() + 1) + '/' + d.getDate(); }
  function hhmm(d) { return String(d.getHours()).padStart(2, '0') + ':' + String(d.getMinutes()).padStart(2, '0'); }

  /* ───────── 我的名字（首页问候后面那个小按钮） ───────── */
  // 存进 state.data.meta.studentName，跟课表一起走 localStorage，
  // 换机型/清数据也不影响（本来就没打算往上送）。
  const nameBtn = (function () {
    const b = document.getElementById('greetName');
    if (b) b.addEventListener('click', e => { e.stopPropagation(); openNameSheet(); });
    return b;
  })();

  function openNameSheet() {
    const cur = (state.data && state.data.meta.studentName) || '';
    const html = '<h3>我的名字</h3>'
      + '<div class="hint">只显示在这台手机的首页问候里，不上传、不同步。</div>'
      + '<div class="row" style="margin-top:14px"><label>名字</label>'
      + '<input id="nm-val" autocomplete="off" maxlength="12" value="' + esc(cur) + '" placeholder="例：小鱼"></div>'
      + '<div class="foot"><button class="btn ghost" id="nm-clear">清空</button>'
      + '<button class="btn primary" id="nm-ok" style="margin-left:auto">保存</button></div>';
    openSheet(html, (sheet, close) => {
      const inp = sheet.querySelector('#nm-val');
      const commit = v => {
        state.data.meta.studentName = (v || '').trim().slice(0, 12);
        save();
        renderHero();
        close();
        toast(state.data.meta.studentName ? '好了，' + state.data.meta.studentName : '名字已清空');
      };
      sheet.querySelector('#nm-ok').onclick = () => commit(inp.value);
      sheet.querySelector('#nm-clear').onclick = () => commit('');
      inp.onkeydown = e => { if (e.key === 'Enter') commit(inp.value); };
    });
  }
  function measureRow() {
    const v = getComputedStyle(document.documentElement).getPropertyValue('--row-h').trim();
    const n = parseFloat(v);
    if (n > 20) state.rowH = n;
  }

  /* ───────── 渲染：日期栏（仿参考图二：大号月份 + 星期 + 圆点） ───────── */
  function renderHead() {
    const head = $('#gridHead');
    head.innerHTML = '';
    const ts = K.parseDate(state.data.meta.termStart);
    const weekStart = K.dateOfWeekDay(ts, state.week, 1);
    const month = weekStart.getMonth() + 1;
    head.appendChild(el('div', 'date-month', '<b>' + month + '</b><small>月</small>'));
    const todayStr = K.fmtDate(state.today);
    const wd = ['一', '二', '三', '四', '五', '六', '日'];
    for (let d = 1; d <= 7; d++) {
      const date = K.dateOfWeekDay(ts, state.week, d);
      const isToday = K.fmtDate(date) === todayStr;
      const cell = el('div', 'dhead' + (isToday ? ' today' : ''),
        '<b>' + (isToday ? '今' : wd[d - 1]) + '</b>' + date.getDate() + '<i class="dot"></i>');
      if (state.data.settings.holidayMark !== false && window.NTU_HOLIDAYS) {
        const h = window.NTU_HOLIDAYS.lookup(date);
        if (h && (h.off ? true : state.data.settings.holidayWorkMark !== false)) {
          cell.classList.add(h.off ? 'is-holiday' : 'is-makeup');
          cell.title = h.name;
        }
      }
      head.appendChild(cell);
    }
  }

  function renderTimeCol() {
    const col = $('#timeCol');
    col.innerHTML = '';
    let prevGroup = '';
    state.data.periods.forEach((p, i) => {
      // 对照原包节次栏：节次号 + 开始 + 结束三行（res/89p.xml 节次栏 32dp 的排布）
      // 上午 / 中午 / 晚上：组首那一格多一行组名，并加一条分隔线
      const g = jwGroupOf(i + 1);
      const gLabel = g !== prevGroup ? jwGroupLabel(g) : '';
      prevGroup = g;
      col.appendChild(el('div', 'tcell' + (gLabel ? ' gstart' : ''),
        (gLabel ? '<em class="tg">' + gLabel + '</em>' : '')
        + '<b>' + (i + 1) + '</b><span>' + p.start + '</span><span>' + p.end + '</span>'));
    });
  }

  // 事件委托：84 个 slot 只在容器上挂 1 个监听，避免每次渲染反复绑定
  let lanesDelegated = false;
  function renderLanes() {
    const lanes = $('#lanes');
    if (!lanesDelegated) {
      lanes.addEventListener('click', e => {
        const s = e.target.closest('.slot');
        if (s) openCourse(null, +s.dataset.day, +s.dataset.start);
      });
      lanesDelegated = true;
    }
    const ts = termMonday();
    const todayStr = state._todayStr || K.fmtDate(state.today);
    const frag = document.createDocumentFragment();
    for (let d = 1; d <= 7; d++) {
      const date = K.dateOfWeekDay(ts, state.week, d);
      const lane = el('div', 'lane' + (K.fmtDate(date) === todayStr ? ' is-today' : ''));
      const inner = document.createDocumentFragment();
      for (let i = 0; i < state.data.periods.length; i++) {
        const slot = el('div', 'slot');
        slot.dataset.day = d;
        slot.dataset.start = i + 1;
        inner.appendChild(slot);
      }
      lane.appendChild(inner);
      frag.appendChild(lane);
    }
    lanes.replaceChildren(frag);
  }

  // 缓存开学周一与今天字符串：渲染链路里被多次调用，Date 解析是纯浪费
  let _termStart = '', _monday = null;
  function termMonday() {
    const v = state.data.meta.termStart;
    if (v !== _termStart || !_monday) { _monday = K.parseDate(v); _termStart = v; }
    return _monday;
  }

  let blocksDelegated = false, blockItems = [], conflictGroups = [];
  /**
   * 课程块底色：不透明实色。
   * 半透明（alpha<1）会让同格下面那块非本周课的字透出来，叠成一团看不清——这是老板点名回退的地方。
   */
  function solidFill(hex, alpha, dark) {
    const h = String(hex || '#888888').replace('#', '');
    const n = h.length === 3 ? h.split('').map(x => x + x).join('') : h;
    const p = i => { const v = parseInt(n.slice(i, i + 2), 16); return Number.isNaN(v) ? 136 : v; };
    const bg = dark ? [0x1a, 0x1e, 0x26] : [0xff, 0xff, 0xff];
    const mix = [p(0), p(2), p(4)].map((v, i) => Math.round(v * alpha + bg[i] * (1 - alpha)));
    return 'rgb(' + mix.join(',') + ')';
  }

  /**
   * 课程块上的字：原项目（x-ui-source-refined.png）实测 13 色块全是**深色字**——
   * 绿 #58E837、粉 #FF8080、蓝 #71A2FE 上都是 #202A42 一类的近黑。
   * 之前按亮度挑黑白，绿/紫/蓝块变成白字，跟原项目差一截，老板说「没改回原项目效果」就是这里。
   * 现在浅色主题统一深色字，暗色主题统一浅色字。
   */
  function textOn(hex, dark) {
    return dark ? '#eef2f7' : '#1d2430';
  }

  /** hex → rgba，用于把课程色压成淡彩底（参考图是淡底深字，不是实心色块） */
  function rgba(hex, a) {
    const h = String(hex || '#888888').replace('#', '');
    const n = h.length === 3 ? h.split('').map(x => x + x).join('') : h;
    const r = Number.isNaN(parseInt(n.slice(0, 2), 16)) ? 136 : parseInt(n.slice(0, 2), 16);
    const g = Number.isNaN(parseInt(n.slice(2, 4), 16)) ? 136 : parseInt(n.slice(2, 4), 16);
    const b = Number.isNaN(parseInt(n.slice(4, 6), 16)) ? 136 : parseInt(n.slice(4, 6), 16);
    return 'rgba(' + r + ',' + g + ',' + b + ',' + a + ')';
  }

  /** 课块里只显示房间号：校区在详情里，格内宽度不足时前缀只会挤掉课程名 */
  function shortRoom(room) {
    const raw = String(room || '').trim();
    if (!raw) return '';
    if (/未排地点|未指定地点/.test(raw)) return '地点待定';
    if (/机房由教师确认|机房待定/.test(raw)) return '机房待定';
    return raw.replace(/^(启秀|啬园|钟秀|通州|启东)校区\s*/, '').replace(/^启秀\s*/, '')
      .replace(/\s*\([A-Za-z]{1,2}\)\s*$/, '').trim() || raw;
  }

  function renderBlocks() {
    const box = $('#blocks');
    if (!blocksDelegated) {
      box.addEventListener('click', e => {
        const g = e.target.closest('.blk[data-gi]');
        if (g) { const list = conflictGroups[+g.dataset.gi]; if (list && list.length) openConflictChooser(list); return; }
        const b = e.target.closest('.blk[data-bi]');
        if (b) { const c = blockItems[+b.dataset.bi]; if (c) openDetail(c); }
      });
      blocksDelegated = true;
    }
    const frag = document.createDocumentFragment();
    blockItems = [];
    conflictGroups = [];
    const ROW = state.rowH;
    const showOther = state.data.settings.showOtherWeeks === true;
    const wk = state.week;
    for (let d = 1; d <= 7; d++) {
      // 先铺非本周（灰显），再铺本周，保证本周盖在上面
      if (showOther) {
        state.data.courses
          .filter(c => c.day === d && !K.courseActiveInWeek(c, wk) && c.weeks && c.weeks.length)
          .forEach(c => {
            const b = el('button', 'blk off' + (c.span <= 1 ? ' tiny' : ''));
            b.style.left = 'calc(' + ((d - 1) / 7 * 100) + '% + 1px)';
            b.style.width = 'calc(' + (1 / 7 * 100) + '% - 2px)';
            b.style.top = ((c.start - 1) * ROW + 3) + 'px';
            b.style.height = (c.span * ROW - 6) + 'px';
            b.innerHTML = '<div class="off-tag">非本周</div><div class="nm">' + esc(c.name) + '</div>'
              + (c.room ? '<div class="rm">' + esc(shortRoom(c.room)) + '</div>' : '');
            b.title = c.name + ' · ' + K.weeksLabel(c.weeks) + '（本周不上）';
            b.dataset.bi = blockItems.length;
            blockItems.push(c);
            frag.appendChild(b);
          });
      }
      const list = state.data.courses.filter(c => c.day === d && K.courseActiveInWeek(c, wk));
      const laid = K.layoutDay(list);
      const dark = document.documentElement.dataset.theme === 'dark';
      // 同格多课不并排：7 列下并排只剩 20px，字挤成一列。
      // 改成一格一块 + 角标「+N」，点开列全，保证课程名可读。
      const clash = new Map();
      laid.filter(c => c.cols > 1).forEach(c => {
        const k = c.start + ':' + c.span;
        if (!clash.has(k)) clash.set(k, []);
        clash.get(k).push(c);
      });
      laid.filter(c => c.cols === 1).forEach(c => {
        const left = ((d - 1) + c.col / c.cols) / 7 * 100;
        const width = (1 / c.cols) / 7 * 100;
        const b = el('button', 'blk' + (c.span <= 1 ? ' tiny' : '') + (c.span >= 2 ? ' tall' : ''));
        b.style.left = 'calc(' + left + '% + 1px)';
        b.style.width = 'calc(' + width + '% - 2px)';
        b.style.top = ((c.start - 1) * ROW + 3) + 'px';
        b.style.height = (c.span * ROW - 6) + 'px';
        b.style.background = solidFill(c.color, 1, dark);
        b.style.color = textOn(c.color, dark);
        b.innerHTML = '<div class="nm">' + esc(c.name) + '</div>' +
          (c.room ? '<div class="rm' + (shortRoom(c.room).length <= 4 ? ' plain' : '') + '">' + esc(shortRoom(c.room)) + '</div>' : '') +
          (c.teacher ? '<div class="tc">' + esc(c.teacher) + '</div>' : '');
        b.title = c.name + (c.teacher ? ' · ' + c.teacher : '') + (c.room ? ' · ' + c.room : '') +
          '\n' + K.weeksLabel(c.weeks);
        b.setAttribute('aria-label', c.name + ' @' + (c.room || '地点未填写'));
        b.dataset.bi = blockItems.length;
        blockItems.push(c);
        frag.appendChild(b);
      });
      clash.forEach(group => {
        const c = group[0];
        const b = el('button', 'blk clash' + (c.span <= 1 ? ' tiny' : '') + (c.span >= 2 ? ' tall' : ''));
        b.style.left = 'calc(' + ((d - 1) / 7 * 100) + '% + 1px)';
        b.style.width = 'calc(' + (1 / 7 * 100) + '% - 2px)';
        b.style.top = ((c.start - 1) * ROW + 3) + 'px';
        b.style.height = (c.span * ROW - 6) + 'px';
        b.style.background = solidFill(c.color, 1, dark);
        b.style.color = textOn(c.color, dark);
        b.innerHTML = '<div class="nm">' + esc(c.name) + '</div>' +
          (c.room ? '<div class="rm">' + esc(shortRoom(c.room)) + '</div>' : '') +
          '<div class="more">+' + (group.length - 1) + '</div>';
        b.title = group.map(x => x.name).join(' / ') + '\n同格 ' + group.length + ' 门，点开查看';
        b.setAttribute('aria-label', c.name + ' 等 ' + group.length + ' 门课');
        b.dataset.gi = conflictGroups.length;
        conflictGroups.push(group);
        frag.appendChild(b);
      });
    }
    // 时间线也放进同一片段，一次 replaceChildren 完成
    const curW = K.weekOf(state.today, termMonday());
    if (wk === curW && state.data.settings.showNowLine === true) {
      const y = nowY();
      if (y != null) { const ln = el('div', 'nowline'); ln.style.top = y + 'px'; frag.appendChild(ln); }
    }
    box.replaceChildren(frag);
    renderOtherWeeks(showOther);
  }

  function nowY() {
    const ps = state.data.periods;
    const toMin = s => { const [h, m] = s.split(':').map(Number); return h * 60 + m; };
    const cur = state.today.getHours() * 60 + state.today.getMinutes();
    for (let i = 0; i < ps.length; i++) {
      const a = toMin(ps[i].start), b = toMin(ps[i].end);
      if (cur >= a && cur <= b) return (i + (cur - a) / Math.max(1, b - a)) * state.rowH;
    }
    return null; // 课间、午休、晚上不上课时段不画线
  }

  function esc(s) {
    return String(s == null ? '' : s).replace(/[&<>"']/g, m => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[m]));
  }

  function renderLegend() {
    const lg = $('#legend');
    if (!lg) return;
    const total = state.data.courses.length;
    const inWeek = state.data.courses.filter(c => K.courseActiveInWeek(c, state.week)).length;
    const hours = state.data.courses.filter(c => K.courseActiveInWeek(c, state.week))
      .reduce((s, c) => s + c.span, 0);
    lg.textContent = '第 ' + state.week + ' 周 · ' + inWeek + ' 门课程 / ' + hours + ' 节 · 全学期 ' + total + ' 条 · 点击空白处加课';
  }

  function renderHero() {
    const ts = K.parseDate(state.data.meta.termStart);
    const curWeek = K.weekOf(state.today, ts);
    // 「我的」页改成设置页后旧节点不在了，这里必须判空：
    // 否则 renderAll → renderHero 在第一句就抛，后面的 #nextCard 全写不进 DOM。
    const tlab = $('#todayLabel');
    if (tlab) tlab.textContent = '第 ' + curWeek + ' 周 ' + DAY_NAMES[K.dowIndex(state.today)];

    // 首页问候与大卡片（仿参考图一）
    const hour = state.today.getHours();
    const greet = hour < 11 ? '早上好' : hour < 14 ? '中午好' : hour < 18 ? '下午好' : '晚上好';
    const greetEl = $('#greet');
    // 名字是独立节点：首帧先写成纯问候语，再插回名字按钮，
    // 这样 renderHero 被反复调用也只是换文字，不会把按钮 node 弄丢
    const nick = (state.data.meta.studentName || '').trim();
    if (greetEl) {
      greetEl.textContent = nick ? greet + '，' + nick : greet;
      if (nameBtn) greetEl.appendChild(nameBtn);
      if (nameBtn) {
        nameBtn.textContent = nick ? '改' : '＋ 我的名字';
        nameBtn.classList.toggle('set', !nick);
      }
    }
    const homeDate = $('#homeDate');
    if (homeDate) homeDate.textContent = '第 ' + curWeek + ' 周 · ' + DAY_NAMES[K.dowIndex(state.today)] + ' · ' + (state.today.getMonth() + 1) + '月' + state.today.getDate() + '日';

    const nx = K.nextClass(state.data, state.today);
    const nextCard = $('#nextCard');
    if (nextCard) {
      if (!nx) {
        nextCard.innerHTML = '<div class="nc-top"><span>下一节课</span></div><div class="nc-name">暂时没有课</div><div class="nc-meta">接下来两天没有安排，去休息一下</div>';
      } else {
        const p1 = state.data.periods[nx.course.start - 1] || { start: '', end: '' };
        const p2 = state.data.periods[nx.course.start + nx.course.span - 2] || p1;
        const when = p1.start ? p1.start + '–' + p2.end : '第 ' + nx.course.start + '–' + (nx.course.start + nx.course.span - 1) + ' 节';
        nextCard.innerHTML = '<div class="nc-top"><span>下一节课 · ' + esc(when) + ' 开始</span><span class="nc-go" data-view="schedule">完整课表 ›</span></div>'
          + '<div class="nc-name">' + esc(nx.course.name) + '</div>'
          + '<div class="nc-meta">' + esc(when) + ' · ' + esc(nx.course.room || '地点未填写') + '</div>';
      }
    }
    // 旧「我的」页那张复刻卡随设置页一起删了，这里不能再假设 #nextBody 存在。
    // 首页真正显示的是上面那个 #nextCard，这段只管「我的」页曾经那一块。
    const body = $('#nextBody');
    if (body) {
      if (!nx) {
        body.innerHTML = '<span class="empty">接下来两天没有课，去休息一下</span>';
      } else {
        const mins = Math.round((nx.start - state.today) / 60000);
        const cd = mins >= 1440 ? Math.floor(mins / 1440) + ' 天后' :
          mins >= 60 ? Math.floor(mins / 60) + ' 小时 ' + (mins % 60) + ' 分' : mins + ' 分钟';
        const p = state.data.periods[nx.course.start - 1] || { start: '', end: '' };
        body.innerHTML =
          '<div class="next-main"><span class="next-name">' + esc(nx.course.name) + '</span>' +
          '<span class="pill">' + cd + '后</span></div>' +
          '<div class="next-meta"><span>' + DAY_NAMES[nx.course.day - 1] + ' 第 ' + nx.course.start + '-' +
        (nx.course.start + nx.course.span - 1) + ' 节 ' + p.start + '-' +
        (state.data.periods[nx.course.start + nx.course.span - 2] || p).end + '</span>' +
        (nx.course.room ? '<span>' + esc(nx.course.room) + '</span>' : '') +
        (nx.course.teacher ? '<span>' + esc(nx.course.teacher) + '</span>' : '') + '</div>';
      }
    }

    const ul = $('#todayList');
    if (!ul) return;
    ul.innerHTML = '';
    const list = K.todayList(state.data, state.today);
    if (!list.length) {
      ul.innerHTML = '<li><span class="t">—</span><span class="n empty">今天没课</span><span class="r"></span></li>';
    }
    list.forEach(c => {
      const p = state.data.periods[c.start - 1] || { start: '' };
      const li = el('li');
      li.innerHTML = '<span class="t">' + p.start + '</span><span class="n">' + esc(c.name) +
        '</span><span class="r">' + esc(c.room || '') + '</span>';
      li.addEventListener('click', () => openCourse(c));
      ul.appendChild(li);
    });
  }

  function renderAll() {
    state._todayStr = K.fmtDate(state.today);
    measureRow();
    renderHead();
    renderTimeCol();
    renderLanes();
    renderBlocks();
    renderLegend();
    renderHero();
    renderAssets();
    renderCourseList();
    renderMore();
    renderWeekStrip();
    const st = $('#schoolTitle');
    if (st) st.textContent = state.data.meta.school;
    const sub = $('#subTitle');
    if (sub) sub.textContent = state.data.meta.term;
    if ($('#weekPick')) $('#weekPick').textContent = '第 ' + state.week + ' 周';
    if ($('#termText')) $('#termText').textContent = state.data.meta.term || '';
  }
  function weekTag() {
    const cur = K.weekOf(state.today, K.parseDate(state.data.meta.termStart));
    return state.week === cur ? '本周' : (state.week < cur ? '已过' : '未到');
  }

  /* ───────── 抽屉 ───────── */
  function openSheet(html, onMount) {
    const host = $('#sheetHost');
    host.innerHTML = '';
    const mask = el('div', 'sheet-mask');
    const sheet = el('div', 'sheet', html);
    sheet.setAttribute('role', 'dialog');
    sheet.setAttribute('aria-modal', 'true');
    sheet.setAttribute('aria-label', '课表操作');
    mask.appendChild(sheet);
    mask.addEventListener('click', e => { if (e.target === mask) closeSheet(); });
    host.appendChild(mask);
    if (onMount) onMount(sheet, closeSheet);
    const first = sheet.querySelector('input:not([type=search]),textarea,select');
    if (first) setTimeout(() => first.focus(), 30);
    return sheet;
  }
  function closeSheet() { $('#sheetHost').innerHTML = ''; }
  document.addEventListener('keydown', e => {
    if (e.key === 'Escape') closeSheet();
    if (e.target.matches('input,textarea,select')) return;
    if (e.key === 'ArrowLeft') goWeek(-1);
    if (e.key === 'ArrowRight') goWeek(1);
    if (e.key.toLowerCase() === 'n') { e.preventDefault(); openCourse(null); }
  });

  /* ───────── 课程编辑 ───────── */
  function openCourse(course, day, start) {
    const isNew = !course;
    const c = course ? Object.assign({}, course) : {
      name: '', teacher: '', room: '', note: '',
      day: day || (K.dowIndex(state.today) + 1),
      start: start || 1, span: 2,
      weeks: K.expandWeeks('1-' + (state.data.meta.totalWeeks || 20), 30),
    };
    const swatches = K.PALETTE.map(col =>
      '<button type="button" class="sw" data-color="' + col + '" style="width:26px;height:26px;border-radius:8px;border:2px solid ' +
      (c.color === col ? 'var(--text)' : 'transparent') + ';background:' + col + '"></button>').join('');
    const html =
      '<h3>' + (isNew ? '添加课程' : '编辑课程') + '</h3>' +
      '<div class="row"><label>课程名</label><input type="text" id="f-name" value="' + esc(c.name) + '" placeholder="如 高等数学A(一)"></div>' +
      '<div class="grid2">' +
      '<div class="row"><label>教师</label><input type="text" id="f-teacher" value="' + esc(c.teacher) + '"></div>' +
      '<div class="row"><label>地点</label><input type="text" id="f-room" value="' + esc(c.room) + '"></div>' +
      '</div>' +
      '<div class="grid3">' +
      '<div class="row"><label>星期</label><select id="f-day">' +
      DAY_NAMES.map((n, i) => '<option value="' + (i + 1) + '"' + (c.day === i + 1 ? ' selected' : '') + '>' + n + '</option>').join('') +
      '</select></div>' +
      '<div class="row"><label>开始节次</label><input type="number" id="f-start" min="1" max="' + state.data.periods.length + '" value="' + c.start + '"></div>' +
      '<div class="row"><label>连上几节</label><input type="number" id="f-span" min="1" max="6" value="' + c.span + '"></div>' +
      '</div>' +
      '<div class="row"><label>周次（支持 1-16 / 1-16单 / 1-16双 / 3,5,7）</label><input type="text" id="f-weeks" value="' + esc(K.weeksLabel(c.weeks).replace(/周$/, '')) + '"></div>' +
      '<div class="row"><label>备注</label><input type="text" id="f-note" value="' + esc(c.note) + '" placeholder="考试周次、作业要求…"></div>' +
      '<div class="row"><label>颜色</label><div class="seg" id="f-colors">' + swatches + '</div></div>' +
      '<div class="foot">' +
      (isNew ? '' : '<button class="btn danger" id="f-del">删除</button>') +
      '<button class="btn ghost" id="f-cancel">取消</button>' +
      '<button class="btn primary" id="f-save" style="margin-left:auto">保存</button>' +
      '</div>';

    openSheet(html, (sheet, close) => {
      let color = c.color || K.hashColor(c.name);
      sheet.querySelectorAll('.sw').forEach(sw => sw.addEventListener('click', () => {
        color = sw.dataset.color;
        sheet.querySelectorAll('.sw').forEach(x => x.style.borderColor = 'transparent');
        sw.style.borderColor = 'var(--text)';
      }));
      sheet.querySelector('#f-cancel').onclick = close;
      const del = sheet.querySelector('#f-del');
      if (del) del.onclick = () => {
        if (!confirm('删除「' + c.name + '」？')) return;
        state.data.courses = state.data.courses.filter(x => x.id !== c.id);
        save(); renderAll(); close(); toast('已删除');
      };
      sheet.querySelector('#f-save').onclick = () => {
        const name = sheet.querySelector('#f-name').value.trim();
        if (!name) { toast('课程名不能为空'); return; }
        const patch = {
          name,
          teacher: sheet.querySelector('#f-teacher').value.trim(),
          room: sheet.querySelector('#f-room').value.trim(),
          note: sheet.querySelector('#f-note').value.trim(),
          day: +sheet.querySelector('#f-day').value,
          start: +sheet.querySelector('#f-start').value,
          span: +sheet.querySelector('#f-span').value,
          weeks: K.expandWeeks(sheet.querySelector('#f-weeks').value || ('1-' + state.data.meta.totalWeeks), 30),
          color,
        };
        if (patch.span > state.data.periods.length - patch.start + 1) patch.span = state.data.periods.length - patch.start + 1;
        if (!patch.weeks.length) { toast('周次没看懂，用 1-16 这种写法'); return; }
        if (isNew) state.data.courses.push(K.normalizeCourse(patch));
        else Object.assign(state.data.courses.find(x => x.id === c.id) || {}, K.normalizeCourse(Object.assign({ id: c.id }, patch)));
        save(); renderAll(); close(); toast(isNew ? '已添加' : '已保存');
      };
    });
  }

  /* ───────── 周次选择 ───────── */
  function openWeekPicker() {
    const n = state.data.meta.totalWeeks || 20;
    const cur = K.weekOf(state.today, K.parseDate(state.data.meta.termStart));
    let html = '<h3>跳到第几周</h3><div class="seg" id="wk">';
    for (let i = 1; i <= n; i++) {
      html += '<button data-w="' + i + '" class="' + (i === state.week ? 'on' : '') + '">' + i +
        (i === cur ? '·今' : '') + '</button>';
    }
    html += '</div>';
    openSheet(html, (sheet, close) => {
      sheet.querySelectorAll('#wk button').forEach(b => b.onclick = () => {
        state.week = +b.dataset.w; renderAll(); close();
      });
    });
  }

  /* ───────── 设置 ───────── */
  function openSettings() {
    const m = state.data.meta, s = state.data.settings;
    const bell = state.data.periods.map((p, i) =>
      '<tr><td>' + (i + 1) + '</td><td><input type="time" data-i="' + i + '" data-k="start" value="' + p.start + '"></td>' +
      '<td><input type="time" data-i="' + i + '" data-k="end" value="' + p.end + '"></td></tr>').join('');
    const html =
      '<h3>设置</h3>' +
      '<div class="row"><label>学校</label><input type="text" id="s-school" value="' + esc(m.school) + '"></div>' +
      '<div class="grid2">' +
      '<div class="row"><label>校区</label><input type="text" id="s-campus" value="' + esc(m.campus) + '"></div>' +
      '<div class="row"><label>学期名</label><input type="text" id="s-term" value="' + esc(m.term) + '"></div>' +
      '</div>' +
      '<div class="grid2">' +
      '<div class="row"><label>开学第一周（周一）</label><input type="date" id="s-start" value="' + m.termStart + '"></div>' +
      '<div class="row"><label>学期总周数</label><input type="number" id="s-weeks" min="1" max="30" value="' + m.totalWeeks + '"></div>' +
      '</div>' +
      '<div class="row"><label>上课提醒</label><select id="s-remind">' +
      [0, 5, 10, 15, 20, 30].map(v => '<option value="' + v + '"' + (s.remindMin === v ? ' selected' : '') + '>' +
        (v ? '提前 ' + v + ' 分钟' : '关闭') + '</option>').join('') + '</select>' +
      '<div class="hint">提醒依赖浏览器通知，页面关掉就不响；装成 App（添加到主屏幕）后可长期驻留。</div></div>' +
      '<div class="row"><label>非本周课程</label><select id="s-other">' +
      '<option value="1"' + (s.showOtherWeeks === true ? ' selected' : '') + '>在课表里灰显</option>' +
      '<option value="0"' + (s.showOtherWeeks !== true ? ' selected' : '') + '>隐藏</option></select></div>' +
      '<div class="grid2">' +
      '<div class="row"><label>作息季节</label><select id="s-season">' +
      [['auto', '按月份自动'], ['winter', '冬令时 10–4月'], ['summer', '夏令时 5–9月']].map(([v, t]) =>
        '<option value="' + v + '"' + ((s.seasonMode || 'auto') === v ? ' selected' : '') + '>' + t + '</option>').join('') +
      '</select></div>' +
      '<div class="row"><label>当前时间线</label><select id="s-nowline">' +
      '<option value="0"' + (s.showNowLine !== true ? ' selected' : '') + '>不显示</option>' +
      '<option value="1"' + (s.showNowLine === true ? ' selected' : '') + '>上课时段显示</option></select></div>' +
      '</div>' +
      '<div class="row"><label>节假日标注</label><select id="s-holiday">' +
      '<option value="1"' + (s.holidayMark !== false ? ' selected' : '') + '>显示 休 / 班（2026）</option>' +
      '<option value="0"' + (s.holidayMark === false ? ' selected' : '') + '>不显示</option></select></div>' +
      '<div class="row"><label>作息时间（南通大学 · 可改）</label>' +
      '<table class="bell"><thead><tr><th>节</th><th>开始</th><th>结束</th></tr></thead><tbody>' + bell + '</tbody></table>' +
      '</div>' +
      '<div class="foot"><button class="btn danger" id="s-reset">恢复演示课表</button>' +
      '<button class="btn ghost" id="s-clear">清空课表</button>' +
      '<button class="btn primary" id="s-save" style="margin-left:auto">保存</button></div>';

    openSheet(html, (sheet, close) => {
      sheet.querySelector('#s-save').onclick = () => {
        m.school = sheet.querySelector('#s-school').value.trim() || '我的大学';
        m.campus = sheet.querySelector('#s-campus').value.trim();
        m.term = sheet.querySelector('#s-term').value.trim();
        m.termStart = sheet.querySelector('#s-start').value || m.termStart;
        m.totalWeeks = Math.max(1, Math.min(30, +sheet.querySelector('#s-weeks').value || 20));
        s.remindMin = +sheet.querySelector('#s-remind').value;
        s.showOtherWeeks = sheet.querySelector('#s-other').value === '1';
        s.showNowLine = sheet.querySelector('#s-nowline').value === '1';
        s.holidayMark = sheet.querySelector('#s-holiday').value === '1';
        const season = sheet.querySelector('#s-season').value;
        const seasonChanged = season !== (s.seasonMode || 'auto');
        s.seasonMode = season;
        if (seasonChanged) state.data.periods = P.periodsFor(state.today.getMonth() + 1, season);
        sheet.querySelectorAll('table.bell input').forEach(inp => {
          const p = state.data.periods[+inp.dataset.i];
          if (p && inp.value) p[inp.dataset.k] = inp.value;
        });
        if (s.remindMin > 0 && 'Notification' in window && Notification.permission === 'default') {
          Notification.requestPermission();
        }
        save(); renderAll(); close(); toast('设置已保存');
      };
      sheet.querySelector('#s-clear').onclick = () => {
        if (!confirm('清空全部课程？此操作不可撤销。')) return;
        state.data.courses = []; save(); renderAll(); close(); toast('已清空，可以导入了');
      };
      sheet.querySelector('#s-reset').onclick = () => {
        if (!confirm('用演示课表覆盖当前数据？')) return;
        state.data = defaultData(); save(); renderAll(); close(); toast('已恢复演示课表');
      };
    });
  }

  /* ───────── 导入 ───────── */
  // 带 service 的入口登录后能直接换到教务会话；若某些转发环节把 %3A%2F%2F 转义坏掉，用短链接兜底。
  const NTU_CAS_BASE = 'https://authserver.ntu.edu.cn/authserver/login';
  const NTU_CAS_SERVICE = 'https://tdjw.ntu.edu.cn/sso/jziotlogin';
  const NTU_CAS = NTU_CAS_BASE + '?service=' + encodeURIComponent(NTU_CAS_SERVICE);
  const NTU_CAS_SHORT = NTU_CAS_BASE;

  // 加号菜单：教务导入 / 手工添加
  function openAddMenu() {
    const native = window.NTU && typeof window.NTU.openImport === 'function';
    const html = '<h3>添加课程</h3>' +
      '<div class="row"><button class="btn primary" id="add-jw" style="width:100%">⇩ 从教务系统导入</button>' +
      '<div class="hint">' + (native ? '在应用内登录学校教务，自动读取整学期课表。' : '浏览器版会打开学校登录页；登录后用文件或粘贴导入。') + '</div></div>' +
      '<div class="row"><button class="btn" id="add-manual" style="width:100%">＋ 手工添加一节课</button></div>' +
      '<div class="foot"><button class="btn ghost" id="add-cancel" style="margin-left:auto">取消</button></div>';
    openSheet(html, (sheet, close) => {
      sheet.querySelector('#add-jw').onclick = () => { close(); triggerImport(); };
      sheet.querySelector('#add-manual').onclick = () => { close(); openCourse(null); };
      sheet.querySelector('#add-cancel').onclick = close;
    });
  }

  // 教务导入总入口：Android 走原生壳，浏览器打开学校登录页 + 提供文件/粘贴导入
  function triggerImport() {
    if (window.NTU && typeof window.NTU.openImport === 'function') {
      window.NTU.openImport();
      return;
    }
    window.open(NTU_CAS, '_blank', 'noopener');
    openImport();
    toast('已打开学校登录页；登录后可用文件或粘贴导入');
  }
  function openImport() {
    const native = window.NTU && typeof window.NTU.openImport === 'function';
    const html =
      '<h3>导入课表</h3>' +
      (native ? '' :
        '<div class="row"><label>在浏览器里：先登录学校教务</label>' +
        '<a class="btn primary" style="display:block;text-align:center;text-decoration:none" id="i-cas" href="' + NTU_CAS + '" target="_blank" rel="noopener">打开南通大学登录页 ↗</a>' +
        '<div class="hint">如果提示「找不到网页」，说明链接里的 service 参数被转发软件转义坏了，改用<a id="i-cas-short" href="' + NTU_CAS_SHORT + '" target="_blank" rel="noopener">短链接登录</a>即可。登录后进入课表页，用 tools/ntu-export.user.js 导出 JSON，再回到这里导入。手机装 App 版可直接在应用内登录抓取。</div></div>') +
      '<div class="row"><label>方式一：选文件（.json / .ics / .txt）</label>' +
      '<input type="file" id="i-file" accept=".json,.ics,.txt,application/json,text/calendar,text/plain"></div>' +
      '<div class="row"><label>方式二：粘贴内容（教务系统复制的课表 / JSON / ICS 都行）</label>' +
      '<textarea id="i-text" placeholder="例如：&#10;高等数学A(一)&#10;张建国&#10;1-16周&#10;教1-201&#10;&#10;大学英语(三)&#10;李敏&#10;1-16周&#10;文科楼302"></textarea>' +
      '<div class="hint">粘贴纯文本时，用空行分隔每门课，块内依次写：课程名 / 教师 / 周次 / 地点。若来自教务系统网页，建议用 tools/ntu-export.user.js 一键导出 JSON，字段更全。</div></div>' +
      '<div class="row"><label>导入方式</label><select id="i-mode">' +
      '<option value="append">追加到现有课表</option><option value="replace">覆盖现有课表</option></select></div>' +
      '<div class="foot"><button class="btn ghost" id="i-cancel">取消</button>' +
      '<button class="btn primary" id="i-go" style="margin-left:auto">识别并导入</button></div>';

    openSheet(html, (sheet, close) => {
      sheet.querySelector('#i-cancel').onclick = close;
      sheet.querySelector('#i-file').onchange = async e => {
        const f = e.target.files[0];
        if (!f) return;
        sheet.querySelector('#i-text').value = await f.text();
        toast('已读取 ' + f.name);
      };
      sheet.querySelector('#i-go').onclick = () => {
        const text = sheet.querySelector('#i-text').value.trim();
        if (!text) { toast('先选文件或粘贴内容'); return; }
        const mode = sheet.querySelector('#i-mode').value;
        previewImport(text, mode);
      };
    });
  }

  function importText(text, mode) {
    const trimmed = text.trim();
    let courses = [];
    let meta = null;
    try {
      if (trimmed[0] === '{' || trimmed[0] === '[') {
        const j = JSON.parse(trimmed);
        if (Array.isArray(j)) courses = j;
        else if (Array.isArray(j.courses)) { courses = j.courses; meta = j.meta || null; }
        else return { ok: false, msg: 'JSON 里没有 courses 数组' };
      } else if (/BEGIN:VCALENDAR/i.test(trimmed)) {
        courses = K.fromICS(trimmed, state.data.meta.termStart, state.data.periods);
      } else {
        courses = K.parsePaste(trimmed).map(c => Object.assign({ day: K.dowIndex(state.today) + 1, start: 1, span: 2 }, c));
      }
    } catch (e) {
      return { ok: false, msg: '解析失败：' + e.message };
    }
    const valid = courses.filter(c => c && c.name).map(c => K.normalizeCourse(c));
    if (!valid.length) return { ok: false, msg: '没解析出课程，检查一下格式' };
    if (meta) {
      state.data.meta = Object.assign({}, state.data.meta, meta);
      if (Array.isArray(meta.periods)) state.data.periods = meta.periods;
    }
    if (mode === 'replace') state.data.courses = valid;
    else {
      const sig = c => [c.name, c.room, c.teacher, c.day, c.start, c.span, c.weeks.join('-')].join('|');
      const seen = new Set(state.data.courses.map(sig));
      valid.forEach(c => { if (!seen.has(sig(c))) { state.data.courses.push(c); seen.add(sig(c)); } });
    }
    return { ok: true, count: valid.length, skipped: courses.length - valid.length };
  }

  /* ───────── 导出 ───────── */
  function openExport() {
    const html =
      '<h3>导出</h3>' +
      '<div class="row"><button class="btn" id="e-json" style="width:100%">导出 JSON（备份 / 换设备迁移）</button></div>' +
      '<div class="row"><button class="btn" id="e-ics" style="width:100%">导出 ICS（导入手机日历 / 系统日历）</button></div>' +
      '<div class="row"><button class="btn" id="e-png" style="width:100%">导出课表图片（发班级群）</button></div>' +
      '<div class="row"><button class="btn" id="e-copy" style="width:100%">复制课表文本到剪贴板</button></div>' +
      '<div class="hint">ICS 是通用日历格式：iPhone 日历、Outlook、Google 日历、华为/小米日历都能直接订阅或导入。</div>' +
      '<div class="foot"><button class="btn ghost" id="e-cancel">关闭</button></div>';
    openSheet(html, (sheet, close) => {
      sheet.querySelector('#e-cancel').onclick = close;
      sheet.querySelector('#e-json').onclick = () => {
        download((state.data.meta.school || '课表') + '-课表.json', JSON.stringify(state.data, null, 2), 'application/json');
        toast('JSON 已导出');
      };
      sheet.querySelector('#e-ics').onclick = () => {
        download((state.data.meta.school || '课表') + '-课表.ics', K.toICS(state.data), 'text/calendar;charset=utf-8');
        toast('ICS 已导出');
      };
      sheet.querySelector('#e-png').onclick = () => { exportPNG(); toast('图片已生成'); };
      sheet.querySelector('#e-copy').onclick = async () => {
        const txt = state.data.courses.map(c =>
          c.name + ' ' + DAY_NAMES[c.day - 1] + ' 第' + c.start + '-' + (c.start + c.span - 1) + '节 ' +
          (c.room || '') + ' ' + K.weeksLabel(c.weeks)).join('\n');
        try { await navigator.clipboard.writeText(txt); toast('已复制'); }
        catch (e) {
          const ta = el('textarea'); ta.value = txt; document.body.appendChild(ta); ta.select();
          document.execCommand('copy'); ta.remove(); toast('已复制');
        }
      };
    });
  }

  function download(name, content, mime) {
    const blob = new Blob([content], { type: mime || 'application/octet-stream' });
    const a = document.createElement('a');
    a.href = URL.createObjectURL(blob);
    a.download = name;
    document.body.appendChild(a); a.click();
    setTimeout(() => { URL.revokeObjectURL(a.href); a.remove(); }, 800);
  }

  function exportPNG() {
    const W = 1240, HEAD = 150, ROW = 92, TIME_W = 78;
    const periods = state.data.periods;
    const H = HEAD + 56 + periods.length * ROW + 40;
    const cv = document.createElement('canvas');
    const dpr = 2;
    cv.width = W * dpr; cv.height = H * dpr;
    const g = cv.getContext('2d');
    g.scale(dpr, dpr);
    const dark = document.documentElement.dataset.theme === 'dark';
    const bg = dark ? '#0e1116' : '#f4f6f9';
    const card = dark ? '#161b22' : '#ffffff';
    const text = dark ? '#e8ecf2' : '#171b21';
    const muted = dark ? '#93a1b1' : '#6b7280';
    const line = dark ? '#242b35' : '#e5e8ee';
    g.fillStyle = bg; g.fillRect(0, 0, W, H);

    // 标题
    g.fillStyle = text; g.font = '700 34px system-ui, "PingFang SC", "Microsoft YaHei"';
    g.fillText(state.data.meta.school + ' · 第 ' + state.week + ' 周', 40, 64);
    g.fillStyle = muted; g.font = '400 20px system-ui, "PingFang SC"';
    g.fillText(state.data.meta.term, 40, 98);
    const ts = K.parseDate(state.data.meta.termStart);
    const d1 = K.dateOfWeekDay(ts, state.week, 1), d7 = K.dateOfWeekDay(ts, state.week, 7);
    g.fillText(K.fmtDate(d1) + ' ~ ' + K.fmtDate(d7), 40, 126);

    // 表头
    const top = HEAD, colW = (W - 40 - TIME_W) / 7;
    g.fillStyle = card; g.fillRect(20, top, W - 40, H - top - 20);
    g.fillStyle = muted; g.font = '600 17px system-ui, "PingFang SC"';
    for (let d = 1; d <= 7; d++) {
      const x = 20 + TIME_W + (d - 1) * colW + colW / 2;
      g.textAlign = 'center';
      g.fillStyle = text; g.font = '600 19px system-ui, "PingFang SC"';
      g.fillText(DAY_NAMES[d - 1], x, top + 28);
      g.fillStyle = muted; g.font = '400 15px system-ui';
      g.fillText(md(K.dateOfWeekDay(ts, state.week, d)), x, top + 48);
    }
    g.textAlign = 'left';

    // 网格
    g.strokeStyle = line; g.lineWidth = 1;
    for (let i = 0; i <= periods.length; i++) {
      const y = top + 60 + i * ROW;
      g.beginPath(); g.moveTo(20 + TIME_W, y); g.lineTo(W - 20, y); g.stroke();
    }
    for (let d = 0; d <= 7; d++) {
      const x = 20 + TIME_W + d * colW;
      g.beginPath(); g.moveTo(x, top + 60); g.lineTo(x, top + 60 + periods.length * ROW); g.stroke();
    }
    // 节次
    g.textAlign = 'center';
    periods.forEach((p, i) => {
      const y = top + 60 + i * ROW;
      g.fillStyle = text; g.font = '600 16px system-ui';
      g.fillText(String(i + 1), 20 + TIME_W / 2, y + ROW / 2 - 4);
      g.fillStyle = muted; g.font = '400 12px system-ui';
      g.fillText(p.start, 20 + TIME_W / 2, y + ROW / 2 + 14);
    });
    g.textAlign = 'left';

    // 课程块
    for (let d = 1; d <= 7; d++) {
      const list = state.data.courses.filter(c => c.day === d && K.courseActiveInWeek(c, state.week));
      K.layoutDay(list).forEach(c => {
        const x = 20 + TIME_W + (d - 1) * colW + (c.col / c.cols) * colW + 4;
        const w = colW / c.cols - 8;
        const y = top + 60 + (c.start - 1) * ROW + 4;
        const h = c.span * ROW - 8;
        g.fillStyle = c.color;
        roundRect(g, x, y, w, h, 10); g.fill();
        g.fillStyle = '#fff';
        g.font = '600 16px system-ui, "PingFang SC"';
        wrapText(g, c.name, x + 10, y + 24, w - 20, 20);
        g.font = '400 13px system-ui, "PingFang SC"';
        g.globalAlpha = .9;
        if (c.room) wrapText(g, c.room, x + 10, y + 46, w - 20, 17);
        if (c.teacher) wrapText(g, c.teacher, x + 10, y + (c.room ? 64 : 46), w - 20, 17);
        g.globalAlpha = 1;
      });
    }

    g.fillStyle = muted; g.font = '400 14px system-ui';
    g.fillText('医刻 · 无广告 · 数据只存在本机', 40, H - 30);

    cv.toBlob(b => {
      const a = document.createElement('a');
      a.href = URL.createObjectURL(b);
      a.download = (state.data.meta.school || '课表') + '-第' + state.week + '周.png';
      document.body.appendChild(a); a.click();
      setTimeout(() => { URL.revokeObjectURL(a.href); a.remove(); }, 800);
    }, 'image/png');
  }
  function roundRect(g, x, y, w, h, r) {
    g.beginPath();
    g.moveTo(x + r, y);
    g.arcTo(x + w, y, x + w, y + h, r);
    g.arcTo(x + w, y + h, x, y + h, r);
    g.arcTo(x, y + h, x, y, r);
    g.arcTo(x, y, x + w, y, r);
    g.closePath();
  }
  function wrapText(g, s, x, y, maxW, lh) {
    let line = '';
    for (const ch of String(s)) {
      if (g.measureText(line + ch).width > maxW && line) { g.fillText(line, x, y); line = ch; y += lh; }
      else line += ch;
    }
    if (line) g.fillText(line, x, y);
  }

  /* ───────── 周切换 ───────── */
  function goWeek(delta) {
    const n = state.data.meta.totalWeeks || 20;
    const next = Math.min(n, Math.max(1, state.week + delta));
    if (next === state.week) return;
    state.week = next;
    renderAll();
  }
  // 左右滑动切周：绑在课表卡片上，避开周次条自身的横向滚动
  function installSwipe() {
    const area = $('.timetable');
    if (!area) return;
    let sx = 0, sy = 0, active = false;
    const THRESHOLD = 45;
    area.addEventListener('touchstart', e => {
      if (e.touches.length !== 1) { active = false; return; }
      sx = e.touches[0].clientX; sy = e.touches[0].clientY; active = true;
    }, { passive: true });
    area.addEventListener('touchend', e => {
      if (!active || !e.changedTouches.length) return;
      active = false;
      const dx = e.changedTouches[0].clientX - sx;
      const dy = e.changedTouches[0].clientY - sy;
      if (Math.abs(dx) >= THRESHOLD && Math.abs(dx) > Math.abs(dy) * 1.4) goWeek(dx < 0 ? 1 : -1);
    }, { passive: true });
    // 桌面拖拽（测试 / 鼠标用户）
    let down = false;
    area.addEventListener('mousedown', e => { if (e.button === 0) { down = true; sx = e.clientX; sy = e.clientY; } });
    area.addEventListener('mouseup', e => {
      if (!down) return; down = false;
      const dx = e.clientX - sx, dy = e.clientY - sy;
      if (Math.abs(dx) >= THRESHOLD && Math.abs(dx) > Math.abs(dy) * 1.4) goWeek(dx < 0 ? 1 : -1);
    });
  }

  /* ───────── 提醒 ───────── */
  function tick() {
    const now = new Date();
    const dayChanged = K.fmtDate(now) !== K.fmtDate(state.today);
    state.today = now;
    if (dayChanged) renderAll();
    else renderHero();
    maybeNotify(now);
  }
  function maybeNotify(now) {
    const lead = state.data.settings.remindMin | 0;
    if (!lead || !('Notification' in window) || Notification.permission !== 'granted') return;
    const list = K.todayList(state.data, now);
    list.forEach(c => {
      const p = state.data.periods[c.start - 1];
      if (!p) return;
      const [h, m] = p.start.split(':').map(Number);
      const st = new Date(now.getFullYear(), now.getMonth(), now.getDate(), h, m);
      const diff = (st - now) / 60000;
      const key = K.fmtDate(now) + '|' + c.id + '|' + c.start;
      if (diff > 0 && diff <= lead && !state.fired[key]) {
        state.fired[key] = 1;
        new Notification(c.name + ' 还有 ' + Math.round(diff) + ' 分钟', {
          body: (c.room || '') + (c.teacher ? ' · ' + c.teacher : '') + ' · 第' + c.start + '节 ' + p.start,
          tag: key,
        });
      }
    });
  }

  /* ───────── 主题 ───────── */
  /**
   * 主题三态：'light' | 'dark' | 'auto'
   *
   * auto 不改写 data-theme，交由 ui.css 的 prefers-color-scheme 接管，
   * 这样系统换主题时页面自己跟，不需要 JS 监听。
   * 课表块的背景是 JS 算出来的（solidFill），所以切主题后必须重画一次。
   */
  const THEME_MODES = ['light', 'dark', 'auto'];

  function systemTheme() {
    try {
      return (window.matchMedia && window.matchMedia('(prefers-color-scheme: dark)').matches) ? 'dark' : 'light';
    } catch (e) { return 'light'; }
  }

  function applyTheme(t) {
    const mode = THEME_MODES.indexOf(t) >= 0 ? t : 'light';
    const actual = mode === 'auto' ? systemTheme() : mode;
    const root = document.documentElement;
    root.dataset.themeMode = mode;
    if (mode === 'auto') root.removeAttribute('data-theme');
    else root.dataset.theme = mode;

    state.data.settings.theme = mode;

    const themeBtn = $('#btnTheme');
    if (themeBtn) themeBtn.textContent = actual === 'dark' ? '浅色' : '深色';

    document.querySelectorAll('[data-theme-mark]').forEach(function (el) {
      el.classList.toggle('on', el.dataset.themeMark === mode);
    });

    try { renderBlocks(); } catch (e) { }
    syncThemeColor();
  }

  /**
   * 状态栏 / 导航栏跟着主题走。
   *
   * 以前只给原生发了一个布尔（setStatusBarDark），原生其实没实现，
   * 于是深色模式下顶栏一直是白的、图标还是黑的 —— 看着像没切干净。
   * 现在把「底色 + 图标深浅」一起给过去，原生照抄就行。
   */
  let lastThemeColor = '';
  function themeColors() {
    const dark = document.documentElement.getAttribute('data-theme') === 'dark';
    return dark ? { bg: '#0F1115', light: false } : { bg: '#FFFFFF', light: true };
  }
  function syncThemeColor(force) {
    const c = themeColors();
    const key = c.bg + '|' + c.light;
    if (!force && key === lastThemeColor) return;
    lastThemeColor = key;
    try {
      if (window.NTU && typeof window.NTU.setTheme === 'function') {
        window.NTU.setTheme(c.bg, c.light);
        return;
      }
      if (window.NTU && typeof window.NTU.setStatusBarDark === 'function') {
        window.NTU.setStatusBarDark(!c.light);
      }
    } catch (e) { }
  }

  // 跟随系统时，系统换主题要立刻重画课表块（solidFill 是 JS 算的）
  try {
    const mq = window.matchMedia('(prefers-color-scheme: dark)');
    const onScheme = function () {
      if ((state.data.settings.theme || 'light') !== 'auto') return;
      try { renderBlocks(); } catch (e) { }
      syncThemeColor(true);
    };
    if (mq.addEventListener) mq.addEventListener('change', onScheme);
    else if (mq.addListener) mq.addListener(onScheme);
  } catch (e) { }


  function switchView(name) {
    if (name === 'more') { try { renderMore(); } catch (e) { } }
    ['home', 'schedule', 'courses', 'import', 'life', 'express', 'more', 'grades', 'exams', 'rooms'].forEach(v => {
      const el = $('#' + v + 'View');
      if (el) el.classList.toggle('hidden', v !== name);
    });
    // 教务三页是独立页面（从首页九宫格或「我的」进），没有任何底部 Tab 对应，
    // 所以四个 Tab 全灭 —— 顶上自带返回键，不会迷路。
    const navName = JW_VIEWS.indexOf(name) >= 0 ? '' : name;
    document.querySelectorAll('.bottom-nav [data-view]').forEach(b => {
      b.classList.toggle('active', b.dataset.view === navName);
      if (b.dataset.view === navName) b.setAttribute('aria-current', 'page'); else b.removeAttribute('aria-current');
    });
    state.view = name;
    // 切视图必须真的滚到顶。
    // 以前只调 window.scrollTo(0,0)：如果滚动发生在某个可滚动的容器上（iOS 惯性滚动、
    // 或安卓上焦点把某段滚进视野），viewport 的 scrollTop 是 0 但容器已经滚了，
    // 表现就是切到课表后「第 15 周 / 教务导入」被状态栏吃掉一截。
    try {
      window.scrollTo(0, 0);
      document.documentElement.scrollTop = 0;
      document.body.scrollTop = 0;
      const main = document.querySelector('.app-main, main, #app');
      if (main) main.scrollTop = 0;
      document.querySelectorAll('.view').forEach(function (v) { v.scrollTop = 0; });
    } catch (e) { }
  }
  function courseHTML(c) {
    const periods = '第 ' + c.start + (c.span > 1 ? '–' + (c.start + c.span - 1) : '') + ' 节';
    const meta = [DAY_NAMES[c.day - 1], periods, c.teacher || ''].filter(Boolean).join(' · ');
    return '<div class="ci-head"><h3>' + esc(c.name) + '</h3><span class="ci-weeks">' + esc(K.weeksLabel(c.weeks)) + '</span></div>'
      + '<p class="ci-room' + (c.room ? '' : ' missing') + '">' + esc(c.room ? '@' + c.room : '地点未填写') + '</p>'
      + '<p class="ci-meta">' + esc(meta) + '</p>';
  }
  let courseItems = [], otherItems = [], courseDelegated = false, courseSig = '';
  function appendCourse(container, c, items) {
    const b = el('button', 'course-item', courseHTML(c));
    b.style.setProperty('--course-color', c.color);
    b.dataset.ci = items.length;
    items.push(c);
    container.appendChild(b);
  }
  function renderCourseList() {
    const q = $('#courseSearch').value.trim().toLowerCase();
    // 签名不变就跳过整段重建（切周/改时间线等场景课程列表没变）
    const sig = q + '|' + state.data.courses.length + '|' +
      state.data.courses.map(c => c.id + ':' + c.day + c.start + c.name).join(',');
    if (sig === courseSig) return;
    courseSig = sig;
    if (!courseDelegated) {
      const host = $('#allCourses');
      host.addEventListener('click', e => {
        const b = e.target.closest('.course-item[data-ci]');
        if (b) { const c = courseItems[+b.dataset.ci]; if (c) openDetail(c); }
      });
      courseDelegated = true;
    }
    const list = state.data.courses.filter(c => [c.name, c.room, c.teacher].join(' ').toLowerCase().includes(q)).sort((a,b) => a.day-b.day || a.start-b.start);
    $('#courseCount').textContent = state.data.courses.length + ' 条';
    const host = $('#allCourses'); host.innerHTML = '';
    courseItems = [];
    const frag = document.createDocumentFragment();
    courseItems = [];
    list.forEach(c => appendCourse(frag, c, courseItems));
    host.replaceChildren(frag);
    if (!list.length) host.innerHTML = '<div class="empty-list">' + (q ? '没有找到匹配课程' : '还没有课程，去教务导入或点右上角加课') + '</div>';
  }
  let otherDelegated = false;
  function renderOtherWeeks(show) {
    const host = $('#otherWeekList');
    if (!host) return;
    host.innerHTML = ''; host.classList.toggle('hidden', !show);
    if (!show) return;
    if (!otherDelegated) {
      host.addEventListener('click', e => {
        const b = e.target.closest('.course-item[data-ci]');
        if (b) { const c = otherItems[+b.dataset.ci]; if (c) openDetail(c); }
      });
      otherDelegated = true;
    }
    host.appendChild(el('h3', '', '非本周课程 · 单独列出，不占本周格子'));
    const frag = document.createDocumentFragment();
    otherItems = [];
    state.data.courses.filter(c => !K.courseActiveInWeek(c, state.week)).forEach(c => appendCourse(frag, c, otherItems));
    host.appendChild(frag);
  }
  let stripWeeks = -1, stripDelegated = false;
  function renderWeekStrip() {
    const host = $('#weekStrip');
    if (!host) return;
    const total = state.data.meta.totalWeeks || 20;
    if (!stripDelegated) {
      host.addEventListener('click', e => {
        const b = e.target.closest('button[data-w]');
        if (b) { state.week = +b.dataset.w; renderAll(); }
      });
      stripDelegated = true;
    }
    // 只在周数变化时重建按钮；切周只切换 class，省掉 20 次 DOM 创建
    if (stripWeeks !== total) {
      const frag = document.createDocumentFragment();
      for (let w = 1; w <= total; w++) {
        const b = el('button', '', w + '周');
        b.dataset.w = w;
        b.setAttribute('aria-label', '第' + w + '周');
        frag.appendChild(b);
      }
      host.replaceChildren(frag);
      stripWeeks = total;
    }
    const btns = host.children;
    for (let i = 0; i < btns.length; i++) btns[i].classList.toggle('on', i + 1 === state.week);
    const d1 = K.dateOfWeekDay(termMonday(), state.week, 1);
    const wr = $('#weekRange');
    if (wr) wr.textContent = md(d1) + ' — ' + md(K.addDays(d1, 6));
    const active = btns[state.week - 1];
    if (active) host.scrollLeft = active.offsetLeft - host.offsetLeft - host.clientWidth / 2 + 16;
  }
  /** 同一格有多门课时，先列出让用户选，避免并排挤压 */
  function openConflictChooser(group) {
    const first = group[0];
    const rows = group.map((c, i) =>
      '<button class="btn" data-ci="' + i + '" style="width:100%;margin-bottom:8px;text-align:left">'
      + '<b>' + esc(c.name) + '</b>'
      + '<span style="display:block;font-size:11px;color:var(--muted);font-weight:400">'
      + esc((c.room || '地点未填写') + (c.teacher ? ' · ' + c.teacher : '')) + '</span></button>').join('');
    openSheet('<h3>同一时段 ' + group.length + ' 门课</h3>'
      + '<div class="hint" style="margin-bottom:10px">' + DAY_NAMES[first.day - 1] + ' 第 '
      + first.start + '–' + (first.start + first.span - 1) + ' 节</div>'
      + rows
      + '<div class="foot"><button class="btn ghost" id="cc-close">关闭</button></div>',
    (sheet, close) => {
      sheet.querySelectorAll('[data-ci]').forEach(b => b.onclick = () => {
        const c = group[+b.dataset.ci]; close(); if (c) openDetail(c);
      });
      sheet.querySelector('#cc-close').onclick = close;
    });
  }

  function openDetail(c) {
    const end = state.data.periods[c.start + c.span - 2];
    const start = state.data.periods[c.start - 1];
    openSheet('<h3>' + esc(c.name) + '</h3><div class="detail-room">@' + esc(c.room || '地点未填写') + '</div><dl class="detail-list"><dt>教师</dt><dd>' + esc(c.teacher || '未填写') + '</dd><dt>上课</dt><dd>' + DAY_NAMES[c.day-1] + ' 第 ' + c.start + '–' + (c.start+c.span-1) + ' 节' + (start && end ? ' / ' + start.start + '–' + end.end : '') + '</dd><dt>周次</dt><dd>' + esc(K.weeksLabel(c.weeks)) + '</dd><dt>备注</dt><dd>' + esc(c.note || '无') + '</dd></dl><div class="foot"><button id="detail-close" class="btn ghost">关闭</button><button id="detail-edit" class="btn primary" style="margin-left:auto">编辑课程</button></div>', (sheet, close) => {
      sheet.querySelector('#detail-close').onclick = close;
      sheet.querySelector('#detail-edit').onclick = () => openCourse(c);
    });
  }
  let lastImport = null;
  function diagnostics() {
    const courses = state.data.courses;
    return { app: 'ntu-kebiao', version: 'mobile-ui-20261201', generatedAt: new Date().toISOString(), courseCount: courses.length, selectedWeek: state.week, missingFields: { room: courses.filter(c => !c.room).length, teacher: courses.filter(c => !c.teacher).length, weeks: courses.filter(c => !c.weeks.length).length }, import: lastImport, environment: { nativeBridge: !!window.NTU, viewport: { width: innerWidth, height: innerHeight } } };
  }
  function previewImport(payload, mode) {
    let j, courses, source = '文本', warnings = [], stats = {}, scope = '未核对完整学期';
    try {
      if (typeof payload === 'string') {
        const text = payload.trim();
        if (/^[\[{]/.test(text)) j = JSON.parse(text);
        else if (/BEGIN:VCALENDAR/i.test(text)) { courses = K.fromICS(text, state.data.meta.termStart, state.data.periods); source = 'ICS'; }
        else courses = K.parsePaste(text).map(c => Object.assign({ day: K.dowIndex(state.today)+1, start: 1, span: 2 },c));
      } else j = payload;
      if (j) {
        courses = Array.isArray(j) ? j : j.courses;
        source = typeof j.source === 'string' ? j.source : '教务 / JSON';
        warnings = Array.isArray(j.warnings) ? j.warnings : [];
        // Only allow count-like source statistics into diagnostics, never credentials or page text.
        Object.entries(j.stats || {}).forEach(([k,v]) => { if (/^[a-zA-Z_][\w-]{0,40}$/.test(k) && !/cookie|pass|token|secret|auth|user|account/i.test(k) && (typeof v === 'number' || typeof v === 'boolean')) stats[k] = v; });
        if (j.scope) scope = typeof j.scope === 'string' ? j.scope : JSON.stringify(j.scope);
      }
      if (!Array.isArray(courses)) throw new Error('没有 courses 数组');
      const valid = courses.filter(c => c && c.name).map(c => K.normalizeCourse(c));
      if (!valid.length) throw new Error('没有识别到课程');
      const missing = { room: valid.filter(c => !c.room).length, teacher: valid.filter(c => !c.teacher).length, weeks: valid.filter(c => !c.weeks.length).length };
      const info = { count: valid.length, skipped: courses.length-valid.length, missingFields: missing, stats, scope: '未核对完整学期' };
      const isReplace = mode !== 'append';
      const html = '<h3>确认导入 ' + valid.length + ' 条课程</h3><div class="preview-summary">来源：' + esc(source) + '<br>范围：' + esc(scope) + '<br>未核对完整学期，请逐条检查<br>缺地点 ' + missing.room + ' · 缺教师 ' + missing.teacher + ' · 缺周次 ' + missing.weeks + '<br>' + (isReplace ? '确认后覆盖现有 ' + state.data.courses.length + ' 条课程' : '确认后追加，重复记录自动跳过') + (Object.keys(stats).length ? '<br>来源统计：' + esc(JSON.stringify(stats)) : '') + '</div>' + warnings.map(w => '<p class="missing">' + esc(typeof w === 'string' ? w : JSON.stringify(w)) + '</p>').join('') + '<div class="preview-list">' + valid.map(c => '<article class="course-item">' + courseHTML(c) + '</article>').join('') + '</div><div class="foot"><button id="preview-cancel" class="btn ghost">取消</button><button id="preview-confirm" class="btn primary" style="margin-left:auto">确认' + (isReplace ? '覆盖' : '追加') + ' ' + valid.length + ' 条</button></div>';
      openSheet(html, (sheet, close) => {
        sheet.querySelector('#preview-cancel').onclick = close;
        sheet.querySelector('#preview-confirm').onclick = () => {
          const safePayload = { courses: valid };
          if (j && j.meta) safePayload.meta = j.meta;
          const result = importText(JSON.stringify(safePayload), isReplace ? 'replace' : 'append');
          if (!result.ok) { toast(result.msg); return; }
          lastImport = info; save(); renderAll(); close(); switchView('schedule'); toast('已导入 ' + valid.length + ' 条课程');
        };
      });
      return Object.assign({ ok: true, pending: true }, info);
    } catch(e) { const result = { ok:false, msg:'解析失败：' + e.message }; toast(result.msg); return result; }
  }

  /* ───────── 课表洞察（参考 SchedR 的设计，数据全部来自本机课表） ───────── */
  function weekInsights() {
    const list = state.data.courses.filter(c => K.courseActiveInWeek(c, state.week));
    const byDay = [0, 0, 0, 0, 0, 0, 0].map(() => []);
    list.forEach(c => byDay[c.day - 1].push(c));
    let early = 0, continuous = 0, gaps = 0, maxGap = 0, busiestDay = 0, busiestCount = 0;
    byDay.forEach((day, i) => {
      const sorted = day.slice().sort((a, b) => a.start - b.start);
      if (sorted.length > busiestCount) { busiestCount = sorted.length; busiestDay = i + 1; }
      sorted.forEach(c => { if (c.start === 1) early++; });
      for (let k = 1; k < sorted.length; k++) {
        const prevEnd = sorted[k - 1].start + sorted[k - 1].span - 1;
        const gap = sorted[k].start - prevEnd - 1;
        if (gap === 0) continuous++;
        else if (gap >= 2) { gaps++; if (gap > maxGap) maxGap = gap; }
      }
    });
    const total = list.reduce((s, c) => s + c.span, 0);
    return { courses: list.length, periods: total, early, continuous, gaps, maxGap, busiestDay, busiestCount };
  }
  function openInsight() {
    const r = weekInsights();
    const row = (k, v) => '<div class="insight-row"><span>' + k + '</span><b>' + v + '</b></div>';
    const html = '<h3>第 ' + state.week + ' 周 · 课表洞察</h3>' +
      '<div class="insight-grid">' +
      row('本周课程', r.courses + ' 门 / ' + r.periods + ' 节') +
      row('早八', r.early + ' 次') +
      row('连堂', r.continuous + ' 处') +
      row('空档（≥2节）', r.gaps + ' 处' + (r.maxGap ? '，最长 ' + r.maxGap + ' 节' : '')) +
      row('最忙的一天', r.busiestCount ? DAY_NAMES[r.busiestDay - 1] + '（' + r.busiestCount + ' 门）' : '—') +
      '</div><p class="hint">只统计本周有效的课程，不含非本周安排；数据来自你已保存的课表。</p>' +
      '<div class="foot"><button class="btn primary" id="ins-close">关闭</button></div>';
    openSheet(html, (sheet, close) => { sheet.querySelector('#ins-close').onclick = close; });
  }

  /* ───────── 教务数据：成绩 / 考试 / 空教室 ───────── */
  // 2.1.9：会话不再每次登录。原生侧 JwSession 是进程级单例，一份 WebView 会话
  // 登录一次用到进程结束；前端只管要数据、渲染、报错。被滑块/验证码挡住时原生
  // 才拉起一次人工登录页，登完会话归它，这里照常取数。
  const JW_VIEWS = ['grades', 'exams', 'rooms'];
  const jw = {
    grades: null, exams: null, rooms: null,
    busy: {}, err: {},
    seq: 0, pending: {},
    termIdx: 0,
    opts: { campus: '2', week: 0, days: [1, 2, 3, 4, 5], periods: [1, 2, 3, 4] }
  };

  function jwBridge(name) {
    try { return (window.NTU && typeof window.NTU[name] === 'function') ? window.NTU[name] : null; }
    catch (e) { return null; }
  }

  function jwParams(kind) {
    if (kind === 'rooms') {
      const o = jw.opts;
      return { campus: o.campus, week: o.week || state.week || 1, days: o.days, periods: o.periods };
    }
    return {};
  }

  function jwLoad(kind, force) {
    if (!jwBridge('jwFetch')) { jw.err[kind] = '需要手机 App 才能查教务'; jwRender(kind); return; }
    if (jw.busy[kind]) return;
    if (!force && jw[kind]) { jwRender(kind); return; }
    jw.busy[kind] = true; jw.err[kind] = '';
    const id = ++jw.seq;
    jw.pending[kind] = id;
    jwRender(kind);
    try {
      window.NTU.jwFetch(kind, JSON.stringify(jwParams(kind)), id);
    } catch (e) {
      jw.busy[kind] = false; jw.err[kind] = e.message || '发起失败'; jwRender(kind);
    }
  }

  /** 原生回传：ok=false 时 payload 是错误文案；ok=true 时是 JSON 字符串 */
  function onJwData(requestId, kind, ok, payload) {
    // 每种数据各自记一个 id：并发（成绩+考试）时不会互相顶掉
    if (jw.pending[kind] !== Number(requestId)) return;
    delete jw.pending[kind];
    jw.busy[kind] = false;
    if (!ok) { jw.err[kind] = payload || '读取失败'; jwRender(kind); return; }
    let data = null;
    try { data = JSON.parse(payload); } catch (e) { jw.err[kind] = '返回格式有误'; jwRender(kind); return; }
    jw[kind] = data;
    jw.err[kind] = '';
    jwRender(kind);
    try { renderJwGrid(); renderMore(); } catch (e) { }
  }

  /** 原生清掉了会话缓存：本地数据一起作废 */
  function onJwReset() {
    jw.grades = jw.exams = jw.rooms = null;
    jw.err = {}; jw.busy = {}; jw.pending = {};
    JW_VIEWS.forEach(jwRender);
    try { renderJwGrid(); } catch (e) { }
    toast('已重新登录教务');
  }

  function jwSkeleton(n) {
    let s = '';
    for (let i = 0; i < (n || 3); i++) s += '<div class="jw-skel"></div>';
    return s;
  }

  function jwEmpty(msg, sub) {
    return '<div class="jw-empty">' + esc(msg) + (sub ? '<br>' + esc(sub) : '') + '</div>';
  }

  /* ---------- 成绩 ---------- */
  function gradeCard(it) {
    const fail = it.score != null && it.score < 60;
    const score = it.scoreText || (it.score != null ? String(it.score) : '—');
    const tags = [];
    if (it.credit) tags.push(it.credit + ' 学分');
    if (it.point != null) tags.push('绩点 ' + it.point.toFixed(1));
    if (it.assess) tags.push(it.assess);
    if (it.nature) tags.push(it.nature);
    return '<div class="jw-card">'
      + '<div class="jw-card-head"><h3>' + esc(it.name) + '</h3><span>' + esc(score) + '</span></div>'
      + '<div class="jw-score"><b class="' + (fail ? 'fail' : '') + '">' + esc(score) + '</b>'
      + '<em>' + (fail ? '不及格' : '分') + '</em></div>'
      + '<div class="jw-meta">' + tags.map(t => '<span class="jw-tag' + (fail ? ' warn' : '') + '">' + esc(t) + '</span>').join('') + '</div>'
      + '</div>';
  }

  function renderGrades() {
    const host = $('#gradesBody');
    if (!host) return;
    if (jw.busy.grades) { host.innerHTML = '<div class="jw-body">' + jwSkeleton(3) + '</div>'; return; }
    if (jw.err.grades) {
      host.innerHTML = '<div class="jw-body">' + jwEmpty(jw.err.grades, '点「重试」再来一次')
        + '<div style="text-align:center;margin-top:18px"><button class="btn primary" id="jwGradesRetry">重试</button></div></div>';
      const b = $('#jwGradesRetry'); if (b) b.onclick = () => jwLoad('grades', true);
      return;
    }
    const d = jw.grades;
    if (!d) { host.innerHTML = '<div class="jw-body">' + jwEmpty('还没读取', '进这一页会自动取数') + '</div>'; return; }
    const terms = d.terms || [];
    if (!terms.length) { host.innerHTML = '<div class="jw-body">' + jwEmpty('本学期还没有成绩', '期末出分后会自动出现') + '</div>'; return; }
    const idx = Math.min(jw.termIdx, terms.length - 1);
    const t = terms[idx];
    const seg = terms.length > 1
      ? '<div class="seg" id="jwTerms">' + terms.map((x, i) =>
        '<button data-t="' + i + '" class="' + (i === idx ? 'on' : '') + '">' + esc(x.label) + '</button>').join('') + '</div>'
      : '';
    const summary = '<div class="insight-grid">'
      + '<div class="insight-row"><span>绩点</span><b>' + (t.gpa == null ? '—' : t.gpa.toFixed(2)) + '</b></div>'
      + '<div class="insight-row"><span>学分</span><b>' + t.credits + '</b></div>'
      + '<div class="insight-row"><span>均分</span><b>' + (t.avg == null ? '—' : t.avg) + '</b></div>'
      + '<div class="insight-row"><span>门数</span><b>' + t.count + ' 门 · 及格 ' + t.passed + (t.failed ? ' · 挂 ' + t.failed : '') + '</b></div>'
      + '</div>';
    host.innerHTML = '<div class="jw-body">' + seg + summary + (t.items || []).map(gradeCard).join('') + '</div>';
    const s = $('#jwTerms');
    if (s) s.onclick = e => {
      const b = e.target.closest('button[data-t]'); if (!b) return;
      jw.termIdx = Number(b.dataset.t); renderGrades();
    };
  }

  /* ---------- 考试 ---------- */
  function examCard(it) {
    const day = it.date ? it.date.slice(5).replace('-', '/') : '待定';
    const time = it.start ? it.start + (it.end ? '–' + it.end : '') : (it.timeText || '');
    const where = [it.room ? '@' + it.room : '', it.campus].filter(Boolean).join(' · ');
    const tags = [];
    if (it.seat) tags.push('座位 ' + it.seat);
    if (it.way) tags.push(it.way);
    return '<div class="jw-card">'
      + '<div class="jw-card-head"><h3>' + esc(it.name) + '</h3><span>' + esc(day) + '</span></div>'
      + '<div class="jw-score"><b>' + esc(time || '待定') + '</b><em>' + esc(where || '考场待定') + '</em></div>'
      + (tags.length ? '<div class="jw-meta">' + tags.map(t => '<span class="jw-tag">' + esc(t) + '</span>').join('') + '</div>' : '')
      + '</div>';
  }

  function renderExams() {
    const host = $('#examsBody');
    if (!host) return;
    if (jw.busy.exams) { host.innerHTML = '<div class="jw-body">' + jwSkeleton(2) + '</div>'; return; }
    if (jw.err.exams) {
      host.innerHTML = '<div class="jw-body">' + jwEmpty(jw.err.exams, '点「重试」再来一次')
        + '<div style="text-align:center;margin-top:18px"><button class="btn primary" id="jwExamsRetry">重试</button></div></div>';
      const b = $('#jwExamsRetry'); if (b) b.onclick = () => jwLoad('exams', true);
      return;
    }
    const d = jw.exams;
    if (!d) { host.innerHTML = '<div class="jw-body">' + jwEmpty('还没读取', '进这一页会自动取数') + '</div>'; return; }
    const items = d.items || [];
    if (!items.length) { host.innerHTML = '<div class="jw-body">' + jwEmpty('还没有考试安排', '排考出来后会显示在这里') + '</div>'; return; }
    host.innerHTML = '<div class="jw-body">' + items.map(examCard).join('') + '</div>';
  }

  /* ---------- 空教室 ---------- */
  const JW_DAY_LABELS = ['一', '二', '三', '四', '五', '六', '日'];

  /* 节次按 上午 / 中午 / 晚上 分组：以作息表的开始时间判定，
     没读到作息表就按 NTU 默认档位（1-5 上午、6-9 中午、10-12 晚上）兜底 */
  const JW_PERIOD_GROUPS = [
    { key: 'am', label: '上午', to: 12 * 60 },
    { key: 'noon', label: '中午', to: 18 * 60 },
    { key: 'pm', label: '晚上', to: 24 * 60 }
  ];

  function jwGroupOf(p) {
    const list = (state.data && state.data.periods) || [];
    const it = list[p - 1];
    const m = it && /^(\d{1,2}):(\d{2})$/.exec(String(it.start || ''));
    const mins = m ? (Number(m[1]) * 60 + Number(m[2])) : (p <= 5 ? 8 * 60 : p <= 9 ? 14 * 60 : 19 * 60);
    for (let i = 0; i < JW_PERIOD_GROUPS.length; i++) {
      if (mins < JW_PERIOD_GROUPS[i].to) return JW_PERIOD_GROUPS[i].key;
    }
    return 'pm';
  }

  function jwGroupLabel(key) {
    for (let i = 0; i < JW_PERIOD_GROUPS.length; i++) if (JW_PERIOD_GROUPS[i].key === key) return JW_PERIOD_GROUPS[i].label;
    return '';
  }

  function jwGroupPeriods(key) {
    const out = [];
    for (let p = 1; p <= 12; p++) if (jwGroupOf(p) === key) out.push(p);
    return out;
  }

  function renderRoomChips() {
    const days = $('#roomDays'), periods = $('#roomPeriods');
    if (days) {
      days.innerHTML = JW_DAY_LABELS.map((n, i) =>
        '<button class="chip' + (jw.opts.days.indexOf(i + 1) >= 0 ? ' on' : '') + '" data-d="' + (i + 1) + '">' + n + '</button>').join('');
    }
    if (periods) {
      let html = '';
      JW_PERIOD_GROUPS.forEach(g => {
        const ps = jwGroupPeriods(g.key);
        if (!ps.length) return;
        const all = ps.every(p => jw.opts.periods.indexOf(p) >= 0);
        html += '<div class="pgroup"><button class="pgroup-label' + (all ? ' on' : '') + '" data-g="' + g.key + '">'
          + g.label + '</button><div class="chips">'
          + ps.map(p => '<button class="chip' + (jw.opts.periods.indexOf(p) >= 0 ? ' on' : '') + '" data-p="' + p + '">' + p + '</button>').join('')
          + '</div></div>';
      });
      periods.innerHTML = html;
    }
  }

  /* 整组开关：全亮就整组关掉（至少留一节），否则整组点亮 */
  function toggleGroup(key) {
    const ps = jwGroupPeriods(key);
    if (!ps.length) return;
    const all = ps.every(p => jw.opts.periods.indexOf(p) >= 0);
    if (all) {
      const rest = jw.opts.periods.filter(p => ps.indexOf(p) < 0);
      jw.opts.periods = rest.length ? rest : [ps[0]];
    } else {
      ps.forEach(p => { if (jw.opts.periods.indexOf(p) < 0) jw.opts.periods.push(p); });
    }
    jw.opts.periods.sort((a, b) => a - b);
  }

  function toggleIn(list, v) {
    const i = list.indexOf(v);
    if (i >= 0) { if (list.length > 1) list.splice(i, 1); }
    else list.push(v);
    list.sort((a, b) => a - b);
  }

  function renderRooms() {
    renderRoomChips();
    const host = $('#roomsBody');
    if (!host) return;
    if (jw.busy.rooms) { host.innerHTML = '<div class="jw-body">' + jwSkeleton(4) + '</div>'; return; }
    if (jw.err.rooms) {
      host.innerHTML = '<div class="jw-body">' + jwEmpty(jw.err.rooms, '点「查询」再来一次') + '</div>';
      return;
    }
    const d = jw.rooms;
    if (!d) { host.innerHTML = '<div class="jw-body">' + jwEmpty('选好校区、周次、星期和节次', '点「查询空教室」开始') + '</div>'; return; }
    const items = d.items || [];
    if (!items.length) {
      host.innerHTML = '<div class="jw-body">' + jwEmpty('这个时段没有空教室', '换个节次或校区试试') + '</div>';
      return;
    }
    host.innerHTML = '<div class="jw-body">'
      + '<p class="hint" style="margin:14px 0 0">共 ' + items.length + ' 间可用（接口返回 ' + (d.scanned || 0) + ' 间排课教室，按「可借用」过滤）</p>'
      + items.map(r => '<div class="jw-room"><div class="jw-room-main"><b>' + esc(r.room) + '</b>'
        + '<span>' + esc([r.campus, r.building, r.floor ? r.floor + '楼' : '', r.category].filter(Boolean).join(' · ')) + '</span></div>'
        + '<div class="jw-room-seat"><b>' + (r.seats || '—') + '</b>座</div></div>').join('')
      + '</div>';
  }

  function jwRender(kind) {
    if (kind === 'grades') renderGrades();
    else if (kind === 'exams') renderExams();
    else if (kind === 'rooms') renderRooms();
  }

  function openJw(kind) {
    switchView(kind);
    // 空教室是查询型数据：每次进来都不带上次的条件和结果，让人先选再查
    if (kind === 'rooms') { jw.rooms = null; jw.err.rooms = ''; jwRender('rooms'); return; }
    if (!jw[kind] && !jw.busy[kind] && !jw.err[kind]) jwLoad(kind);
  }

  /* ───────── 教务三页统一入口（2.1.9） ───────── */
  // 老板要的是「进一次、登一次、之后不再登」。登录那一次由原生 JwSession 负责：
  // 它先探会话，活着直接取数；被滑块/短信验证挡住才拉起一次人工登录页。
  // 前端这边只做两件事：别的页顺手把三份数据都取回来（同一份会话，不额外登录），
  // 以及在没有数据时给出明确的「第一次点会登录一次」的提示。
  let jwWarmed = false;

  function jwHasAny() {
    return !!(jw.grades || jw.exams || jw.rooms);
  }

  /** 三份数据一起拉。各自记 id，原生串行、前端并发也不互相顶。 */
  function jwWarmup(force) {
    jwWarmed = true;
    jwLoad('grades', force);
    jwLoad('exams', force);
  }

  /** 首页九宫格 / 我的页点进来 */
  function openJwUnified(kind) {
    const first = !jwHasAny();
    switchView(kind);
    if (kind === 'rooms') { jw.rooms = null; jw.err.rooms = ''; jwRender('rooms'); }
    else if (!jw[kind] && !jw.busy[kind] && !jw.err[kind]) jwLoad(kind);
    // 第一次进来：顺手把另两份也取回来，之后所有页都不再碰登录
    if (first) {
      jwWarmup(false);
      toast('正在读取教务数据，第一次需要登录一次…');
    }
  }

  function renderJwGrid() {
    const g = jw.grades, ex = jw.exams, rm = jw.rooms;
    const setB = function (id, v) { const el = document.getElementById(id); if (el) el.textContent = v || ''; };
    setB('jwGridGrades', '');
    setB('jwGridExams', '');
    setB('jwGridRooms', '');
    // 「我的」页三行同步显示条数，空着比显示 0 好看
    setB('meGradesV', g && g.total && g.total.count ? String(g.total.count) + ' 门' : '');
    setB('meExamsV', ex && ex.items && ex.items.length ? String(ex.items.length) + ' 场' : '');
    setB('meRoomsV', rm && rm.items && rm.items.length ? String(rm.items.length) + ' 间' : '');
  }

  function bindJwGrid() {
    const grid = document.getElementById('jwGrid');
    if (!grid) return;
    grid.onclick = function (e) {
      const b = e.target.closest('.jw-grid-btn');
      if (!b) return;
      const k = b.dataset.jw;
      if (k) { openJwUnified(k); return; }
      if (b.id === 'jwGridRefresh') {
        if (!jwHasAny()) { jwWarmed = true; }
        jwWarmup(true);
        refreshAssets();
        toast('已刷新教务、电量与洗衣');
        return;
      }
    };
    renderJwGrid();
  }

  function bindJw() {
    // 三页顶部的返回键：回首页（从哪进都回首页，比回「我的」直觉）
    document.querySelectorAll('[data-jw-back]').forEach(function (b) {
      b.onclick = function () { switchView('home'); };
    });
    bind('#jwGradesRefresh', function () { jwLoad('grades', true); });
    bind('#jwExamsRefresh', function () { jwLoad('exams', true); });
    const campus = $('#roomCampus'), week = $('#roomWeek'), go = $('#roomGo');
    if (campus) {
      campus.value = jw.opts.campus;
      campus.onchange = () => { jw.opts.campus = campus.value; };
    }
    if (week) {
      if (!jw.opts.week) jw.opts.week = state.week || 1;
      week.value = String(jw.opts.week);
      week.onchange = () => { jw.opts.week = Math.max(1, Math.min(30, parseInt(week.value, 10) || 1)); week.value = String(jw.opts.week); };
    }
    const days = $('#roomDays'), periods = $('#roomPeriods');
    if (days) days.onclick = e => {
      const b = e.target.closest('button[data-d]'); if (!b) return;
      toggleIn(jw.opts.days, Number(b.dataset.d)); renderRoomChips();
    };
    if (periods) periods.onclick = e => {
      const g = e.target.closest('button[data-g]');
      if (g) { toggleGroup(g.dataset.g); renderRoomChips(); return; }
      const b = e.target.closest('button[data-p]'); if (!b) return;
      toggleIn(jw.opts.periods, Number(b.dataset.p)); renderRoomChips();
    };
    if (go) go.onclick = () => jwLoad('rooms', true);
    renderRoomChips();
    // 空教室：每次进来都从「没选过」的状态开始（上次的条件留在 opts 里只是显示，
    // 结果一律清空，必须自己点一次「查询空教室」）
    jw.rooms = null;
  }

  /* ───────── 启动 ───────── */
  /** 绑定点击；元素不存在时安静跳过（界面精简后有些按钮会被移除） */
  function bind(selector, handler) {
    const el = $(selector);
    if (el && handler) el.onclick = handler;
    return el;
  }

  /* ───────── 我的（设置页） ───────── */

  /**
   * 只填「我的」页自己的节点。
   * 首页那张下一节课卡是 #nextCard，由 renderHero 管；
   * 这里不碰任何 homeView 的 ID，两边各写各的。
   */
    /**
   * 「我的」页。只填自己的节点，不改首页的 ID 空间。
   *
   * 2.0.67 起「我的」恢复成一个正经的 App 信息区：
   *   课表设置 / 作息时间 / 课表洞察 / 全部课程 + 外观三态 + 关于与导出。
   * 上一版把洞察和导出挤进长按标题的隐藏面板，等于把功能藏没了；
   * 这里全部挪回明面，入口一眼可见。
   * 版本号由原生回填（NTU.appVersion），拿不到就显示 APK 里写死的兜底串。
   */
  function renderMore() {
    const d = state.data;
    const nick = (d.meta.studentName || '').trim();
    const setText = function (sel, v) { const el = $(sel); if (el) el.textContent = v == null ? '' : String(v); };

    setText('#meName', nick || '医刻');
    setText('#meSub', '第 ' + state.week + ' 周 · ' + (d.meta.school || '课程表'));

    setText('#meSettingsV', d.meta.school || '');
    const term = [d.meta.semester, d.meta.termStart ? d.meta.termStart.slice(5) + ' 起' : '']
      .filter(Boolean).join(' · ');
    setText('#meTimeV', term);
    setText('#meAllV', (d.courses || []).length + ' 门');

    // 教务三行：取过的直接显示条数，没取过的留空（别显示 0，看着像没成绩）
    // 条数由 renderJwGrid() 统一填（#meGradesV / #meExamsV / #meRoomsV）

    const r = (function () { try { return weekInsights(); } catch (e) { return null; } })();
    // 本周口径：它统计的是"这一周实际在上"的课，不是课表总门数，所以必须写"本周"，
    // 否则和下面「全部课程 11 门」并排看会以为是两套数据对不上。
    // 教务三行：取过的直接显示条数，没取过的留空（别显示 0，看着像没成绩）
    // 条数由 renderJwGrid() 统一填（#meGradesV / #meExamsV / #meRoomsV）
    setText('#meInsightV', r ? ('本周 ' + r.courses + ' 门 · 早八 ' + r.early) : '');
    if (!r) setText('#meInsightV', '暂无课表数据');

    let ver = '';
    try { ver = (window.NTU && typeof window.NTU.appVersion === 'function') ? window.NTU.appVersion() : ''; } catch (e) { ver = ''; }
    setText('#meVerV', ver || '医刻');

    const mode = d.settings.theme || 'light';
    document.querySelectorAll('[data-theme-mark]').forEach(function (el) {
      el.classList.toggle('on', el.dataset.themeMark === mode);
    });
    try { renderJwGrid(); } catch (e) { }
    syncThemeColor(true);
  }

  /** 「我的」页所有行，全部复用已有面板 */
  function bindMore() {
    bind('#meRowSettings', openSettings);
    bind('#meRowTime', openSettings);
    bind('#meRowAdd', function () { openAddMenu(); });
    bind('#meRowInsight', function () { openInsight(); });
    bind('#meRowAll', function () { switchView('courses'); });
    // 教务三页独立返回（2.1.9）：不再挂成「我的」的子页
    bind('#meRowGrades', function () { openJwUnified('grades'); });
    bind('#meRowExams', function () { openJwUnified('exams'); });
    bind('#meRowRooms', function () { openJwUnified('rooms'); });
    bind('#meRowJwReset', function () {
      if (window.NTU && typeof window.NTU.jwReset === 'function') { window.NTU.jwReset(); return; }
      toast('请在手机上使用');
    });
    bind('#meRowLight', function () { applyTheme('light'); save(); renderMore(); });
    bind('#meRowDark', function () { applyTheme('dark'); save(); renderMore(); });
    bind('#meRowAuto', function () { applyTheme('auto'); save(); renderMore(); });
    bind('#meRowExport', function () { openExport(); });
    bind('#meRowDiag', function () { download('课表-诊断报告.json', JSON.stringify(diagnostics(), null, 2), 'application/json'); toast('诊断报告已导出'); });
    bind('#meRowA11y', function () {
      if (window.NTU && typeof window.NTU.openA11ySettings === 'function') { window.NTU.openA11ySettings(); toast('勾选「医刻 · 校园卡余额」即可'); return; }
      toast('请到系统设置 → 无障碍 里开启');
    });
    bind('#meRowPrivacy', function () {
      const url = 'https://xucheng.ccwu.cc/privacy';
      if (window.NTU && typeof window.NTU.openCampus === 'function') window.NTU.openCampus(url, '隐私政策');
      else window.open(url, '_blank');
    });
    // 开发者联系方式：点一下复制 QQ 号，长按/选中也能手动抄
    bind('#meRowQQ', async function () {
      const qq = '2277365972';
      try {
        await navigator.clipboard.writeText(qq);
        toast('QQ 号已复制：' + qq);
      } catch (e) {
        const ta = el('textarea');
        ta.value = qq;
        document.body.appendChild(ta);
        ta.select();
        try { document.execCommand('copy'); toast('QQ 号已复制：' + qq); }
        catch (e2) { toast('开发者 QQ：' + qq); }
        ta.remove();
      }
    });
    // 投喂开发者：微信赞赏码。码是长期有效的，不需要联网、不记录、不上报。
    // 手机自己扫不了自己屏幕上的码，所以必须给出「保存到相册 → 微信从相册扫」这条路径。
    bind('#meRowFeed', function () {
      openSheet(
        '<h3>投喂开发者</h3>'
        + '<p style="margin:0 0 14px;font-size:13px;line-height:1.9;color:var(--text)">'
        + '医刻一直免费，所有功能都不设限。<br>觉得有用的话，可以投喂开发者。<br>不打赏也完全不影响使用。</p>'
        + '<div style="text-align:center;margin:14px 0">'
        + '<img id="feedQr" src="assets/feed-qr.jpg" alt="微信赞赏码" '
        + 'style="width:min(78vw,300px);border-radius:12px;display:block;margin:0 auto">'
        + '</div>'
        + '<ol style="margin:0 0 14px;padding-left:20px;font-size:13px;line-height:1.9;color:var(--text)">'
        + '<li>长按上面的图片，选「保存图片」</li>'
        + '<li>打开微信 → 右上角「＋」→ 扫一扫</li>'
        + '<li>点右上角相册，选刚保存的那张</li>'
        + '</ol>'
        + '<button class="btn" id="feedSave" style="width:100%">保存到相册</button>'
        + '<p style="margin:10px 0 0;font-size:11px;color:var(--muted);text-align:center">'
        + '微信官方赞赏码，钱直接到开发者微信 · App 不经手、不记录</p>',
        function (sheet) {
          const save = sheet.querySelector('#feedSave');
          if (save) save.addEventListener('click', function () {
            if (window.NTU && typeof window.NTU.saveFeedQr === 'function') {
              window.NTU.saveFeedQr();
            } else {
              toast('长按图片选「保存图片」即可');
            }
          });
          const img = sheet.querySelector('#feedQr');
          if (img) img.addEventListener('error', function () {
            img.style.display = 'none';
            toast('赞赏码图片缺失，请加 QQ 2277365972');
          });
        }
      );
    });
  }
  function openTools() {
    const row = (id, label, desc) => '<button class="btn" id="' + id + '" style="width:100%;text-align:left;margin-bottom:8px">'
      + label + '<span style="display:block;font-size:11px;color:var(--muted);font-weight:400">' + desc + '</span></button>';
    const html = '<h3>工具</h3>'
      + row('t-add', '添加课程', '手动添加一节课')
      + row('t-all', '全部课程', '搜索 / 逐条核对')
      + row('t-settings', '课表设置', '学校、学期、作息时间')
      + row('t-export', '导出与备份', 'JSON / ICS / 图片')
      + row('t-diag', '导出脱敏诊断', '导入排查')
      + row('t-insight', '课表洞察', '连堂 / 空档 / 早八统计')
      + '<div class="foot"><button class="btn ghost" id="t-close" style="margin-left:auto">关闭</button></div>';
    openSheet(html, (sheet, close) => {
      sheet.querySelector('#t-add').onclick = () => { close(); openAddMenu(); };
      sheet.querySelector('#t-all').onclick = () => { close(); switchView('courses'); };
      sheet.querySelector('#t-settings').onclick = () => { close(); openSettings(); };
      sheet.querySelector('#t-export').onclick = () => { close(); openExport(); };
      sheet.querySelector('#t-diag').onclick = () => { download('课表-脱敏诊断.json', JSON.stringify(diagnostics(), null, 2), 'application/json'); };
      sheet.querySelector('#t-insight').onclick = () => { close(); openInsight(); };
      sheet.querySelector('#t-close').onclick = close;
    });
  }

  /** 打开校园服务容器（App 内 WebView，由用户自己登录学校页面） */
  function openCampus(url, title) {
    if (window.NTU && typeof window.NTU.openCampus === 'function') { window.NTU.openCampus(url || '', title || ''); return; }
    if (url) window.open(url, '_blank');
    else toast('请在手机上打开本应用使用校园服务');
  }

  /** 宿舍电量：已登录直接查真实数值，未登录先去登录 */
  // 电费登录：不能直接开 pay 根页（那是「平台账号」表单），旧的电费路由已 404，别再用。
  // 实测链路（2026-12-11）：pay /signAuthentication?url=openUserPayProList → JS 跳
  // http://authserver.ntu.edu.cn/authserver/login?service=<上面那个地址> → 登录后带 ticket 回 pay 建会话。
  // 电费：页面由我们自己画（学号密码 / 宿舍 / 金额 / 支付方式），
  // 底层还是学校那套：登录走统一身份认证，充值走缴费平台页面。
  const POWER_SSO = 'https://pay.ntu.edu.cn/signAuthentication?url=openUserPayProList';
  const POWER_PAGE = POWER_SSO;
  // 缴费平台登录态缓存：以前每点一次卡都要同步穿一次 JS 桥去问 Cookie，
  // 现在先读内存，30 秒内不重复问；登录完成时由原生直接推过来。
  let powerAlive = false, powerAliveAt = 0;

  /** 缴费平台登录态（App 里读 Cookie，带 30 秒缓存） */
  function powerLoggedIn(fresh) {
    if (!fresh && powerAliveAt && Date.now() - powerAliveAt < 30000) return powerAlive;
    let ok = false;
    try {
      ok = !!(window.NTU && typeof window.NTU.powerLoggedIn === 'function' && window.NTU.powerLoggedIn());
    } catch (e) { ok = false; }
    powerAlive = ok; powerAliveAt = Date.now();
    return ok;
  }

  /** 原生登录壳直接推结果过来（比回来以后再去问 Cookie 快一个来回） */
  function onPowerAlive() {
    powerAlive = true; powerAliveAt = Date.now();
  }
  const CARD_PAGE = 'https://pay.ntu.edu.cn/scardrecharge5118Z010';
  const RECHARGE_PAGE = 'https://pay.ntu.edu.cn/scard' + 'recharge' + '5118' + 'Z0' + '10';

  function powerCfg() {
    const cfg = state.data.power;
    return cfg && Number(cfg.school) > 0 && Number(cfg.building) > 0 && Number(cfg.room) > 0
      ? { school: Number(cfg.school), building: Number(cfg.building), room: Number(cfg.room), label: cfg.label || '已选房间' }
      : null;
  }
  let lastCardAutoAt = 0;
  let powerBusy = false;
  let powerError = '';
  let pendingPowerCfg = null;
  let powerSeq = 0;
  /** 定时器句柄：页面被销毁/重建时统一清，避免多条 tick 并行 */
  const timers = [];
  let lastVisible = Date.now();
  /** 帧内去重：一次 resize / 一次渲染里只重排一遍课表，别每个调用方各画一次 */
  let frameQueued = false;
  function scheduleFrame() {
    if (frameQueued) return;
    frameQueued = true;
    const run = function () {
      frameQueued = false;
      try { measureRow(); } catch (e) { }
      try { renderBlocks(); } catch (e) { }
      try { renderWeekStrip(); } catch (e) { }
    };
    if (window.requestAnimationFrame) window.requestAnimationFrame(run);
    else setTimeout(run, 16);
  }

  function finishPower(result, cfg, silent) {
    powerBusy = false;
    if (!powerCfg() || powerCfg().room !== cfg.room || powerCfg().building !== cfg.building) {
      renderAssets(); return;
    }
    let r;
    try { r = typeof result === 'string' ? JSON.parse(result) : result; }
    catch (e) { r = { ok: false, error: '返回格式有误' }; }
    if (r && r.ok && Number.isFinite(Number(r.balance))) {
      if (!powerCfg() || powerCfg().room !== cfg.room || powerCfg().building !== cfg.building) return;
      powerError = '';
      state.data.assets = state.data.assets || {};
      state.data.assets.power = { v: Number(r.balance), at: Date.now(), roomId: cfg.room, source: 'school' };
      state.data.assets.room = cfg.label;
      save(); renderAssets();
      // 电量更新不再弹提示：卡片自己变数字就够了
    } else {
      powerError = r && r.error === 'NO_LOGIN' ? '需登录缴费平台' : '刷新失败';
      renderAssets();
      if (!silent && r && r.error === 'NO_LOGIN') openPowerLogin();
    }
  }

  function refreshPower(silent) {
    const cfg = powerCfg();
    if (!cfg) { if (!silent) openPower(); return; }
    if (powerBusy) return;
    if (!window.NTU || (typeof window.NTU.powerFetchAsync !== 'function' && typeof window.NTU.powerFetch !== 'function')) {
      powerError = '需要手机 App 查询'; renderAssets();
      return;
    }
    powerBusy = true; pendingPowerCfg = { ...cfg, requestId: ++powerSeq }; powerError = ''; renderAssets();
    // 2.0.84：原生回调丢了（WebView 重建 / 请求被系统掐断）时，powerBusy 会一直 true，
    // 之后所有自动刷新都被这里的前置判断挡掉 —— 这就是「一天没自动刷新」的真因。
    // 25 秒后无条件放开，让下一轮定时器重新发起。
    const seqGuard = pendingPowerCfg.requestId;
    setTimeout(() => {
      if (pendingPowerCfg && pendingPowerCfg.requestId === seqGuard) {
        pendingPowerCfg = null; powerBusy = false;
        powerError = '超时未返回'; renderAssets();
      }
    }, 25000);
    try {
      if (typeof window.NTU.powerFetchAsync === 'function') {
        window.NTU.powerFetchAsync(cfg.school, cfg.building, cfg.room, pendingPowerCfg.requestId);
      } else {
        finishPower(window.NTU.powerFetch(cfg.school, cfg.building, cfg.room), cfg, silent);
      }
    } catch (e) { finishPower({ ok: false, error: e.message }, cfg, silent); }
  }

  function onPowerResult(requestId, school, building, room, raw) {
    const cfg = pendingPowerCfg;
    if (!cfg || cfg.requestId !== Number(requestId) || cfg.school !== Number(school) ||
        cfg.building !== Number(building) || cfg.room !== Number(room)) return;
    pendingPowerCfg = null;
    finishPower(raw, cfg, true);
  }

  /** 电费入口：没登录就先登录，登录回来直接进选宿舍 */
  function openPower() {
    if (!powerCfg() && !powerLoggedIn()) { openPowerLogin('power'); return; }
    openRoomPicker();
  }

  /* ---------------- 登录壳（看不到学校网页） ---------------- */
  let powerLoginSeq = 0;
  let powerLoginCtl = null;

  /** 登录发起方：'power' = 点电量卡进来的，成功要接着弹选宿舍；'recharge' = 充值，弹哪页由原生回传决定 */
  let powerLoginWhy = 'power';

  function openPowerLogin(why) {
    powerLoginWhy = why || 'power';
    if (!window.NTU || typeof window.NTU.powerLogin !== 'function') {
      toast('请在手机上使用');
      return;
    }
    const saved = (typeof window.NTU.powerUser === 'function' && window.NTU.powerUser()) || '';
    const html = '<h3>登录缴费平台</h3>'
      + '<div class="hint">用统一身份认证的学号和密码，登录一次以后都能直接查。</div>'
      + '<div class="row" style="margin-top:14px"><label>学号</label>'
      + '<input id="pl-user" autocomplete="off" inputmode="numeric" value="' + esc(saved) + '"></div>'
      + '<div class="row"><label>密码</label>'
      + '<input id="pl-pass" type="password" autocomplete="off"></div>'
      + '<div class="hint" id="pl-err" style="color:#be123c;min-height:17px"></div>'
      + '<div class="foot"><button class="btn ghost" id="pl-cancel">取消</button>'
      + '<button class="btn primary" id="pl-go" style="margin-left:auto">登录</button></div>';

    openSheet(html, (sheet, close) => {
      const user = sheet.querySelector('#pl-user');
      const pass = sheet.querySelector('#pl-pass');
      const err = sheet.querySelector('#pl-err');
      const go = sheet.querySelector('#pl-go');
      const idle = () => { go.disabled = false; go.textContent = '登录'; };
      powerLoginCtl = {
        close,
        fail: msg => { err.textContent = msg || '登录失败'; idle(); },
      };
      sheet.querySelector('#pl-cancel').onclick = () => { powerLoginCtl = null; close(); };
      const submit = () => {
        const u = (user.value || '').trim();
        const p = pass.value || '';
        if (!u) { err.textContent = '填学号'; user.focus(); return; }
        if (!p) { err.textContent = '填密码'; pass.focus(); return; }
        err.textContent = '';
        go.disabled = true;
        go.textContent = '登录中…';
        powerLoginSeq++;
        try { window.NTU.powerLogin(u, p, powerLoginSeq); }
        catch (e) { if (powerLoginCtl) powerLoginCtl.fail('发起登录失败：' + e.message); }
      };
      go.onclick = submit;
      pass.onkeydown = e => { if (e.key === 'Enter') submit(); };
      setTimeout(() => { (user.value ? pass : user).focus(); }, 80);
    });
  }

  function onPowerLoginResult(requestId, ok, err) {
    // 2.0.56：登录壳偶发重复回传（onActivityResult 一条 + onResume 兜底一条）。
    // 以前这里只比 requestId，重复回调会执行两遍 openRoomPicker，把遮罩叠起来看着像卡死。
    const ctl = powerLoginCtl;
    if (!ctl && ok) return;                       // 已经处理过，丢掉重复的
    if (Number(requestId) !== powerLoginSeq) return;
    if (!ok) {
      if (ctl) ctl.fail(err || '学号或密码不对');
      return;
    }
    powerLoginCtl = null;
    if (ctl) ctl.close();
    powerError = '';
    // 登录按钮就写在这里：点电量卡进来的，登录完原地接上选宿舍，不让老板再点一次；
    // 充值进来的不抢，原生那边自己会弹金额页
    if (powerLoginWhy === 'power') setTimeout(() => openRoomPicker(), 0);
  }

  /** 实测过的楼栋清单（网络不通时兜底） */
  const POWER_BUILDINGS_FALLBACK = [
    { id: '1', name: '1号楼' }, { id: '11', name: '2号楼' }, { id: '12', name: '3号楼' },
    { id: '13', name: '4号楼' }, { id: '14', name: '5号楼' }, { id: '15', name: '10号楼' },
    { id: '16', name: '12号楼' }, { id: '54', name: '北区21号楼' },
  ];
  let powerListSeq = 0;
  let powerRoomSel = '';

  function onPowerListsResult(requestId, kind, building, raw) {
    if (Number(requestId) !== powerListSeq) return;
    let r;
    try { r = JSON.parse(raw); } catch (e) { r = { ok: false, error: '返回格式有误' }; }
    if (kind === 'building') {
      if (!r.ok || !r.list || !r.list.length) {
        if (r.error === 'NO_LOGIN') { openPowerLogin(); return; }
        toast('学校接口没返回楼栋，用内置清单继续');
        r = { ok: true, list: POWER_BUILDINGS_FALLBACK };
      }
      openRoomPickerSheet(r.list);
      return;
    }
    if (kind === 'room') {
      const el = document.querySelector('#r-room');
      if (!el) return;
      if (!r.ok || !r.list || !r.list.length) { el.innerHTML = '<option value="">没有房间</option>'; return; }
      el.innerHTML = r.list.map(o => '<option value="' + o.id + '">' + esc(o.name) + '</option>').join('');
      if (powerRoomSel && el.querySelector('option[value="' + powerRoomSel + '"]')) el.value = powerRoomSel;
    }
  }

  function openRoomPicker() {
    if (!window.NTU) { toast('请在手机上使用'); return; }
    powerListSeq++;
    if (typeof window.NTU.powerListsAsync === 'function') {
      window.NTU.powerListsAsync('building', 4, 0, powerListSeq);
      return;
    }
    if (typeof window.NTU.powerLists !== 'function') { toast('请在手机上使用'); return; }
    let blds;
    try { blds = JSON.parse(window.NTU.powerLists('building', 4, 0)); }
    catch (e) { blds = { ok: false, error: e.message }; }
    if (!blds.ok || !blds.list || !blds.list.length) {
      if (blds.error === 'NO_LOGIN') { openPowerLogin(); return; }
      blds = { ok: true, list: POWER_BUILDINGS_FALLBACK };
    }
    openRoomPickerSheet(blds.list);
  }

  function openRoomPickerSheet(bldList) {
    const blds = { ok: true, list: bldList };
    const cfg = powerCfg();
    const opt = (arr, sel) => arr.map(o => '<option value="' + o.id + '"' + (String(o.id) === String(sel) ? ' selected' : '') + '>' + esc(o.name) + '</option>').join('');
    const html = '<h3>' + (cfg ? '更换宿舍' : '选择宿舍') + '</h3>'
      + (cfg ? '<div class="hint">当前 ' + esc(cfg.label) + '，换一个再保存就切过去。</div>' : '')
      + '<div class="row" style="margin-top:12px"><label>楼栋</label><select id="r-bld">' + opt(blds.list, cfg ? cfg.building : '') + '</select></div>'
      + '<div class="row"><label>房间</label><select id="r-room"><option value="">先选楼栋</option></select></div>'
      + '<div class="hint">校区固定为启秀校区，房间号按缴费平台显示的原样选。</div>'
      + '<div class="foot"><button class="btn ghost" id="r-cancel">取消</button>'
      + (cfg ? '<button class="btn ghost" id="r-pay">充值</button>' : '')
      + '<button class="btn primary" id="r-save" style="margin-left:auto">保存并查询</button></div>';

    openSheet(html, (sheet, close) => {
      const bld = sheet.querySelector('#r-bld');
      const room = sheet.querySelector('#r-room');
      const loadRooms = (bid, keepSel) => {
        room.innerHTML = '<option value="">正在拉房间…</option>';
        powerRoomSel = keepSel || '';
        if (window.NTU && typeof window.NTU.powerListsAsync === 'function') {
          powerListSeq++;
          window.NTU.powerListsAsync('room', 4, Number(bid), powerListSeq);
          return;
        }
        try {
          const r = JSON.parse(window.NTU.powerLists('room', 4, Number(bid)));
          if (!r.ok || !r.list.length) { room.innerHTML = '<option value="">没有房间</option>'; return; }
          room.innerHTML = opt(r.list, keepSel || '');
        } catch (e) { room.innerHTML = '<option value="">拉取失败</option>'; }
      };
      loadRooms(bld.value, cfg ? cfg.room : '');
      bld.onchange = () => loadRooms(bld.value, '');
      sheet.querySelector('#r-cancel').onclick = close;
      const payBtn = sheet.querySelector('#r-pay');
      if (payBtn) payBtn.onclick = () => { close(); openRechargeSheet(); };
      sheet.querySelector('#r-save').onclick = () => {
        const bid = Number(bld.value);
        const rid = Number(room.value);
        if (!bid || !rid) { toast('请选择楼栋和房间'); return; }
        const bname = bld.options[bld.selectedIndex].textContent;
        const rname = room.options[room.selectedIndex].textContent;
        state.data.power = { school: 4, building: bid, room: rid, label: '启秀校区 ' + bname + ' ' + rname };
        state.data.assets = state.data.assets || {};
        delete state.data.assets.power;
        state.data.assets.room = state.data.power.label;
        powerError = ''; powerBusy = false; pendingPowerCfg = null;
        save(); close(); renderAssets(); refreshPower();
      };
    });
  }

  /* ---------------- 充值壳 ---------------- */
  let rechargeSeq = 0;

  function openRechargeSheet() {
    const cfg = powerCfg();
    if (!cfg) { toast('先选宿舍'); return; }
    if (!window.NTU || typeof window.NTU.powerRecharge !== 'function') { toast('请在手机上使用'); return; }
    const def = '50';
    const preset = ['20', '30', '50', '100'];
    const chip = v => '<button class="chip' + (v === def ? ' on' : '') + '" data-amt="' + v + '">' + v + ' 元</button>';
    const payChip = v => '<button class="chip' + (v === '支付宝' ? ' on' : '') + '" data-pay="' + v + '">' + v + '</button>';
    const html = '<h3>充宿舍电费</h3>'
      + '<div class="hint">' + esc(cfg.label) + '</div>'
      + '<div class="row" style="margin-top:12px"><label>金额</label>'
      + '<input id="rc-amt" inputmode="decimal" value="' + def + '" placeholder="自己填"></div>'
      + '<div class="chips" id="rc-chips">' + preset.map(chip).join('') + '</div>'
      + '<div class="row" style="margin-top:2px"><label>支付</label>'
      + '<div class="chips" id="rc-pays" style="margin:0">' + ['微信', '支付宝'].map(payChip).join('') + '</div></div>'
      + '<div class="hint">付款由学校缴费平台完成，钱直接进学校账户。</div>'
      + '<div class="foot"><button class="btn ghost" id="rc-cancel">取消</button>'
      + '<button class="btn primary" id="rc-go" style="margin-left:auto">去付款</button></div>';

    openSheet(html, (sheet, close) => {
      const amtEl = sheet.querySelector('#rc-amt');
      let pay = '支付宝';
      const syncChips = () => {
        const v = String(amtEl.value || '').trim();
        sheet.querySelectorAll('#rc-chips .chip').forEach(x => x.classList.toggle('on', x.dataset.amt === v));
      };
      sheet.querySelectorAll('#rc-chips .chip').forEach(b => {
        b.onclick = () => {
          amtEl.value = b.dataset.amt;
          sheet.querySelectorAll('#rc-chips .chip').forEach(x => x.classList.toggle('on', x === b));
        };
      });
      amtEl.addEventListener('input', syncChips);
      sheet.querySelectorAll('#rc-pays .chip').forEach(b => {
        b.onclick = () => {
          pay = b.dataset.pay;
          sheet.querySelectorAll('#rc-pays .chip').forEach(x => x.classList.toggle('on', x === b));
        };
      });
      sheet.querySelector('#rc-cancel').onclick = close;
      sheet.querySelector('#rc-go').onclick = () => {
        const a = String(amtEl.value || '').trim();
        if (!/^\d+(\.\d{1,2})?$/.test(a) || Number(a) <= 0) { toast('金额填个数字'); return; }
        if (Number(a) > 1000) { toast('学校单笔上限 1000 元'); return; }
        const parts = String(cfg.label || '').split(' ');
        const bName = parts[1] || '';
        const rName = parts[2] || '';
        rechargeSeq++;
        close();
        try { window.NTU.powerRecharge(cfg.label, bName, rName, a, pay, rechargeSeq); }
        catch (e) { toast('打开充值页失败：' + e.message); }
      };
    });
  }

  function onPowerRechargeResult(requestId, ok, err) {
    if (Number(requestId) !== rechargeSeq) return;
    if (ok) { refreshPower(true); return; }
    if (err && err !== '已取消充值') toast(err);
  }

  function installLongPress(selector, handler) {
    const el = $(selector);
    if (!el) return;
    let timer = null;
    const start = () => {
      if (timer) clearTimeout(timer);
      timer = setTimeout(() => { timer = null; el.__lpFired = true; handler(); }, 550);
    };
    const cancel = () => { if (timer) { clearTimeout(timer); timer = null; } };
    el.addEventListener('touchstart', start, { passive: true });
    el.addEventListener('touchend', cancel);
    el.addEventListener('touchcancel', cancel);
    el.addEventListener('touchmove', cancel);
    el.addEventListener('mousedown', start);
    el.addEventListener('mouseup', cancel);
    el.addEventListener('mouseleave', cancel);
    el.addEventListener('click', e => {
      if (!el.__lpFired) return;
      el.__lpFired = false;
      e.stopImmediatePropagation();
      e.preventDefault();
    }, true);
  }

  /** 手动记录资产数值（校园卡余额 / 宿舍电量） */
  function editAsset(key) {
    const isPower = key === 'power';
    const cur = (state.data.assets && state.data.assets[key]) || {};
    const html = '<h3>' + (isPower ? '记录宿舍电量' : '记录校园卡余额') + '</h3>'
      + '<div class="row"><label>' + (isPower ? '剩余电量（度）' : '余额（元）') + '</label>'
      + '<input id="a-val" type="number" step="0.01" inputmode="decimal" value="' + (cur.v != null ? cur.v : '') + '" placeholder="例如 ' + (isPower ? '122.90' : '0.36') + '"></div>'
      + (isPower
        ? '<div class="row"><label>宿舍（校区 / 楼栋 / 房间）</label>'
          + '<input id="a-room" value="' + esc(powerCfg() ? powerCfg().label : ((state.data.assets && state.data.assets.room) || '')) + '"' + (powerCfg() ? ' readonly' : '') + '></div>'
        : '')
      + '<div class="hint">手动记录会明确标注时间；自动查询需先选择宿舍并登录缴费平台。手动数值不会作为实时结果。</div>'
      + '<div class="foot"><button class="btn ghost" id="a-cancel">取消</button>'
      + '<button class="btn primary" id="a-save" style="margin-left:auto">保存</button></div>';

    openSheet(html, (sheet, close) => {
      sheet.querySelector('#a-cancel').onclick = close;
      sheet.querySelector('#a-save').onclick = () => {
        const raw = sheet.querySelector('#a-val').value.trim();
        state.data.assets = state.data.assets || {};
        if (raw === '') {
          delete state.data.assets[key];
        } else {
          const value = Number(raw);
          if (!Number.isFinite(value) || value < 0) { toast('请输入有效的非负数值'); return; }
          state.data.assets[key] = { v: value, at: Date.now(), source: 'manual' };
        }
        if (isPower) {
          const room = sheet.querySelector('#a-room').value.trim();
          if (room) state.data.assets.room = room;
        }
        save();
        renderAssets();
        close();
        toast('已记录');
      };
    });
  }

  /** 校园卡统一读取：原生校园卡缓存 > 缴费平台抓取缓存 > 本地手动记录 */
  function currentWallet() {
    let result = (state.data.assets || {}).wallet || null;
    const consider = (value, at, source) => {
      if (!Number.isFinite(Number(value)) || Number(value) < 0) return;
      if (result && (result.at || 0) > (at || 0)) return;
      result = { v: Number(value), at: at || 0, source: source };
    };
    if (window.NTU && typeof window.NTU.ecardInfo === 'function') {
      try {
        const e = JSON.parse(window.NTU.ecardInfo());
        if (e && e.ok) consider(e.value, e.at, 'ecard');
      } catch (err) { /* 未绑定校园卡时忽略 */ }
    }
    if (window.NTU && typeof window.NTU.walletCached === 'function') {
      try {
        const cached = JSON.parse(window.NTU.walletCached());
        if (cached && cached.ok) consider(cached.value, cached.at, 'school');
      } catch (e) { /* 缓存不可用时保留本地记录 */ }
    }
    return result;
  }

  /** 首页资产卡渲染 */
  /** 校园卡余额：来自无障碍服务在今日校园里读到的文本（不联网、不 root） */
  function cardAutoInfo() {
    try { return (window.NTU && typeof window.NTU.cardAuto === 'function') ? JSON.parse(window.NTU.cardAuto()) : { ok: false }; }
    catch (e) { return { ok: false }; }
  }
  function renderCardAuto() {
    const i = cardAutoInfo();
    const num = document.getElementById('walletAutoNum');
    const sub = document.getElementById('walletAutoSub');
    const at = (t) => {
      if (!t) return '';
      const d = new Date(t);
      const p2 = (n) => String(n).padStart(2, '0');
      return p2(d.getMonth() + 1) + '-' + p2(d.getDate()) + ' ' + p2(d.getHours()) + ':' + p2(d.getMinutes());
    };
    if (num) num.textContent = (i && i.ok) ? '¥' + Number(i.value).toFixed(2) : '——';
    if (sub) sub.textContent = (i && i.ok)
      ? ((i.src || '今日校园') + '读数 · ' + at(i.at))
      : ((i && i.enabled) ? '权限已开，去今日校园看一眼校园卡'
        : '点这一行可一键开启无障碍，之后自动读数');

    // 无障碍开关条：没开才显示。开了就整条移除，不再占位。
    const bar = document.getElementById('btnEnableA11y');
    if (bar) {
      const on = !!(i && i.enabled);
      bar.classList.toggle('hidden', on);
    }
  }

  function renderAssets() {
    const a = state.data.assets || {};
    const set = (id, text) => { const el = $('#' + id); if (el) el.textContent = text; };
    const when = (o) => {
      if (!o || !o.at) return '';
      const d = new Date(o.at);
      const mm = String(d.getMonth() + 1).padStart(2, '0');
      const dd = String(d.getDate()).padStart(2, '0');
      const hh = String(d.getHours()).padStart(2, '0');
      const mi = String(d.getMinutes()).padStart(2, '0');
      return `${mm}-${dd} ${hh}:${mi}`;
    };
    const cfg = powerCfg();
    // 只认「学校刚查回来的这个房间」和「用户自己手动记的这条」；
    // 没选房间、房间对不上、来源不明的旧数据一律不显示。
    const p = (a.power && (
      a.power.source === 'school' ? (cfg && a.power.roomId === cfg.room)
      : a.power.source === 'manual' ? (cfg ? a.room === cfg.label : !!a.room)
      : false)) ? a.power : null;

    renderCardAuto();
    set('powerNum', p && Number.isFinite(Number(p.v)) ? Number(p.v).toFixed(2) + ' 度' : '——');
    const room = cfg ? cfg.label : (a.room || '尚未选择宿舍');
    const stamp = p && p.at ? (p.source === 'school' ? '学校更新于 ' : p.source === 'manual' ? '手动记录于 ' : '旧版记录于 ') + when(p) : '点开选择房间';
    set('powerSub', room + ' · ' + (powerBusy ? '查询中…' : powerError ? powerError + (p && p.at ? ' · ' + stamp : '') : stamp) + (cfg ? ' · 点卡刷新' : ''));
    // 校园洗衣：有剩余时间就显示，否则提示扫码
    const L = state.data.laundry;
    const leftMin = L && L.endAt ? Math.max(0, Math.round((L.endAt - Date.now()) / 60000)) : 0;
    set('laundrySub', leftMin > 0
      ? '预计剩余 ' + leftMin + ' 分钟' + (L.name ? ' · ' + L.name : '')
        + (laundryError ? ' · 更新失败' : '')
      : laundryBusy ? '正在查询订单…' : laundryError === 'NO_LOGIN'
        ? '点击登录校园生活' : laundryError ? '订单刷新失败 · 点击查看' : '点击进入 · 洗衣 洗澡 饮水');
  }

  /** 洗衣剩余时间：学校生活服务订单，失败保留预计结束时间并标出状态。 */
  let laundryBusy = false;
  let laundryError = '';
  function onLaundryResult(raw) {
    laundryBusy = false;
    let r;
    try { r = typeof raw === 'string' ? JSON.parse(raw) : raw; }
    catch (e) { r = { ok: false, error: 'BAD_RESPONSE' }; }
    if (!r || !r.ok || !Number.isFinite(Number(r.left))) {
      laundryError = r && r.error === 'NO_LOGIN' ? 'NO_LOGIN' : 'REFRESH_FAILED';
      renderAssets(); return;
    }
    laundryError = '';
    const mins = Math.max(0, Number(r.left));
    state.data.laundry = { endAt: mins > 0 ? Date.now() + mins * 60000 : 0, at: Date.now(), name: r.name || '' };
    save(); renderAssets();
  }
  function refreshLaundry(silent) {
    if (laundryBusy || !window.NTU ||
        (typeof window.NTU.laundryLeftAsync !== 'function' && typeof window.NTU.laundryLeft !== 'function')) return;
    laundryBusy = true; renderAssets();
    try {
      if (typeof window.NTU.laundryLeftAsync === 'function') window.NTU.laundryLeftAsync();
      else onLaundryResult(window.NTU.laundryLeft());
    } catch (e) { onLaundryResult({ ok: false, error: e.message }); }
  }

  /** 校园卡服务面板：查余额 / 充值 / 扫一扫，三个入口都直达 */
  /** 扫码结果：原地弹一条，不跳页面 */
  function onScan(payload) {
    const code = String(payload || '').trim();
    if (!code) return;
    const html = '<h3>扫到了</h3>'
      + '<div class="insight-row" style="margin-bottom:10px"><span>内容</span><b id="sc-code" style="max-width:62%;text-align:right;word-break:break-all">' + esc(code) + '</b></div>'
      + '<div class="hint">要启动设备再进设备页；不启动就点关闭，首页不会多出任何页面。</div>'
      + '<div class="foot"><button class="btn ghost" id="sc-close">关闭</button>'
      + '<button class="btn primary" id="sc-go" style="margin-left:auto">打开设备</button></div>';
    openSheet(html, (sheet, close) => {
      sheet.querySelector('#sc-close').onclick = close;
      sheet.querySelector('#sc-go').onclick = () => {
        close();
        if (window.NTU && typeof window.NTU.openLifeWithPayload === 'function') {
          window.NTU.openLifeWithPayload(code);
        } else {
          toast('请在手机上使用设备功能');
        }
      };
    });
  }

  /** 直接调起相机扫码（Android），不经过中间页面 */
  /** 直接调起相机扫码（Android），不经过中间页面；lifeTab 是原生页里落哪个 tab */
  function openScanner(lifeTab) {
    if (window.NTU && typeof window.NTU.openScan === 'function') { window.NTU.openScan(); return; }
    openLifeNative(lifeTab);
  }

  function openLifeNative(lifeTab) {
    if (window.NTU && typeof window.NTU.openLife === 'function') { window.NTU.openLife(lifeTab || ''); return; }
    switchView('life');
  }

  /** 供原生 onResume 调用：重读缓存并刷新卡片 */
  function refreshAssets() { renderAssets(); refreshPower(true); refreshLaundry(true); }

  /* ── 首次启动隐私政策同意 ───────────────────────────────
     商店硬要求：用户点「同意」之前，App 不得发起任何联网取数。
     所以 consentDone() 为 false 时 boot() 立刻返回，prefetchIdentity 等
     联网动作一律不执行；用户点同意后再跑一次 boot()。 */
  const CONSENT_KEY = 'kb_consent_v1';
  function consentDone() {
    try { return localStorage.getItem(CONSENT_KEY) === '1'; } catch (e) { return true; }
  }
  function markConsent() {
    try { localStorage.setItem(CONSENT_KEY, '1'); } catch (e) { }
  }
  function showConsentGate() {
    const gate = document.getElementById('consentGate');
    if (!gate) { markConsent(); boot(); return; }
    gate.classList.remove('hidden');
    const openDoc = (path) => {
      const url = 'https://xucheng.ccwu.cc' + path;
      if (window.NTU && typeof window.NTU.openCampus === 'function') {
        window.NTU.openCampus(url, path === '/privacy' ? '隐私政策' : '用户协议');
      } else {
        window.open(url, '_blank');
      }
    };
    const pv = document.getElementById('consentPrivacy');
    const tm = document.getElementById('consentTerms');
    if (pv) pv.onclick = (e) => { e.preventDefault(); openDoc('/privacy'); };
    if (tm) tm.onclick = (e) => { e.preventDefault(); openDoc('/terms'); };
    const agree = document.getElementById('consentAgree');
    const deny = document.getElementById('consentDeny');
    if (agree) agree.onclick = () => {
      markConsent();
      gate.classList.add('hidden');
      boot();
    };
    if (deny) deny.onclick = () => {
      toast('需要同意隐私政策才能使用医刻');
    };
  }

  function boot() {
    if (!consentDone()) { showConsentGate(); return; }
    load();
    // 身份码预热：后台把码取回来落盘，进「快递」页不用等网络（老板说读取慢）
    try { if (window.NTU && typeof window.NTU.prefetchIdentity === 'function') window.NTU.prefetchIdentity(); } catch (e) { }
    // 清除旧版自动塞入的样本；用户自己选择的房间和手动记录保持原样。
    const oldSampleAt = new Date('2026-12-09T22:05:00+08:00').getTime();
    if (!state.data.power && state.data.assets && state.data.assets.power &&
        state.data.assets.power.v === 59.120117 && state.data.assets.power.at === oldSampleAt) {
      delete state.data.assets.power;
        save();
    }
    state.today = new Date();
    state.week = Math.min(state.data.meta.totalWeeks || 20, Math.max(1, K.weekOf(state.today, K.parseDate(state.data.meta.termStart))));
    applyTheme(state.data.settings.theme || 'light');

    installSwipe();
    $('#weekPick').onclick = openWeekPicker;
    $('#btnToday').onclick = () => {
      state.week = Math.min(state.data.meta.totalWeeks || 20, Math.max(1, K.weekOf(new Date(), K.parseDate(state.data.meta.termStart))));
      state.today = new Date();
      renderAll(); toast('已回到本周');
    };
    bind('#btnAdd', () => openAddMenu());
    // 工具入口收进「长按问候」：设置/导出/诊断仍可用
    const brandEl = $('#greet');
    if (brandEl) {
      let pressTimer = null;
      const start = () => { pressTimer = setTimeout(openTools, 600); };
      const cancel = () => { if (pressTimer) { clearTimeout(pressTimer); pressTimer = null; } };
      brandEl.addEventListener('touchstart', start, { passive: true });
      brandEl.addEventListener('touchend', cancel);
      brandEl.addEventListener('touchcancel', cancel);
      brandEl.addEventListener('mousedown', start);
      brandEl.addEventListener('mouseup', cancel);
      brandEl.addEventListener('mouseleave', cancel);
    }
    bind('#btnImport', openImport);
    bindMore();
    bindJw();
    // 课表页顶栏的「教务导入」：与导入页/更多页同一个动作
    bind('#btnScheduleImport', () => triggerImport());
    bind('#btnExport', openExport);
    bind('#btnSettings', openSettings);
    { const search = $('#courseSearch'); if (search) search.oninput = renderCourseList; }
    document.querySelectorAll('[data-view]').forEach(b => {
      b.onclick = () => switchView(b.dataset.view);
    });
    // 重绘会替换「完整课表」节点；委托给稳定的首页卡片。
    const nextCard = $('#nextCard');
    if (nextCard) nextCard.addEventListener('click', e => {
      if (e.target.closest('[data-view="schedule"]')) switchView('schedule');
    });
    // 首页右上角：扫一扫直接拉起相机，不经过中间页
    // 首页扫一扫：只做设备扫码（洗衣/饮水）。校园卡付款要 openid，暂不提供入口。
    bind('#btnScan', () => openScanner());
    // 宿舍电量卡（校园卡余额入口已全部删除：openid 拿不到，接了也是死的）
    // 校园卡余额卡：点一下 = 校园卡付款。
    // 无障碍开着 → 自动点进扫一扫；没开也能用（只是少自动点那一步），不再逼你去设置页。
    // 校园卡余额卡：点一下 = 直达今日校园的「校园卡服务」页（那里有余额、付款码、消费记录）。
    // 之所以不再先点「扫一扫」：冷启动的首页没有扫一扫，只有「校园卡服务」入口，跳过去才是老板要的那一页。
    // 无障碍开关条：一键跳到系统无障碍设置并把本应用勾上（原生侧负责写 settings）。
    bind('#btnEnableA11y', (e) => {
      if (e && e.stopPropagation) e.stopPropagation();
      // 2.1.28：优先走原生「一键重开」——能写就直接写进设置，写不进去也会跳到无障碍列表
      if (window.NTU && typeof window.NTU.enableCardService === 'function') {
        try {
          const r = JSON.parse(window.NTU.enableCardService() || '{}');
          toast(r.written ? '已开启，返回后自动读数' : '在列表里打开「医刻 · 校园卡余额」');
        } catch (err) { toast('在列表里打开「医刻 · 校园卡余额」'); }
        return;
      }
      if (window.NTU && typeof window.NTU.openA11ySettings === 'function') {
        window.NTU.openA11ySettings();
        toast('勾选「医刻」即可，返回后自动读数');
      } else {
        toast('请到系统设置 → 无障碍 里开启');
      }
    });
    bind('#cardWalletAuto', () => {
      const i = cardAutoInfo();
      if (i.enabled && window.NTU && typeof window.NTU.openCpdailyCard === 'function') {
        // 2.1.42：跳过去就不再动。余额在后台顺带读，回来才更新，不弹不跳。
        toast('已跳到今日校园，回来就能看到新余额');
        window.NTU.openCpdailyCard();
        return;
      }
      if (window.NTU && typeof window.NTU.openCpdaily === 'function') {
        window.NTU.openCpdaily();
        toast('已打开今日校园，点「校园卡服务」就能看到那页');
        return;
      }
      toast('请在手机上使用');
    });

    // 宿舍电量卡：单击 = 立刻查一次（老板要的「点一下就出数」）。
    // 只有还没选过宿舍时才弹选择器；换宿舍走卡片里那句「更换」小字，不占单击。
    bind('#cardPower', () => {
      if (!powerCfg()) { openPower(); return; }
      if (powerBusy) return;
      refreshPower();
    });
    bind('#powerSwap', e => { e.stopPropagation(); openRoomPicker(); });
    // 首页「校园生活」：没登录先进登录页，登录完落在扫一扫；已登录直接进扫一扫
    bind('#cardLaundry', () => {
      const hasLife = window.NTU && typeof window.NTU.lifeLogged === 'function' && window.NTU.lifeLogged();
      if (!hasLife) {
        if (window.NTU && typeof window.NTU.openLife === 'function') { window.NTU.openLife('login'); return; }
        switchView('life'); return;
      }
      if (window.NTU && typeof window.NTU.openLife === 'function') { window.NTU.openLife(''); return; }
      switchView('life');
    });
    // 校园卡充值：缴费平台同一会话，能付款，不是查余额
    // 校园卡付款：由今日校园的扫一扫完成扣款，我们只负责一站直达（自动点掉它的「扫一扫」）
    bind('#btnCardPay', () => {
      const i = cardAutoInfo();
      if (!i.enabled) {
        if (window.NTU && typeof window.NTU.openCardSettings === 'function') window.NTU.openCardSettings();
        toast('先开启「医刻 · 校园卡余额」无障碍服务，再点这个按钮');
        return;
      }
      if (window.NTU && typeof window.NTU.openCpdailyScan === 'function') window.NTU.openCpdailyScan();
      else toast('请在手机上使用');
    });
    bind('#btnCardRecharge', () => openCampus(RECHARGE_PAGE, '校园卡充值'));
    // ── 快递页（2.0.81）──────────────────────────────────────────────
    // 以前这里只有一张静态说明卡，要看身份码必须点进原生取件页。
    // 现在进 Tab 直接铺「身份码 + 待取包裹」：数据走 NTU.pickupData 异步桥，
    // 条形码走 NTU.pickupBarcode 出 PNG；原生页只留作「登录 / 换号」入口。
    let expressSeq = 0;
    let expressBarSeq = 0;
    let expressBusy = false;
    let expressData = null;
    let expressAt = 0;

    function expressEl(id) { return document.getElementById(id); }

    function expressExplain(ret) {
      const r = String(ret || '');
      if (!r) return '淘宝没返回内容，点「刷新」重试。';
      if (r === 'NO_LOGIN') return '还没登录淘宝，点上面的按钮登录一次。';
      if (r.indexOf('RISK') >= 0 || r.indexOf('RGV587') >= 0 ||
          r.indexOf('TRAFFIC_LIMIT') >= 0 || r.indexOf('FAIL_BIZ_SYS_LIMIT') >= 0)
        return '触发淘宝风控：等 10 分钟或换个网络再试，别连点。';
      if (r.indexOf('SESSION_EXP') >= 0) return '淘宝登录已失效：点上面的按钮重新登录一次。';
      if (r.indexOf('TOKEN_') >= 0) return '票据刷新失败：点「刷新」再试一次。';
      if (r.indexOf('waybill-5026') >= 0 || r.indexOf('手淘用户不存在') >= 0)
        return '这个淘宝号在菜鸟驿站还没有档案：先在手机淘宝里打开一次「菜鸟驿站」，再回来刷新。';
      if (r.indexOf('API_NOT_FOUNDED') >= 0) return '接口名写错了（代码问题，不是登录问题）。';
      if (r.indexOf('NET:') === 0) return '网络请求失败：检查网络后点「刷新」。';
      if (r.indexOf('EX:') === 0) return '取码出错：' + r.slice(3);
      return r;
    }

    function requestExpress() {
      const login = expressEl('expressLogin');
      const card = expressEl('expressIdCard');
      const hint = expressEl('expressPkgHint');
      if (!(window.NTU && typeof window.NTU.pickupData === 'function')) {
        if (login) login.classList.remove('hidden');
        if (card) card.classList.add('hidden');
        if (hint) hint.textContent = '浏览器里没有菜鸟登录态，请在手机 App 内打开。';
        return;
      }
      if (expressBusy) return;
      expressBusy = true;
      expressSeq += 1;
      if (hint) hint.textContent = '正在读取身份码和包裹…';
      try {
        window.NTU.pickupData(expressSeq);
      } catch (e) {
        expressBusy = false;
        if (hint) hint.textContent = '取码失败：' + e.message;
      }
    }

    window.onPickupData = (id, raw) => {
      if (id !== expressSeq) return;            // 迟到的旧响应直接丢
      expressBusy = false;
      let d = null;
      try { d = typeof raw === 'string' ? JSON.parse(raw) : raw; } catch (e) { d = null; }
      if (!d) { const h = expressEl('expressPkgHint'); if (h) h.textContent = '返回内容无法解析，点「刷新」重试。'; return; }
      expressData = d;
      expressAt = d.at || Date.now();

      const logged = !!d.logged;
      const login = expressEl('expressLogin');
      const card = expressEl('expressIdCard');
      if (login) login.classList.toggle('hidden', logged);

      const code = String(d.code || '').trim();
      if (card) card.classList.toggle('hidden', !code);
      if (code) {
        const codeEl = expressEl('expressCode');
        if (codeEl) codeEl.textContent = code;
        const phoneEl = expressEl('expressPhone');
        if (phoneEl) {
          const masked = String(d.boundPhone || '');
          phoneEl.textContent = masked || (d.account ? d.account : '已认证账号');
        }
        const img = expressEl('expressBar');
        const cssW = Math.max(220, Math.round((img && img.parentElement ? img.parentElement.clientWidth : 0) || 300));
        const dpr = window.devicePixelRatio || 2;
        expressBarSeq += 1;
        try {
          window.NTU.pickupBarcode(code, Math.round(cssW * dpr), Math.round(64 * dpr), expressBarSeq);
        } catch (e) { }
      }

      const st = expressEl('expressStatus');
      if (st) {
        if (!logged) st.textContent = '还没登录淘宝，先登录一次。';
        else if (code) {
          const dt = new Date(d.at || Date.now());
          st.textContent = '身份码已刷新（' + ('0' + dt.getHours()).slice(-2) + ':' + ('0' + dt.getMinutes()).slice(-2) + '）。';
        }
        else if (d.error) st.textContent = '没取到身份码：' + expressExplain(d.error);
        else st.textContent = '正在读取身份码…';
      }

      const rows = Array.isArray(d.packages) ? d.packages : [];
      const box = expressEl('expressPkgs');
      const countEl = expressEl('expressCount');
      if (countEl) countEl.textContent = rows.length ? (rows.length + ' 件') : '';
      if (box) {
        box.innerHTML = '';
        if (!rows.length) {
          const empty = document.createElement('div');
          empty.className = 'express-empty';
          empty.textContent = logged ? '当前没有待取包裹。' : '登录后这里会列出还在驿站的包裹。';
          box.appendChild(empty);
        }
        rows.forEach(r => {
          const el = document.createElement('div');
          el.className = 'express-item';
          const pick = String(r.pickup || '').trim();
          el.innerHTML =
            '<div class="express-item-main">' +
              '<div class="express-item-name">' + esc(r.name || '包裹') + '</div>' +
              '<div class="express-item-station">' + esc(r.station || '菜鸟驿站') + '</div>' +
            '</div>' +
            (pick ? '<div class="express-item-pick"><span>取件码</span><strong>' + esc(pick) + '</strong></div>' : '');
          box.appendChild(el);
        });
      }
      const hint = expressEl('expressPkgHint');
      if (hint) {
        if (!logged) hint.textContent = '登录后这里会列出还在驿站的包裹。';
        else if (rows.length) hint.textContent = '共 ' + rows.length + ' 件在驿站，已取件的会自己消失。';
        else if (!code && d.error) hint.textContent = '没取到数据：' + expressExplain(d.error);
        else hint.textContent = '';
      }
    };

    window.onPickupBarcode = (id, url) => {
      if (id !== expressBarSeq) return;
      const img = expressEl('expressBar');
      if (!img) return;
      if (!url) { img.removeAttribute('src'); return; }
      img.src = url;
      img.style.width = '100%';
      img.style.height = 'auto';
    };

    const navExpress = $('#navExpress');
    if (navExpress) navExpress.onclick = () => {
      switchView('express');
      // 超过 60 秒就重取：身份码本来就会轮换，顺便把「刚登录回来」也接上。
      if (!expressData || Date.now() - expressAt > 60000) requestExpress();
    };
    bind('#btnExpressRefresh', () => requestExpress());
    bind('#btnExpressRefresh2', () => requestExpress());
    bind('#btnExpressEnlarge', () => {
      const src = (expressEl('expressBar') || {}).src;
      if (!src) { toast('还没有身份码，先点刷新'); return; }
      const zi = expressEl('expressZoomImg');
      if (zi) zi.src = src;
      const zc = expressEl('expressZoomCode');
      if (zc) zc.textContent = (expressData && expressData.code) || '';
      const z = expressEl('expressZoom');
      if (z) z.classList.remove('hidden');
    });
    bind('#btnExpressZoomClose', () => {
      const z = expressEl('expressZoom');
      if (z) z.classList.add('hidden');
    });
    bind('#btnExpressOpen', () => {
      if (window.NTU && typeof window.NTU.pickupLogin === 'function') window.NTU.pickupLogin();
      else if (window.NTU && typeof window.NTU.openPickup === 'function') window.NTU.openPickup();
      else toast('浏览器里没有菜鸟登录态，请在手机 App 内打开');
    });
    // 换号：只清淘宝槽的 Cookie（校园生活的登录态不动），再进登录页
    const switchAccount = () => {
      if (window.NTU && typeof window.NTU.pickupSwitch === 'function') {
        window.NTU.pickupSwitch();
        // 登录页是原生 Activity，回来时 onResume 会再预取一次；这里先把旧码淡掉提示一下
        const card = expressEl('expressIdCard');
        if (card) card.classList.add('hidden');
        const hint = expressEl('expressPkgHint');
        if (hint) hint.textContent = '已清掉这个淘宝号的登录态，正在打开登录页…';
        expressData = null;
        expressAt = 0;
      } else if (window.NTU && typeof window.NTU.pickupLogin === 'function') {
        window.NTU.pickupLogin();
      } else toast('浏览器里没有菜鸟登录态，请在手机 App 内打开');
    };
    bind('#btnExpressSwitch', switchAccount);
    // App 冷启动就预取一次，点进快递 Tab 时基本是秒显。
    if (window.NTU && typeof window.NTU.pickupData === 'function') setTimeout(requestExpress, 900);
    bind('#btnDiagnostics', () => download('课表-脱敏诊断.json', JSON.stringify(diagnostics(), null, 2), 'application/json'));
    bind('#btnInsight', openInsight);
    bind('#btnAllCourses', () => switchView('courses'));
    const btnJw = $('#btnJw');
    if (btnJw) {
      btnJw.classList.remove('hidden');
      btnJw.onclick = () => triggerImport();
    }
    // 校园生活：Android 版点底部 Tab 直接打开原生页；浏览器版进说明页
    const nativeLife = window.NTU && typeof window.NTU.openLife === 'function';
    const navLife = $('#navLife');
    if (navLife) navLife.addEventListener('click', () => {
      if (nativeLife) { window.NTU.openLife('account'); return; }
      switchView('life');
    });
    const btnLifeOpen = $('#btnLifeOpen');
    if (btnLifeOpen) btnLifeOpen.addEventListener('click', () => {
      if (nativeLife) window.NTU.openLife('');
      else toast('请在手机上打开本应用使用校园生活');
    });
    bind('#btnTheme', () => {
      applyTheme(state.data.settings.theme === 'auto' ? 'light' : (state.data.settings.theme === 'dark' ? 'auto' : 'dark'));
      save();
    });
    window.addEventListener('resize', () => { scheduleFrame(); });
    renderAll();
    switchView('home');
    // 选定房间后打开首页查询；停留首页期间每 5 分钟更新一次
    bindJwGrid();
    // 校园卡余额：只在用户自己点「校园卡余额」时读一次（2.1.36 起）。
    // 以前这里有个 60 秒轮询，读数超过 8 分钟就自动跳今日校园 —— 那是「为了读取而读取」，
    // 会在用户正用别的东西时把手机抢走。已删除。
    setTimeout(() => refreshPower(true), 600);
    setTimeout(() => refreshLaundry(true), 900);
    setTimeout(() => renderAssets(), 400);   // 读一次校园卡缓存
    setInterval(() => { if (!document.hidden && state.view === 'home') { refreshPower(true); refreshLaundry(true); } }, 5 * 60 * 1000);
    // 回到前台就刷一次，保证看到的是最新电量与洗衣剩余
    document.addEventListener('visibilitychange', () => {
      if (document.hidden || state.view !== 'home') return;
      if (typeof pendingPowerPicker !== 'undefined' && pendingPowerPicker) {
        pendingPowerPicker = false;
        setTimeout(() => { if (powerCfg()) refreshPower(true); }, 500);
        return;
      }
      refreshPower(true); refreshLaundry(true);
    });
    // 洗衣倒计时：每分钟重算显示（本地推算，不重复请求）
    setInterval(() => { if (state.data.laundry && state.data.laundry.endAt) renderAssets(); }, 60 * 1000);
    // 定时器句柄留一手：Activity 重建时页面被销毁，防止多条定时器并行跑
    timers.push(setInterval(tick, 20000));
    // 页面隐藏超过 2 分钟就丢回前台重算一次（手机常把定时器冻住，时间会飘）
    document.addEventListener('visibilitychange', function () {
      if (!document.hidden && Date.now() - lastVisible > 120000) { lastVisible = Date.now(); tick(); }
      if (!document.hidden) lastVisible = Date.now();
    });

    if ('serviceWorker' in navigator && location.protocol !== 'file:') {
      navigator.serviceWorker.register('sw.js').catch(() => {});
    }
    // 返回键：优先关抽屉，其次回到课表 Tab，都没有才让原生退出
    function handleBack() {
      const sheet = document.querySelector('#sheetHost .sheet-mask');
      if (sheet) { closeSheet(); return 'closed-sheet'; }
      if (JW_VIEWS.indexOf(state.view) >= 0) { switchView('home'); return 'back-to-home'; }
      if (state.view !== 'schedule') { switchView('schedule'); return 'back-to-schedule'; }
      return 'exit';
    }
    window.__KB_APP__ = { state, renderAll, renderAssets, refreshAssets, refreshPower, onPowerResult, onPowerListsResult,
    openPower, openPowerLogin, onPowerLoginResult, onPowerAlive, openRechargeSheet, onPowerRechargeResult, refreshLaundry, onLaundryResult, onScan, importText, previewImport, diagnostics, save, switchView, weekInsights, openInsight, handleBack,
    openJw, jwLoad, onJwData, onJwReset, openJwUnified, jwWarmup, renderJwGrid, bindJwGrid };
  }

  if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', boot);
  else boot();
})();
