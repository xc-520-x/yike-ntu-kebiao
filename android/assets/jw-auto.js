/** Passive course-response observer. Re-injection is idempotent; never issues requests. */
(function () {
  'use strict';
  if (window.__KB_OBSERVER__ && window.__KB_OBSERVER__.version === 3) return;
  var cache = window.__KB_CAPTURE__;
  if (!Array.isArray(cache)) cache = window.__KB_CAPTURE__ = [];
  var stats = { responses: 0, rejected: 0, errors: 0, truncated: 0 };
  var own = Object.prototype.hasOwnProperty;
  function field(o, keys) { for (var i=0;i<keys.length;i++) if(own.call(o,keys[i]) && o[keys[i]] !== null && o[keys[i]] !== '') return o[keys[i]]; return ''; }
  function str(v) { return typeof v === 'string' || typeof v === 'number' ? String(v).trim() : ''; }
  function period(v) {
    var s=str(v), m=/^\(?\s*(\d{1,2})\s*(?:[-~—至到,，]\s*(\d{1,2}))?\s*\)?(?:节)?$/.exec(s);
    if(!m)return null;var a=+m[1],b=+(m[2]||m[1]); return a>=1&&a<=30&&b>=a&&b<=30?{start:a,span:b-a+1}:null;
  }
  function normalize(o, source) {
    if(!o || typeof o !== 'object' || Array.isArray(o)) return null;
    var name=str(field(o,['kcmc','KCM','KCMC']));
    if(!name)return null;
    // A course name alone (e.g. a grade record) never establishes a meeting.
    var dayText=str(field(o,['xqj','xq','XQ','XQJ'])), day=+dayText;
    var dm=/(?:星期|周)([一二三四五六日天1-7])/.exec(dayText);
    if(dm)day={'一':1,'二':2,'三':3,'四':4,'五':5,'六':6,'日':7,'天':7}[dm[1]]||+dm[1];
    var p=null, periodKeys=['jcs','JCS','jcor','jc','JC','sksj','SKSJ'];
    for(var pi=0;pi<periodKeys.length&&!p;pi++)p=period(o[periodKeys[pi]]);
    if(!p){var first=field(o,['KSJC','ksjc']),last=field(o,['JSJC','jsjc']);p=period(str(first)+(last!==''?'-'+str(last):''));}
    var weeks=field(o,['zcd','zc','SKZC','ZCD','ZC']);
    if(Array.isArray(weeks) && !weeks.reduce(function(invalid,v){return invalid||!/^\d{1,2}$/.test(String(v));},false)) weeks=weeks.join(',')+'周';
    else weeks=str(weeks);
    if(!(day>=1&&day<=7&&Math.floor(day)===day&&p&&/\d/.test(weeks))) return null;
    // Preserve the provider's week expression; validate range rather than invent all weeks.
    if(!/^\s*[\d\s,，、\-~—至到周单双()（）\[\]]+\s*$/.test(weeks)) return null;
    var nums=weeks.match(/\d+/g)||[];if(nums.reduce(function(invalid,n){return invalid||+n<1||+n>60;},false))return null;
    return {name:name,teacher:str(field(o,['jzgxm','jsxm','xm','SKJS','JZGXM','JSXM'])),room:str(field(o,['cdmc','jxcdmc','jsmc','JASMC','CDMC'])),day:day,start:p.start,span:p.span,weeks:weeks,note:'',rawText:JSON.stringify({name:name,day:day,start:p.start,span:p.span,weeks:weeks}),unknown:[],captureSource:source||'json'};
  }
  function key(c){return JSON.stringify([c.name,c.teacher,c.room,c.day,c.start,c.span,c.weeks]);}
  function ingest(data,source){
    var visited=[],nodes=0,added=0;
    function walk(o,depth){
      if(!o||typeof o!=='object'||depth>12)return;
      if(++nodes>20000){stats.truncated++;return;}
      if(visited.indexOf(o)>=0)return;visited.push(o);
      if(o.xsxx && typeof o.xsxx==='object'){
        var y=str(field(o.xsxx,['XNM','xnm'])),q=str(field(o.xsxx,['XQM','xqm']));
        if(/^\d{4}$/.test(y)&&/^(3|12|16)$/.test(q)){api.meta=api.meta||{};api.meta.term=y+'-'+(+y+1)+' 学年 第 '+({'3':1,'12':2,'16':3}[q])+' 学期';}
      }
      if(str(o.zs)==='1' && /^\d{4}-\d{2}-\d{2}\//.test(str(o.rq))){api.meta=api.meta||{};api.meta.termStart=str(o.rq).slice(0,10);}
      var c=normalize(o,source);if(!c && (own.call(o,'kcmc')||own.call(o,'KCM')||own.call(o,'KCMC')))stats.rejected++;
      if(c){var k=key(c);if(!cache.reduce(function(found,x){return found||key(x)===k;},false)){if(cache.length<5000){cache.push(c);added++;}else stats.truncated++;}}
      // Recurse response JSON only, never window, credentials, or arbitrary page objects.
      Object.keys(o).forEach(function(k){var v=o[k];if(v&&typeof v==='object')walk(v,depth+1);});
    }
    try{if(typeof data==='string'){if(data.length>5000000){stats.truncated++;return 0;}data=JSON.parse(data);}walk(data,0);}catch(e){stats.errors++;}
    return added;
  }
  var api=window.__KB_OBSERVER__={version:3,ingest:ingest,normalize:normalize,stats:stats};
  if(typeof window.fetch==='function'){
    var originalFetch=window.fetch;
    window.fetch=function(){return originalFetch.apply(this,arguments).then(function(response){
      try{var type=response.headers&&response.headers.get('content-type')||'';if(/json|text/.test(type)){response.clone().text().then(function(text){stats.responses++;ingest(text,'fetch');},function(){stats.errors++;});}}catch(e){stats.errors++;}
      return response;
    });};
  }
  if(window.XMLHttpRequest&&window.XMLHttpRequest.prototype){
    var proto=window.XMLHttpRequest.prototype, originalSend=proto.send;
    proto.send=function(){this.addEventListener('load',function(){try{if(this.responseType==='json'){stats.responses++;ingest(this.response,'xhr');}else if(!this.responseType||this.responseType==='text'){var type=this.getResponseHeader('content-type')||'';if(/json|text/.test(type)){stats.responses++;ingest(this.responseText,'xhr');}}}catch(e){stats.errors++;}});return originalSend.apply(this,arguments);};
  }
})();

/**
 * 教务课表抓取器 v2（注入到 WebView 执行）。
 *
 * 相比 v1 修的四个漏抓点：
 *   1. 同一格多门课：不再只认 `----` 分隔，先按 kbcontent / course / lesson 这类
 *      子元素分组，每个子元素一门课（正方就是这么放的）
 *   2. 读 title 属性：很多教务把「名额/教师/地点/周次」塞在 title 里，画面上只有简称
 *   3. 多表格合并：上午一个表、下午一个表的情况，全部解析后合并，不再是只取一个
 *   4. 识别失败不丢字段：分不出是地点还是教师的，全部塞进 note，原样保留
 *
 * 还加了两条兜底：
 *   - 节次优先读「第N节 / N」文字，读不到才用行号差
 *   - 表头认「星期一 / 周一 / 礼拜一 / MON」多种写法
 *
 * prompt 回传前缀：
 *   __KB_RESULT__ {ok, courses[], term, termStart, currentWeek, source, url, stats}
 *   __KB_LINK__   {candidates[]}
 *   __KB_NONE__   {reason, title, url, debug}
 */
(function () {
  'use strict';

  var DAY_MAP = { '一': 1, '二': 2, '三': 3, '四': 4, '五': 5, '六': 6, '日': 7, '天': 7, '1': 1, '2': 2, '3': 3, '4': 4, '5': 5, '6': 6, '7': 7 };
  var DAY_RE = /(?:星期|周|礼拜)\s*([一二三四五六日天1-7])/;
  var EN_DAY = /\b(mon|tue|wed|thu|fri|sat|sun)\b/i;
  var EN_MAP = { mon: 1, tue: 2, wed: 3, thu: 4, fri: 5, sat: 6, sun: 7 };
  var LINK_KW = /课表|课程表|我的课|课表查询|课程安排|学生课表|timetable|kbcx|kb\.do|kebiao|schedule/i;
  var WEEK_TXT = /(周|week)/i;

  /**
   * 像不像上课地点。
   * 踩过的坑：不能用裸的「实验」——「大学物理实验」是课名不是地点。
   * 所以要求「带数字 + 场所词」或「以场所词结尾」。
   */
  function looksPlace(s) {
    if (!s || s.length > 40) return false;
    var PLACE_WORD = /(楼|栋|馆|场|室|教\d|号|区|中心|基地|机房|实验楼|实验室|操场|校区)/;
    if (/\d/.test(s) && PLACE_WORD.test(s)) return true;
    if (/(实验楼|实验中心|实验室|体育馆|操场|图书馆|机房|校区|基地|食堂)$/.test(s)) return true;
    // J1-201 / A305 / B-203 / 3-401 这类编号（字母可选、数字段可选导横线）
    if (/^[A-Za-z]{1,3}\s*\d{0,3}\s*([-–]\s*\d{1,4})?$/.test(s) && /\d/.test(s)) return true;
    return false;
  }

  /** 取纯文本，保留换行 */
  function txt(el) {
    if (!el) return '';
    var s = el.innerHTML
      .replace(/<br\s*\/?>/gi, '\n')
      .replace(/<\/(div|p|li|td|tr|h\d)>/gi, '\n')
      .replace(/<[^>]+>/g, '');
    var d = document.createElement('textarea');
    d.innerHTML = s;
    return d.value.replace(/\u00a0/g, ' ').replace(/[ \t]+/g, ' ');
  }
  function lines(el) {
    return txt(el).split('\n').map(function (s) { return s.trim(); }).reduce(function(a,v){if(v)a.push(v);return a;},[]);
  }

  /** 星期几 */
  function dayOf(el) {
    if (!el) return 0;
    var t = (el.innerText || el.textContent || '') + ' ' + (el.getAttribute ? (el.getAttribute('title') || '') : '');
    var m = DAY_RE.exec(t);
    if (m) return DAY_MAP[m[1]] || 0;
    var e = EN_DAY.exec(t);
    if (e) return EN_MAP[e[1].toLowerCase()] || 0;
    return 0;
  }

  /** 某元素里"看起来像课程块"的子元素；没有就返回 null */
  function subBlocks(cell) {
    var sel = '[class*="kbcontent"],[class*="course"],[class*="lesson"],[class*="subject"],[class*="kc"]';
    var found = [];
    var all = cell.querySelectorAll(sel);
    for (var i = 0; i < all.length; i++) {
      var el = all[i];
      // 只取最外层：父元素不属于同类
      var p = el.parentElement, outer = true;
      while (p && p !== cell) {
        if (p.matches && p.matches(sel)) { outer = false; break; }
        p = p.parentElement;
      }
      if (outer && (el.innerText || '').trim()) found.push(el);
    }
    return found.length ? found : null;
  }

  /**
   * 解析一块课程内容 → {name, teacher, room, weeks, note}
   *
   * 关键：先看 title 属性。很多教务把完整信息塞在 title 里，画面上只有简称
   * （例如画面上写「物理实验」，title 写「大学物理实验 陈涛 物理实验中心B203 1-16周」）。
   */
  function parseBlock(el, inheritedTitle) {
    var raw = txt(el).trim(), metadata = { name:'',teacher:'',room:'',weeks:'' }, unknown=[];
    function kind(label) {
      if (/^(课程名称|课程名|课名|科目|名称)$/.test(label)) return 'name';
      if (/^(教师|任课教师|授课教师|老师)$/.test(label)) return 'teacher';
      if (/^(上课地点|授课地点|地点|教室)$/.test(label)) return 'room';
      if (/^(周次|上课周次|教学周|周数)$/.test(label)) return 'weeks';
      return '';
    }
    var nodes=el.querySelectorAll('[title],[data-title],[data-original-title]'), skip=[];
    for(var z=0;z<nodes.length;z++){
      var n=nodes[z], label=(n.getAttribute('title')||n.getAttribute('data-title')||n.getAttribute('data-original-title')||'').trim();
      var k=kind(label),value=(n.textContent||'').trim();
      if(k&&value){metadata[k]=value;skip.push(value);}
    }
    var title=(el.getAttribute && (el.getAttribute('title')||el.getAttribute('data-title')||el.getAttribute('data-original-title'))) || inheritedTitle || '';
    var source = title && !kind(title) ? title : raw;
    var parts=source.split(/[\r\n]+|\s+/).map(function(x){return x.trim();}).reduce(function(a,v){if(v)a.push(v);return a;},[]);
    var candidates=[];
    for(var i=0;i<parts.length;i++){
      var l=parts[i];if(skip.indexOf(l)>=0)continue;
      var lm=/^(课程名称|课程名|课名|教师|任课教师|授课教师|上课地点|地点|教室|周次)[：:](.+)$/.exec(l);
      if(lm){metadata[kind(lm[1])]=lm[2];continue;}
      if(/\d/.test(l)&&WEEK_TXT.test(l)){if(!metadata.weeks)metadata.weeks=l;else if(metadata.weeks!==l)unknown.push(l);continue;}
      if(looksPlace(l)){if(!metadata.room)metadata.room=l;else if(metadata.room!==l)unknown.push(l);continue;}
      if(!/^[-—=*]{3,}$/.test(l))candidates.push(l);
    }
    // Legacy four-field layouts use order, never Chinese name length; mark inference explicitly.
    var inferred=false;
    if(!metadata.name && !metadata.teacher && metadata.room && metadata.weeks && candidates.length===2){
      if(looksPlace(parts[0])){metadata.teacher=candidates.shift();metadata.name=candidates.shift();}
      else {metadata.name=candidates.shift();metadata.teacher=candidates.shift();}
      inferred=true;unknown.push('课名/教师按页面字段顺序推断，需核对');
    }
    if(!metadata.name && candidates.length) metadata.name=candidates.shift();
    unknown=unknown.concat(candidates);
    if(!metadata.name || /^(节次|时间|上午|下午|晚上|中午|备注)$/.test(metadata.name))return null;
    return {name:metadata.name,teacher:metadata.teacher,room:metadata.room,weeks:metadata.weeks,note:unknown.join(' '),rawText:raw,unknown:unknown};
  }
  function parseCell(cell) {
    var subs=subBlocks(cell)||[cell], result=[];
    for(var i=0;i<subs.length;i++){
      var el=subs[i], html=el.innerHTML||'', segments=html.split(/(?:<br\s*\/?>|<\/div>|<\/p>)?\s*[-—=*]{3,}\s*(?:<br\s*\/?>)?/gi);
      for(var j=0;j<segments.length;j++){
        var seg=el;
        if(segments.length>1){seg=el.ownerDocument.createElement('div');seg.innerHTML=segments[j];}
        var it=parseBlock(seg,j===0&&el!==cell?(cell.getAttribute('title')||''):'');
        if(it)result.push(it);
      }
    }
    return result;
  }

  /** 把 table 展开成网格 */
  function buildGrid(table) {
    var grid = [], rows = table.rows;
    for (var r = 0; r < rows.length; r++) {
      grid[r] = grid[r] || [];
      var c = 0;
      for (var k = 0; k < rows[r].cells.length; k++) {
        var cell = rows[r].cells[k];
        while (grid[r][c]) c++;
        var rs = Math.max(1, cell.rowSpan || 1);
        var cs = Math.max(1, cell.colSpan || 1);
        for (var i = 0; i < rs; i++) {
          grid[r + i] = grid[r + i] || [];
          for (var j = 0; j < cs; j++) grid[r + i][c + j] = { cell: cell, r: r, c: c, rs: rs, cs: cs };
        }
        c += cs;
      }
    }
    return grid;
  }

  /** 从一行里读节次数字（"第3节" / "3" / "3-4"） */
  function periodOf(el) {
    var t = (el.innerText || el.textContent || '').trim();
    var m = /第\s*(\d{1,2})\s*节/.exec(t) || /^[（(]?\s*(\d{1,2})\s*(?:[-~—至到]\s*\d{1,2})?\s*[）)]?$/.exec(t);
    return m ? +m[1] : 0;
  }

  /** 给表格打分：星期列数 + 课块数 */
  function scoreTable(table) {
    var days = 0, heads = table.querySelectorAll('th,td');
    for (var i = 0; i < heads.length && i < 120; i++) if (dayOf(heads[i])) days++;
    var blocks = table.querySelectorAll('[class*="kbcontent"],[class*="course"],[class*="lesson"]').length;
    var td = table.querySelectorAll('td').length;
    return { days: days, blocks: blocks, td: td, score: days * 100 + blocks * 10 + Math.min(td, 400) };
  }

  /** 解析单个表格 */
  function extractTable(table, stat) {
    var grid = buildGrid(table);

    // 找表头行
    var headerRow = -1, dayCol = {};
    for (var r = 0; r < grid.length && headerRow < 0; r++) {
      var cols = {};
      for (var c = 0; c < (grid[r] || []).length; c++) {
        var ref = grid[r][c];
        if (!ref) continue;
        var d = dayOf(ref.cell);
        if (d) cols[c] = d;
      }
      if (Object.keys(cols).length >= 3) { headerRow = r; dayCol = cols; }
    }
    if (headerRow < 0) { stat.noHeader++; return []; }

    var out = [];
    for (var rr = headerRow + 1; rr < grid.length; rr++) {
      // 节次：优先读这一行第一列的「第N节」文字
      var rowPeriod = 0, periodSpan = 0;
      for (var q = 0; q < (grid[rr] || []).length; q++) {
        var qref = grid[rr][q];
        if (qref && !dayCol[q] && qref.r === rr) {
          var pp = periodOf(qref.cell);
          if (pp) { rowPeriod = pp; var range = /[（(]?\s*(\d{1,2})\s*[-~—至到]\s*(\d{1,2})/.exec(qref.cell.textContent || ''); if(range && +range[2]>=+range[1])periodSpan=+range[2]-+range[1]+1; break; }
        }
      }
      var start = rowPeriod || (rr - headerRow);

      for (var cc = 0; cc < (grid[rr] || []).length; cc++) {
        var cr = grid[rr][cc];
        if (!cr || !dayCol[cc]) continue;
        if (cr.r !== rr) continue;
        var day = dayCol[cc];
        var items = parseCell(cr.cell);
        if (!items.length) {
          var raw = (cr.cell.innerText || '').trim();
          if (raw) {
            stat.unparsedCell++;
            // 留前 5 条原文，方便定位到底是哪个格子没解析出来
            if (stat.samples.length < 5) {
              stat.samples.push('[' + day + '日第' + start + '节] ' +
                raw.replace(/\s+/g, ' ').slice(0, 80));
            }
          }
          continue;
        }
        for (var k = 0; k < items.length; k++) {
          var it = items[k];
          out.push({
            name: it.name, teacher: it.teacher, room: it.room, weeks: it.weeks,
            note: it.note || '', rawText: it.rawText || '', unknown: it.unknown || [], day: day, start: start,
            span: Math.max(1, periodSpan || cr.rs)
          });
        }
      }
    }
    return out;
  }

  /** 主流程：抓所有表 */
  function extractAll(doc) {
    var stat = { tables: 0, used: 0, noHeader: 0, unparsedCell: 0, samples: [] };
    var tables = doc.querySelectorAll('table');
    stat.tables = tables.length;

    var cands = [];
    for (var i = 0; i < tables.length; i++) {
      var s = scoreTable(tables[i]);
      if (s.days >= 3) cands.push({ t: tables[i], s: s });
    }
    if (!cands.length) return null;

    // 多个表都有星期表头 → 全部解析（上午/下午分表的情况）
    cands.sort(function (a, b) { return b.s.score - a.s.score; });
    var all = [];
    for (var j = 0; j < cands.length; j++) {
      var got = extractTable(cands[j].t, stat);
      if (got.length) { all = all.concat(got); stat.used++; }
  
    }
    if (!all.length) return null;

    // 去重
    var seen = {}, uniq = [];
    for (var m = 0; m < all.length; m++) {
      var c2 = all[m];
      var key = JSON.stringify([c2.name, c2.day, c2.start, c2.weeks, c2.teacher, c2.room, c2.span]);
      if (seen[key]) continue;
      seen[key] = 1;
      uniq.push(c2);
    }
    return { courses: uniq, stat: stat };
  }

  /** 源识别 */
  function detectSource() {
    if (document.querySelector('.kbcontent1, .kbcontent, #kbtable')) return '正方';
    if (document.querySelector('[id^="Nsb_r_list"], .Nsb_r_grid')) return '强智';
    if (document.querySelector('#table1, .timetable')) return 'URP';
    return '通用';
  }

  /** 学期名 + 开学日期 */
  function termInfo() {
    var body = document.body.innerText || '';
    var term = '';
    var tm = /(\d{4}\s*[-—~]\s*\d{4}\s*学年[^\n]{0,24})/.exec(body);
    if (tm) term = tm[1].trim();
    if (!term) {
      var tm2 = /(\d{4}\s*[-—~]\s*\d{4}\s*学年第?\s*[一二1-2]\s*学期)/.exec(body);
      if (tm2) term = tm2[1].trim();
    }

    var termStart = '', currentWeek = 0;
    var wm = /第\s*(\d{1,2})\s*周/.exec(body);
    if (wm) {
      currentWeek = parseInt(wm[1], 10);
      if (currentWeek >= 1 && currentWeek <= 40) {
        var now = new Date();
        var dow = (now.getDay() + 6) % 7;
        var monday = new Date(now.getFullYear(), now.getMonth(), now.getDate() - dow);
        var st = new Date(monday.getTime() - (currentWeek - 1) * 7 * 86400000);
        termStart = st.getFullYear() + '-' +
          ('0' + (st.getMonth() + 1)).slice(-2) + '-' +
          ('0' + st.getDate()).slice(-2);
      }
    }
    return { term: term, termStart: termStart, currentWeek: currentWeek };
  }

  /** 找课表入口 */
  function findLink() {
    var cands = [];
    var links = document.querySelectorAll('a[href]');
    for (var i = 0; i < links.length; i++) {
      var a = links[i];
      var label = (a.innerText || a.title || a.getAttribute('aria-label') || '').trim();
      var href = a.getAttribute('href') || '';
      if (!href || href === '#' || href.indexOf('javascript') === 0) continue;
      var hitText = LINK_KW.test(label), hitHref = LINK_KW.test(href);
      if (!hitText && !hitHref) continue;
      var abs;
      try { abs = new URL(href, location.href).href; } catch (e) { continue; }
      var score = (hitText ? 100 : 0) + (hitHref ? 40 : 0);
      if (/本科|教务处|学生/.test(label)) score += 20;
      if (/研究生|教师|管理员|旧版/.test(label)) score -= 15;
      cands.push({ url: abs, text: label || href, score: score });
    }
    cands.sort(function (a, b) { return b.score - a.score; });
    var seen = {}, uniq = [];
    for (var j = 0; j < cands.length; j++) {
      if (seen[cands[j].url]) continue;
      seen[cands[j].url] = 1;
      uniq.push(cands[j]);
    }
    return uniq.slice(0, 6);
  }

  var sent = false;
  function send(prefix, payload) {
    if (sent) return;
    sent = true;
    window.prompt(prefix + JSON.stringify(payload)); return JSON.stringify(payload);
  }

  try {
    var docs=[],frames={sameOriginFrames:0,crossOriginFrames:0}, warnings=[];
    function visit(win,depth){
      if(depth>12){warnings.push('iframe递归达到上限');return;}
      try{var doc=win.document;if(!doc)throw Error('frame document unavailable');docs.push({doc:doc,win:win});var fs=doc.querySelectorAll('iframe,frame');for(var f=0;f<fs.length;f++){try{var child=fs[f].contentWindow;var childDoc=child.document;if(!childDoc)throw Error('frame unavailable');frames.sameOriginFrames++;visit(child,depth+1);}catch(e){frames.crossOriginFrames++;}}}catch(e){frames.crossOriginFrames++;}
    }
    visit(window,0);
    var got={courses:[],stat:{tables:0,used:0,noHeader:0,unparsedCell:0,samples:[],sameOriginFrames:frames.sameOriginFrames,crossOriginFrames:frames.crossOriginFrames,jsonCourses:0,documents:docs.length}};
    // Normalize explicitly named arrays in every accessible frame before taking the cache snapshot.
    for(var gi=0;gi<docs.length;gi++){
      (function(gw){['kbList','lessonList','courseList'].forEach(function(n){try{if(Array.isArray(gw[n]))window.__KB_OBSERVER__.ingest(gw[n],'global:'+n);}catch(e){warnings.push('课程数组读取失败');}});})(docs[gi].win);
    }
    for(var di=0;di<docs.length;di++){
      var dw=docs[di].win, observer=dw.__KB_OBSERVER__;
      if(observer){['kbList','lessonList','courseList'].forEach(function(n){try{if(Array.isArray(dw[n]))observer.ingest(dw[n],'global:'+n);}catch(e){warnings.push('课程数组读取失败');}});}
      if(observer&&observer.stats){got.stat.observer=got.stat.observer||{responses:0,rejected:0,errors:0,truncated:0};['responses','rejected','errors','truncated'].forEach(function(k){got.stat.observer[k]+=observer.stats[k]||0;});}
      var captured=dw.__KB_CAPTURE__;if(Array.isArray(captured)){for(var ci=0;ci<captured.length;ci++){var entry=captured[ci];if(entry&&entry.name&&entry.day>=1&&entry.day<=7&&entry.start>=1&&entry.span>=1&&entry.weeks){got.courses.push(entry);got.stat.jsonCourses++;}}}
      var dg=extractAll(docs[di].doc);if(dg){got.courses=got.courses.concat(dg.courses);['tables','used','noHeader','unparsedCell'].forEach(function(k){got.stat[k]+=dg.stat[k];});got.stat.samples=got.stat.samples.concat(dg.stat.samples).slice(0,5);}else got.stat.tables+=docs[di].doc.querySelectorAll('table').length;
    }
    var allSeen={};got.courses=got.courses.reduce(function(a,c){var k=JSON.stringify([c.name,c.day,c.start,c.span,c.weeks,c.teacher,c.room]);if(!allSeen[k]){allSeen[k]=true;a.push(c);}return a;},[]);
    if(got.stat.observer && got.stat.observer.errors)warnings.push('部分响应读取或JSON解析失败，详见stats.observer');
    if(got.stat.observer && got.stat.observer.truncated)warnings.push('响应或课程数量超过采集上限，详见stats.observer');
    var missingWeeks=got.courses.reduce(function(n,c){return n+(!c.weeks?1:0);},0);
    var unknownCount=got.courses.reduce(function(n,c){return n+(c.unknown&&c.unknown.length?1:0);},0);
    if(missingWeeks)warnings.push(missingWeeks+'条课程缺周次，保留空值，需核对');
    if(unknownCount)warnings.push(unknownCount+'条课程含未确定字段，已保留unknown和原文');
    if(frames.crossOriginFrames)warnings.push(frames.crossOriginFrames+'个跨源或未加载iframe未读取');
    var scope=got.courses.length?'当前页面':'未知';
    if(window.__KB_NTU_META__ && window.__KB_NTU_META__.scope==='全学期' && got.stat.jsonCourses>0)scope='全学期';
    got.stat.scope=scope;got.stat.status=warnings.length?'partial':'captured';
    if(scope!=='全学期')warnings.push('仅采集当前已公开页面和响应，未证明覆盖全学期');
    if (got && got.courses.length) {
      var ti = termInfo();
      for(var mi=0;mi<docs.length;mi++){var mo=docs[mi].win.__KB_OBSERVER__,meta=mo&&mo.meta;if(meta){if(meta.term)ti.term=meta.term;if(meta.termStart)ti.termStart=meta.termStart;}}
      if(window.__KB_NTU_META__){if(window.__KB_NTU_META__.term)ti.term=window.__KB_NTU_META__.term;if(window.__KB_NTU_META__.termStart)ti.termStart=window.__KB_NTU_META__.termStart;}
      return send('__KB_RESULT__', {
        ok: true,
        courses: got.courses,
        term: ti.term,
        termStart: ti.termStart,
        currentWeek: ti.currentWeek,
        source: detectSource(),
        url: location.href,
        stats: got.stat, warnings: warnings, scope: scope, status: got.stat.status
      });
      return;
    }
    var links = findLink();
    if (links.length) {
      return send('__KB_LINK__', { candidates: links, from: location.href, warnings: warnings, scope: '未知', status: 'link', stats: got.stat });
      return;
    }
    return send('__KB_NONE__', { warnings: warnings, scope: '未知', status: 'empty', stats: got.stat,
      reason: '这一页没找到课表表格，也没有「课表」链接',
      title: document.title || '',
      url: location.href,
      debug: {
        tables: document.querySelectorAll('table').length,
        iframes: document.querySelectorAll('iframe').length
      }
    });
  } catch (e) {
    send('__KB_NONE__', { reason: '脚本异常: ' + (e && e.message ? e.message : e), url: location.href });
  }
})();
