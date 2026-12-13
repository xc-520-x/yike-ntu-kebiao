/* NTU-specific protocol adapter. Independently implemented from observed/public
 * endpoint and field contracts. School authentication stays inside its WebView.
 * Reference: github.com/MrZhencn/ntu-schedule (protocol research, no source copied).
 */
(function (root) {
  'use strict';
  function text(value) { return value == null ? '' : String(value).trim(); }
  function first(row, keys) {
    for (var i=0;i<keys.length;i++) if(text(row[keys[i]])) return text(row[keys[i]]);
    return '';
  }
  function parseWeeks(raw) {
    var out=[];
    var parts=Array.isArray(raw)?raw:text(raw).replace(/（/g,'(').replace(/）/g,')').split(/[,，、;；]/);
    parts.forEach(function(value){
      var part=text(value);
      if(!part) return;
      // 单双判定要覆盖 (单)/(双)/(单周)/(双周)/单周/双周/逢双周 等写法
      var parity = /\u5355/.test(part) ? 1 : (/\u53cc/.test(part) ? 2 : 0); // 单 / 双
      var nums = part.match(/\d+/g);
      if(!nums || !nums.length) return; // 如纯「逢双周」无数字，无法生成具体周次
      var a=+nums[0], b=nums.length>1?+nums[1]:a;
      if(a>b){var hold=a;a=b;b=hold;}
      if(a<1 || a>40 || b<1 || b>40) return;
      for(var w=a;w<=b;w++) if((!parity || w%2===(parity===1?1:0)) && out.indexOf(w)<0) out.push(w);
    });
    return out.sort(function(a,b){return a-b;});
  }
  function periods(row) {
    var value=first(row,['jcs','jcor','jc','periods','jcs2']);
    var numbers=[];
    if(/^\d{4,}$/.test(value) && value.length%2===0){
      for(var j=0;j<value.length;j+=2) numbers.push(+value.slice(j,j+2));
    }else{
      numbers=(value.match(/\d+/g)||[]).map(Number);
    }
    if(!numbers.length && row.startPeriod) numbers=[+row.startPeriod,+(row.endPeriod||row.startPeriod)];
    if(!numbers.length) return [];
    // The school page overrides Array.prototype.some and passes the index first.
    for(var p=0;p<numbers.length;p++) if(!(numbers[p]>=1 && numbers[p]<=20)) return [];
    if(/[,，]/.test(value) || (/^\d{4,}$/.test(value) && value.length%2===0)){
      var spans=[],start=numbers[0],end=start;
      for(var k=1;k<numbers.length;k++){
        if(numbers[k]===end+1) end=numbers[k];else{spans.push([start,end]);start=end=numbers[k];}
      }
      spans.push([start,end]); return spans;
    }
    return [[numbers[0],numbers.length>1?numbers[1]:numbers[0]]];
  }
  function calendarMeta(calendar) {
    var list=Array.isArray(calendar)?calendar:(calendar && (calendar.rows||calendar.data)) || [];
    if(!Array.isArray(list)) return {};
    var firstWeek;
    for(var i=0;i<list.length;i++){
      if(list[i] && +(list[i].zs||list[i].week)===1){firstWeek=list[i];break;}
    }
    var m=firstWeek && /(\d{4}-\d{2}-\d{2})/.exec(first(firstWeek,['rq','zcrq','zcrq2']));
    if(!m) return {};
    var date=new Date(m[1]+'T12:00:00');
    if(isNaN(date.getTime()) || date.getDay()!==1) return {};
    var max=list.reduce(function(a,w){return Math.max(a,+(w.zs||w.week)||0);},0);
    return {termStart:m[1],totalWeeks:Math.min(40,max||20)};
  }
  // 递归收集所有课程记录：正方 V9 可能把课程放在 kbList/rows/datas/data/list 多处，
  // 只认 kbList 会漏掉实验课、实践教学等。参照实测参考实现的 collectCourseArrays 思路。
  function collectRows(root) {
    var out=[], visited=[], KEYS=['kbList','rows','datas','data','list'], foundArray=false;
    function walk(node, depth) {
      if(!node || typeof node!=='object' || depth>12) return;
      if(visited.indexOf(node)>=0) return; visited.push(node);
      if(Array.isArray(node)) { foundArray=true; for(var i=0;i<node.length;i++) walk(node[i], depth+1); return; }
      var isCourse = node.kcmc!=null || node.courseName!=null || node.kcmcView!=null;
      if(isCourse) { out.push(node); return; } // 课程记录自身不再向下递归，避免把嵌套字段当课程
      for(var k=0;k<KEYS.length;k++) if(node[KEYS[k]]!=null) walk(node[KEYS[k]], depth+1);
      Object.keys(node).forEach(function(key){ walk(node[key], depth+1); });
    }
    walk(root, 0);
    // 按对象身份去重（同一条记录可能被多个数组路径引用）
    var uniq=[]; visited=[];
    out.forEach(function(r){ if(visited.indexOf(r)<0){ visited.push(r); uniq.push(r); } });
    uniq.foundArray = foundArray;
    return uniq;
  }
  function parse(data,calendar,term) {
    var rows=collectRows(data);
    // 有课程数组但为空 = 学校确实没排课（正常空课表）；完全没有已知结构 = 响应异常，不能当成空
    if(!rows.length && !rows.foundArray) throw new Error('学校响应里没有可识别的课程记录，未当成空课表');
    var courses=[],rejected=[],seen={},missingWeeks=0,missingRoom=0,missingPeriod=0;
    rows.forEach(function(row,index){
      var name=first(row,['kcmc','courseName','kcmcView','kcbmc']).replace(/^[■◆▲★●◇□△☆]+/,'');
      var day=+first(row,['xqj','dayOfWeek','xingqi']);
      var ranges=periods(row);
      if(!name || day<1 || day>7){rejected.push({row:index+1,reason:!name?'缺课名':'星期无效'});return;}
      // 节次解析不出不丢课：兜底第1-2节并明确标注，用户可在核对页/手工编辑里改
      if(!ranges.length){ranges=[[1,2]];missingPeriod++;}
      var weeks=parseWeeks(first(row,['zcd','zc','weeks']));
      var teacher=first(row,['xm','jsxm','jzgxm','teacher']);
      var room=first(row,['cdmc','room','jsmc']);
      var campus=first(row,['xqmc','campus']);
      if(room && campus && room.indexOf(campus)<0) room=campus+' · '+room;
      if(!weeks.length) missingWeeks++;
      if(!room) missingRoom++;
      ranges.forEach(function(range){
        if(range[1]<range[0]){rejected.push({row:index+1,reason:'节次起止颠倒'});return;}
        var note=[];
        if(!weeks.length) note.push('学校未返回可识别周次，请核对');
        if(missingPeriod) note.push('节次字段未识别，暂按第1-2节显示，请核对');
        var course={name:name,teacher:teacher,room:room,weeks:weeks,day:day,start:range[0],span:range[1]-range[0]+1,
          campus:campus,teachingClass:first(row,['jxbmc','jxb']),courseCode:first(row,['kch','kch_id']),
          rawWeeks:first(row,['zcd','zc','weeks']),note:note.join('；')};
        var key=[name,teacher,room,day,course.start,course.span,weeks.join(','),course.campus,course.teachingClass].join('|');
        if(!seen[key]){seen[key]=true;courses.push(course);}
      });
    });
    var year=+term.year,code=String(term.term);
    var label=year+'-'+(year+1)+' 学年 第'+(code==='3'?'1':code==='12'?'2':code)+'学期';
    var meta=calendarMeta(calendar); meta.school='南通大学';meta.term=label;meta.year=year;meta.termCode=code;
    var warnings=[];
    if(rejected.length) warnings.push('学校返回 '+rows.length+' 条记录，其中 '+rejected.length+' 条时间/课名字段无效，尚未完整解析。');
    if(missingWeeks) warnings.push(missingWeeks+' 条记录缺少可识别周次，保留在全部课程中供核对。');
    if(missingPeriod) warnings.push(missingPeriod+' 条记录节次未识别，暂按第1-2节显示，请在核对页确认。');
    if(missingRoom) warnings.push(missingRoom+' 条记录学校未返回上课地点。');
    if(!meta.termStart) warnings.push('校历未读到第1周日期，开学日期需核对，未按今天猜测。');
    return {ok:true,schoolApi:true,source:'南通大学正方 V9 · 个人全学期接口',scope:'已请求所选学期的全部安排；个人课表仍需核对',
      term:label,termStart:meta.termStart||'',meta:meta,courses:courses,warnings:warnings,
      stats:{apiRows:rows.length,parsedMeetings:courses.length,rejectedRows:rejected.length,missingRoom:missingRoom,unknownWeeks:missingWeeks,missingPeriod:missingPeriod},
      rejected:rejected};
  }
  var api={parse:parse,parseWeeks:parseWeeks,periods:periods,calendarMeta:calendarMeta};
  if(typeof module==='object' && module.exports) {module.exports=api;return;}
  root.__KB_NTU_API__=api;
  if(!root.location || root.location.hostname!=='tdjw.ntu.edu.cn') return;
  if(root.__KB_NTU_BUSY__) return;
  root.__KB_NTU_BUSY__=true;
  var term=root.__KB_NTU_TERM__ || {};
  var token=String(term.year)+'/'+String(term.term);
  function emit(tag,payload){root.prompt(tag+JSON.stringify(payload));}
  function status(message){emit('__KB_NTU_STATUS__',{message:message});}
  async function readResponse(url,options){
    var controller=new AbortController(),timer=setTimeout(function(){controller.abort();},18000);
    try{
      var response=await fetch(url,Object.assign({credentials:'same-origin',signal:controller.signal},options||{}));
      if(response.status===401 || response.status===403 || /authserver/.test(response.url)) throw new Error('学校会话已失效，请在学校页面登录');
      if(!response.ok) throw new Error('学校接口 HTTP '+response.status);
      var body=await response.text();
      if(/pwdEncryptSalt|id=["']username["']/.test(body)) throw new Error('学校返回登录页，请重新登录');
      return body;
    }finally{clearTimeout(timer);}
  }
  (async function(){
    try{
      if(!/^20\d{2}$/.test(String(term.year)) || !/^(3|12)$/.test(String(term.term))) throw new Error('学年学期未选择');
      var prefix='/jwglxt/kbcx/';
      await readResponse(prefix+'xskbcx_cxXskbcxIndex.html?gnmkdm=N2151&layout=default');
      var params='xnm='+encodeURIComponent(term.year)+'&xqm='+encodeURIComponent(term.term)+'&kzlx=ck&xsdm=&kclbdm=';
      var options={method:'POST',headers:{'Content-Type':'application/x-www-form-urlencoded;charset=UTF-8','X-Requested-With':'XMLHttpRequest','Accept':'application/json'},body:params};
      var raw=await readResponse(prefix+'xskbcx_cxXsgrkb.html?gnmkdm=N2151',options);
      var data=JSON.parse(raw),calendar=null;
      try{
        var cal=await readResponse(prefix+'xskbcxZccx_cxZcByXnxq.html?gnmkdm=N2154',Object.assign({},options,{body:'xnm='+encodeURIComponent(term.year)+'&xqm='+encodeURIComponent(term.term)}));
        calendar=JSON.parse(cal);
      }catch(e){ /* Calendar failure must be visible in parse warnings, never guess dates. */ }
      if(String((root.__KB_NTU_TERM__||{}).year)+'/'+String((root.__KB_NTU_TERM__||{}).term)!==token) return;
      var packet=parse(data,calendar,term);
      root.__KB_NTU_RESULT__=packet;
      root.__KB_NTU_META__={scope:'全学期',term:packet.term,termStart:packet.termStart};
      if(!packet.courses.length){
        // 学校按学年学期返回；默认选中的学期可能还没排课，必须让用户看得出是「这学期没课」而不是「导入丢失」
        var otherCode = String(term.term)==='3' ? '12' : '3';
        var otherName = otherCode==='3' ? '第1学期' : '第2学期';
        status(String(term.year)+'–'+(+term.year+1)+' 学年 · 第'+(String(term.term)==='3'?'1':'2')+'学期：学校返回 0 条课程。'
          +'这通常表示该学期还没排课或没有你的课，不是导入丢失。点右上角「学期」换成'+otherName+'再读一次。');
        return;
      }
      emit('__KB_RESULT__',packet);
    }catch(e){status('整学期接口读取未完成：'+e.message+'。当前页面采集仍可用，但不代表完整学期。');}
    finally{root.__KB_NTU_BUSY__=false;}
  })();
})(typeof window==='object'?window:this);
