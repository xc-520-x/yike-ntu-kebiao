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
