/* 医刻 · 教务数据适配器（成绩 / 考试 / 空教室）
 *
 * 第一性：教务 = tdjw.ntu.edu.cn 同一域下一组需要会话 Cookie 的 HTTP 接口。
 * Cookie 存在 WebView 的 CookieManager 里，所有 WebView 共享。所以这里不自建 HTTP
 * 客户端、不存密码：在隐藏 WebView 里用同源 fetch 读数据；只有会话失效时才由登录壳
 * 走一次统一身份认证（authserver），登录完 Cookie 就落进同一个 CookieManager。
 *
 * 纯解析函数同时导出给 node:test，用 tests/fixtures 里的真实响应跑回归。
 */
(function (root) {
  'use strict';

  function text(v) { return v == null ? '' : String(v).trim(); }
  function num(v) {
    var s = text(v).replace(/[^\d.\-]/g, '');
    if (!s || s === '-' || s === '.') return null;
    var n = parseFloat(s);
    return isNaN(n) ? null : n;
  }
  function int(v) { var n = parseInt(text(v), 10); return isNaN(n) ? 0 : n; }
  function pad2(n) { return (n < 10 ? '0' : '') + n; }

  var api = {};

  /* ══════════ 学期 ══════════ */
  // 与 ImportActivity 同口径：9 月–次年 1 月 = 第 1 学期（xqm=3），2–8 月 = 第 2 学期（xqm=12）
  api.currentTerm = function (now) {
    var d = now || new Date();
    var m = d.getMonth() + 1, y = d.getFullYear();
    var year = m < 9 ? y - 1 : y;
    var code = (m >= 9 || m === 1) ? '3' : '12';
    return { year: year, code: code, key: year + '-' + code, label: api.termLabel(year, code) };
  };
  api.termLabel = function (year, code) {
    var y = parseInt(year, 10);
    if (!y) return '';
    return y + '–' + (y + 1) + ' 学年 第' + (String(code) === '3' ? 1 : 2) + '学期';
  };

  /* ══════════ 成绩 ══════════ */
  api.parseGrades = function (raw) {
    var items = rows(raw);
    var out = [], byTerm = {}, order = [];
    items.forEach(function (r) {
      if (!r || typeof r !== 'object') return;
      var name = text(r.kcmc) || text(r.kcxzmc);
      if (!name) return;
      var credit = num(r.xf), point = num(r.jd), score = num(r.bfzcj);
      var t = termOf(r);
      var item = {
        name: name,
        code: text(r.kch) || text(r.kch_id),
        teacher: text(r.jsxm),
        credit: credit == null ? 0 : credit,
        point: point,
        score: score,
        scoreText: text(r.cj) || (score == null ? '' : String(score)),
        kind: text(r.kclbmc),
        nature: text(r.kcxzmc),
        assess: text(r.khfsmc),
        dept: text(r.kkbmmc),
        className: text(r.jxbmc),
        term: t.key,
        termLabel: t.label
      };
      out.push(item);
      if (!byTerm[t.key]) { byTerm[t.key] = { key: t.key, label: t.label, items: [] }; order.push(t.key); }
      byTerm[t.key].items.push(item);
    });
    order.sort(function (a, b) { return a < b ? 1 : (a > b ? -1 : 0); }); // 新学期在前
    var terms = order.map(function (k) { return summarize(byTerm[k]); });
    var total = summarize({ key: 'all', label: '全部学期', items: out });
    total.gpa = null; // 跨学期绩点没有意义，只留学分/门数/及格数
    return { count: out.length, terms: terms, total: total };
  };

  function termOf(r) {
    var year = text(r.xnm);
    if (!year) {
      var m = /(\d{4})/.exec(text(r.xnmmc));
      if (m) year = m[1];
    }
    var code = text(r.xqm);
    if (!code) {
      var q = text(r.xqmmc);
      if (q === '1' || /第\s*1/.test(q)) code = '3';
      else if (q === '2' || /第\s*2/.test(q)) code = '12';
    }
    if (!year) return { key: 'unknown', label: '未标注学期' };
    if (!code) return { key: year, label: api.termLabel(year, '') };
    return { key: year + '-' + code, label: api.termLabel(year, code) };
  }

  function summarize(t) {
    var credits = 0, weighted = 0, scored = 0, scoreSum = 0, passed = 0, failed = 0;
    t.items.forEach(function (it) {
      if (it.credit > 0) {
        credits += it.credit;
        if (it.point != null) weighted += it.point * it.credit;
      }
      if (it.score != null) {
        scored++; scoreSum += it.score;
        if (it.score >= 60) passed++; else failed++;
      } else if (it.point != null) {
        if (it.point > 0) passed++; else failed++;
      }
    });
    return {
      key: t.key, label: t.label, items: t.items, count: t.items.length,
      credits: Math.round(credits * 100) / 100,
      gpa: credits > 0 ? Math.round(weighted / credits * 100) / 100 : null,
      avg: scored > 0 ? Math.round(scoreSum / scored * 10) / 10 : null,
      passed: passed, failed: failed
    };
  }

  /* ══════════ 考试 ══════════ */
  api.parseExams = function (raw) {
    var items = rows(raw);
    var out = [];
    items.forEach(function (r) {
      if (!r || typeof r !== 'object') return;
      var name = text(r.kcmc);
      if (!name) return;
      var when = api.parseExamTime(r.kssj);
      out.push({
        name: name,
        exam: text(r.ksmc),
        date: when.date,
        start: when.start,
        end: when.end,
        timeText: when.text,
        room: text(r.cdmc),
        campus: text(r.cdxqmc) || text(r.xqmc),
        seat: text(r.zwh),
        teacher: teacherList(r.jsxx) || text(r.xm),
        className: text(r.jxbmc),
        way: text(r.khfs),
        credit: num(r.xf)
      });
    });
    out.sort(function (a, b) {
      if (a.date === b.date) return (a.start || '').localeCompare(b.start || '');
      if (!a.date) return 1;
      if (!b.date) return -1;
      return a.date < b.date ? -1 : 1;
    });
    return { count: out.length, items: out };
  };

  // "2027-01-04(13:30-15:30)" / "2027-01-04 13:30-15:30" / "2027-01-04"
  api.parseExamTime = function (raw) {
    var s = text(raw);
    if (!s) return { date: '', start: '', end: '', text: '' };
    var m = /(\d{4}-\d{2}-\d{2})/.exec(s);
    var date = m ? m[1] : '';
    var t = /(\d{1,2}:\d{2})\s*[-~—至]\s*(\d{1,2}:\d{2})/.exec(s);
    return {
      date: date,
      start: t ? pad2(+t[1].split(':')[0]) + ':' + t[1].split(':')[1] : '',
      end: t ? pad2(+t[2].split(':')[0]) + ':' + t[2].split(':')[1] : '',
      text: s
    };
  };

  // "2025109/孙全威;2001065/王亚玲" -> "孙全威、王亚玲"
  function teacherList(raw) {
    var s = text(raw);
    if (!s) return '';
    return s.split(/[;；]/).map(function (p) {
      var i = p.indexOf('/');
      return text(i >= 0 ? p.slice(i + 1) : p);
    }).filter(Boolean).join('、');
  }

  /* ══════════ 空教室 ══════════ */
  // 正方返回「该时段有排课记录的教室全集」，sfkjy=否 才是能借的空教室。
  api.ROOM_FIELDS = ['xqh_id', 'xnm', 'xqm', 'cdlb_id', 'cdejlb_id', 'qszws', 'jszws', 'cdmc',
    'cd_id', 'lh', 'jyfs', 'cdjylx', 'zysx', 'sflb', 'hbsl', 'bbsl', 'sfyzz', 'sfjtjs',
    'tjsl', 'tymbsl', 'yczb', 'zws', 'sfbhkc', 'kszws1', 'sfkpk', 'zcd', 'xqj', 'jcd', 'gnmkdm'];

  api.weekMask = function (week) {
    var w = Math.min(40, Math.max(1, parseInt(week, 10) || 1));
    return Math.pow(2, w - 1);
  };
  api.periodMask = function (list) {
    var mask = 0;
    (list || []).forEach(function (p) {
      var n = parseInt(p, 10);
      if (n >= 1 && n <= 12) mask += Math.pow(2, n - 1);
    });
    return mask;
  };

  api.roomBody = function (p) {
    p = p || {};
    var term = api.currentTerm();
    var days = (p.days && p.days.length ? p.days : [1]);
    var periods = (p.periods && p.periods.length ? p.periods : [1, 2, 3, 4]);
    var values = {
      xqh_id: text(p.campus) || '2',
      xnm: text(p.year) || String(term.year),
      xqm: text(p.term) || term.code,
      cdlb_id: text(p.category),
      cdejlb_id: '',
      qszws: p.minSeats ? String(p.minSeats) : '',
      jszws: '',
      cdmc: text(p.keyword),
      cd_id: '',
      lh: text(p.floor),
      jyfs: '0',
      cdjylx: '',
      zysx: '', sflb: '', hbsl: '', bbsl: '', sfyzz: '', sfjtjs: '', tjsl: '', tymbsl: '',
      yczb: '', zws: '', sfbhkc: '', kszws1: '',
      sfkpk: '',
      zcd: String(api.weekMask(p.week || 1)),
      xqj: days.join(','),
      jcd: String(api.periodMask(periods)),
      gnmkdm: 'N2155'
    };
    return api.ROOM_FIELDS.map(function (k) {
      return encodeURIComponent(k) + '=' + encodeURIComponent(values[k] == null ? '' : values[k]);
    }).join('&');
  };

  /* 接口语义（2026-12 实测，114 间教室逐节对比确认）：
     ① 返回集合本身就是「该时段空闲」的教室 —— 周一1节114 → 1-2节113 → 全天95，
        逐节递减且真包含，说明服务端已按 zcd/xqj/jcd 过滤过占用；
        多天多节取的是交集（周一∩周二 99 间 == xqj=1,2 的 99 间，已验相等）。
     ② sfkjy = 是否可借用，是房间的静态属性，同一房间跨 7 个节次取值恒定、零变化。
        所以不能再拿它当"占用"用 —— 反过来筛，留下的全是借不了的实验室。
     ③ 正确筛法：只留 sfkjy=='是'（可借用），并踢掉 cdlbmc=='虚拟场地'
        （"具体地点以学院教务发布为准-1" 这类占位行，不是真房间）。 */
  var VIRTUAL_CATEGORY = '虚拟场地';

  api.parseRooms = function (raw, opts) {
    opts = opts || {};
    var items = rows(raw);
    var free = [], scanned = 0;
    items.forEach(function (r) {
      if (!r || typeof r !== 'object') return;
      var room = text(r.cdmc);
      if (!room) return;
      scanned++;
      var flag = text(r.sfkjy);
      if (flag && flag !== '是') return;          // 明确标了不可借用，跳过
      if (text(r.cdlbmc) === VIRTUAL_CATEGORY) return;   // 虚拟场地占位行
      free.push({
        room: room,
        code: text(r.cdbh),
        building: text(r.jxlmc),
        floor: text(r.lh),
        campus: text(r.xqmc),
        category: text(r.cdlbmc),
        seats: int(r.zws),
        seatList: text(r.kszws1)
      });
    });
    free.sort(function (a, b) {
      var ab = a.campus + a.building, bb = b.campus + b.building;
      if (ab !== bb) return ab.localeCompare(bb);
      if (a.floor !== b.floor) return a.floor.localeCompare(b.floor);
      return a.room.localeCompare(b.room, 'zh');
    });
    return { count: free.length, scanned: scanned, items: free };
  };

  /* ══════════ 通用 ══════════ */
  // 正方把数组放在 items/rows/datas 任一处；只取第一层数组
  function rows(raw) {
    if (!raw) return [];
    if (Array.isArray(raw)) return raw;
    if (typeof raw !== 'object') return [];
    var keys = ['items', 'rows', 'datas', 'data', 'list'];
    for (var i = 0; i < keys.length; i++) if (Array.isArray(raw[keys[i]])) return raw[keys[i]];
    var ks = Object.keys(raw);
    for (var j = 0; j < ks.length; j++) if (Array.isArray(raw[ks[j]])) return raw[ks[j]];
    return [];
  }
  api.rows = rows;

  /* ══════════ 导出 ══════════ */
  if (typeof module === 'object' && module.exports) { module.exports = api; return; }
  root.__KB_JW_DATA__ = api;

  /* 以下只在 tdjw.ntu.edu.cn 的文档里生效：给原生壳提供入口 */
  if (!root.location || root.location.hostname !== 'tdjw.ntu.edu.cn') return;
  root.__KB_JW_READY__ = true;

  /* 两条腿回传：
     ① 写 window.__KB_JW_OUT__ —— 原生侧轮询它，最可靠；
     ② prompt 快速通道 —— 通了就不用等轮询，不通也不影响结果。
     真机实测 onJsPrompt 在这个教务页面上会丢消息，所以不能再把它当唯一出口。 */
  /* 埋点：每一步都写一条，真机上靠它定位卡点 */
  function step(msg) {
    try {
      root.__KB_JW_STEPS__ = root.__KB_JW_STEPS__ || [];
      root.__KB_JW_STEPS__.push(msg);
      if (root.__KB_JW_STEPS__.length > 40) root.__KB_JW_STEPS__.shift();
    } catch (e) { }
    try { root.prompt('__KB_JW_STEP__' + msg); } catch (e) { }
  }

  function emit(tag, payload) {
    var text = '';
    try { text = JSON.stringify(payload); } catch (e) { text = '{"ok":false,"error":"EMIT_STRINGIFY"}'; }
    try {
      if (tag === '__KB_JW__' && payload && payload.seq != null) {
        root.__KB_JW_OUT__ = root.__KB_JW_OUT__ || {};
        root.__KB_JW_OUT__[payload.seq] = text;
        root.__KB_JW_LAST__ = text;
      } else {
        root.__KB_JW_LAST__ = tag + text;
      }
    } catch (e) { }
    try { root.prompt(tag + text); } catch (e) { }
  }

  /* 正方每个页面都会把 CSRF 令牌写进全局变量或内联脚本：
     query 类接口不带它会被打回登录页 / 错误页，这是"登录成功却取不到数"的头号原因。 */
  var _csrf = '';
  function csrf() {
    if (_csrf) return _csrf;
    try {
      if (root.csrftoken) return (_csrf = String(root.csrftoken));
      if (root.__CSRF__) return (_csrf = String(root.__CSRF__));
      var html = (root.document && root.document.documentElement)
        ? root.document.documentElement.innerHTML : '';
      var m = /csrftoken\s*[=:]\s*["']([A-Za-z0-9_\-]{8,})["']/i.exec(html || '')
        || /name=["']csrftoken["'][^>]*value=["']([A-Za-z0-9_\-]{8,})["']/i.exec(html || '');
      if (m) return (_csrf = m[1]);
    } catch (e) { }
    return '';
  }
  api.csrf = csrf;

  function post(path, body) {
    var controller = new AbortController();
    var timer = setTimeout(function () { controller.abort(); }, 20000);
    var tok = csrf();
    var payload = body || '';
    if (tok && payload.indexOf('csrftoken=') < 0) payload += '&csrftoken=' + encodeURIComponent(tok);
    step('post ' + path.split('?')[0] + ' csrf=' + (tok ? tok.slice(0, 6) : 'NONE') + ' len=' + payload.length);
    return fetch('/jwglxt/' + path, {
      method: 'POST',
      credentials: 'same-origin',
      signal: controller.signal,
      headers: {
        'Content-Type': 'application/x-www-form-urlencoded;charset=UTF-8',
        'X-Requested-With': 'XMLHttpRequest',
        'Accept': 'application/json, text/javascript, */*; q=0.01'
      },
      body: payload
    }).then(function (r) {
      step('resp ' + r.status + ' ' + (r.url || '').split('?')[0]);
      // 901 是正方系的"未登录"专用状态码；401/403 与跳认证页同理
      if (r.status === 901 || r.status === 401 || r.status === 403 || /authserver/.test(r.url)) {
        step('auth-like status=' + r.status + ' url=' + (r.url || '').slice(0, 80));
        throw new Error('NO_LOGIN');
      }      if (!r.ok) throw new Error('学校接口 HTTP ' + r.status);
      return r.text();
    }).then(function (t) {
      var s = (t || '').trim();
      var c = s.charAt(0);
      if (c === '{' || c === '[') return JSON.parse(s);
      // 空体：正方会话失效时的典型返回
      if (!s) throw new Error('NO_LOGIN');
      // HTML：只有确实像登录页才算会话失效，其余当格式错误报出来，别把登录页循环当解法
      var low = s.toLowerCase();
      if (low.indexOf('authserver') >= 0 || low.indexOf('id="username"') >= 0
        || low.indexOf("id='username'") >= 0 || low.indexOf('统一身份认证') >= 0) throw new Error('NO_LOGIN');
      step('body ' + low.replace(/\s+/g, ' ').slice(0, 150));
      throw new Error('BAD_BODY ' + s.length + 'B ' + s.replace(/\s+/g, ' ').slice(0, 160));
    }).catch(function (e) {
      step('ERR ' + (e && e.name) + ' ' + (e && e.message));
      if (e && e.name === 'AbortError') throw new Error('学校接口超时，请稍后重试');
      throw e;
    }).then(function (v) { clearTimeout(timer); return v; }, function (e) { clearTimeout(timer); throw e; });
  }

  var TERM_BODY = 'xnm=&xqm=';

  /* 空教室查询端点不是写死的常量：正方每个学校/版本的文件名不同
     （南通大学这版是 cdjy_cxKxcdlb.html）。硬编码一次就错一次，
     所以先取一次页面，从 searchForm 的 action 里读真名，读不到才用兜底名。 */
  function roomEntry() {
    var fallback = 'cdjy/cdjy_cxKxcdlb.html';
    return fetch('/jwglxt/' + fallback + '?gnmkdm=N2155', { credentials: 'same-origin' })
      .then(function (r) {
        if (r.status === 901 || r.status === 401 || r.status === 403 || /authserver/.test(r.url)) throw new Error('NO_LOGIN');
        if (!r.ok) throw new Error('学校接口 HTTP ' + r.status);
        return r.text();
      })
      .then(function (html) {
        var a = /<form[^>]*id=["']searchForm["'][^>]*>/i.exec(html || '')
          || /<form[^>]*action=["'][^"']*cdjy[^"']*["'][^>]*>/i.exec(html || '');
        var act = a ? /action=["']([^"']+)["']/i.exec(a[0]) : null;
        var tok = /name=["']csrftoken["'][^>]*value=["']([^"']+)["']/i.exec(html || '');
        if (tok) _csrf = tok[1];
        if (!act) return fallback;
        var p = act[1].replace(/^https?:\/\/[^/]+/i, '').replace(/^\/?jwglxt\//i, '').replace(/^\//, '');
        return p || fallback;
      })
      .catch(function (e) {
        if (e && e.message === 'NO_LOGIN') throw e;
        return fallback;                       // 页面取不到就按已知名试一次
      });
  }

  function queryPath(path, qs) {
    return path + (path.indexOf('?') >= 0 ? '&' : '?') + qs;
  }

  /* 正方 jqGrid 分页参数名带前缀（见 jquery.jqgrid.settings.js 的 BaseJqGrid.prmNames）：
     rows→queryModel.showCount、page→queryModel.currentPage。
     不传就按默认 10 条分页（实测 totalResult=114 / totalPage=12，只回 10 条），
     这才是"空教室只出来几个"的另一半原因。 */
  var PAGE_QS = 'queryModel.showCount=500&queryModel.currentPage=1';

  /* 原生调用：__KB_JW_RUN__('grades'|'exams'|'rooms', {seq:1,...}) */
  root.__KB_JW_OUT__ = root.__KB_JW_OUT__ || {};
  root.__KB_JW_READY__ = true;

  root.__KB_JW_RUN__ = function (kind, params) {
    var req = {};
    try { req = typeof params === 'string' ? (params ? JSON.parse(params) : {}) : (params || {}); }
    catch (e) { req = {}; }
    var seq = req.seq || 0;
    step('RUN kind=' + kind + ' seq=' + seq);
    try {
      var base = (typeof __KB_JW_BASE__ === 'object' && __KB_JW_BASE__ && __KB_JW_BASE__.baseUrl)
        ? String(__KB_JW_BASE__.baseUrl()) : 'none';
      step('base ' + base);
    } catch (e) { step('base ERR ' + e); }
    var job;
    if (kind === 'grades') {
      job = post('cjcx/cjcx_cxDgXscj.html?doType=query&gnmkdm=N305005', TERM_BODY)
        .then(function (raw) { return api.parseGrades(raw); });
    } else if (kind === 'exams') {
      job = post('kwgl/kscx_cxXsksxxIndex.html?doType=query&gnmkdm=N358105', TERM_BODY)
        .then(function (raw) { return api.parseExams(raw); });
    } else if (kind === 'rooms') {
      job = roomEntry().then(function (path) {
        return post(queryPath(path, 'doType=query&gnmkdm=N2155&' + PAGE_QS), api.roomBody(req));
      }).then(function (raw) { return api.parseRooms(raw, req); });
    } else {
      job = Promise.reject(new Error('未知数据类型 ' + kind));
    }
    job.then(function (data) {
      step('DONE kind=' + kind + ' seq=' + seq);
      emit('__KB_JW__', { seq: seq, kind: kind, ok: true, data: data });
    }, function (e) {
      emit('__KB_JW__', { seq: seq, kind: kind, ok: false, error: (e && e.message) ? e.message : String(e) });
    });
  };

  /* 会话探针：能拿到 /jwglxt/ 下任意页面就说明 Cookie 还活着 */
  root.__KB_JW_ALIVE__ = function () {
    return fetch('/jwglxt/xtgl/index_initMenu.html', { credentials: 'same-origin' })
      .then(function (r) {
        if (r.status === 401 || r.status === 403 || /authserver/.test(r.url)) return false;
        return r.ok;
      }).catch(function () { return false; });
  };
})(typeof globalThis !== 'undefined' ? globalThis : this);
