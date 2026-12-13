const {test}=require('node:test');
const assert=require('node:assert/strict');
const fs=require('node:fs');const vm=require('node:vm');
const api=require('../android/assets/jw-ntu.js');
const K=require('../assets/core.js');
const term={year:2026,term:'3'};
const rows=[
 {kcmc:'线性代数',xm:'李玉',cdmc:'啬园校区教学楼A305',xqj:'1',jcs:'6-7',jcor:'2-7',zcd:'1-16周(单)'},
 {kcmc:'线性代数',xm:'李玉',cdmc:'啬园校区教学楼B203',xqj:'1',jcs:'6-7',zcd:'2-16周(双)'},
 {kcmc:'大学物理实验',xm:'陈涛',cdmc:'物理实验中心B203',xqmc:'啬园校区',xqj:'2',jcs:'0405',zcd:'3-14周'},
 {kcmc:'体育',xm:'欧阳老师',cdmc:'体育馆',xqj:'3',jcs:'1,2,4,5',zcd:'1,3,5周'},
 {kcmc:'待排地点课',xm:'张三',cdmc:'',xqj:'4',jcs:'1-2',zcd:''},
 {kcmc:'时间字段错误',xqj:'9',jcs:'1-2',zcd:'1-16周'}
];
const cal=[{zs:'1',rq:'2026-08-31/2026-09-06'},{zs:'19',rq:'2027-01-04/2027-01-10'}];
test('NTU jcs precedes jcor; names/rooms come from fields, not word lengths',()=>{
 const result=api.parse({kbList:rows},cal,term);assert.equal(result.courses[0].name,'线性代数');
 assert.equal(result.courses[0].teacher,'李玉');assert.equal(result.courses[0].start,6);assert.equal(result.courses[0].span,2);
 assert.equal(result.courses[0].room,'啬园校区教学楼A305');assert.deepEqual(result.courses[0].weeks,[1,3,5,7,9,11,13,15]);
});
test('preserve same course in different rooms and split noncontiguous periods',()=>{
 const result=api.parse({kbList:rows},cal,term);assert.equal(result.courses.filter(c=>c.name==='线性代数').length,2);
 assert.deepEqual(result.courses.filter(c=>c.name==='体育').map(c=>[c.start,c.span]),[[1,2],[4,2]]);
 assert.equal(result.courses.find(c=>c.name==='大学物理实验').start,4);
 assert.equal(result.courses.find(c=>c.name==='大学物理实验').room,'啬园校区 · 物理实验中心B203');
});
test('calendar week 1 determines start, invalid rows and unknown fields remain explicit',()=>{
 const result=api.parse({kbList:rows},cal,term);assert.equal(result.meta.termStart,'2026-08-31');assert.equal(result.meta.totalWeeks,19);
 assert.equal(result.stats.apiRows,6);assert.equal(result.stats.rejectedRows,1);assert.equal(result.stats.missingRoom,1);
 assert.deepEqual(result.courses.find(c=>c.name==='待排地点课').weeks,[]);assert.equal(result.stats.unknownWeeks,1);
 assert.ok(result.warnings.length>=3);assert.equal(result.courses.length,6);
});
test('no calendar: never infer semester start from current date or selected week',()=>{
 const result=api.parse({kbList:rows},null,term);assert.equal(result.termStart,'');assert.equal(result.meta.termStart,undefined);
});
test('unknown school response is an error, not empty success',()=>{
 assert.throws(()=>api.parse({somethingElse:1},cal,term),/课程记录|kbList/);
 assert.equal(api.parse({kbList:[]},cal,term).courses.length,0); // 学校确实没排课 = 正常空课表
});
test('parenthesized parity survives frontend normalization',()=>{
 assert.deepEqual(K.expandWeeks('1~16周(单)'),[1,3,5,7,9,11,13,15]);
 assert.deepEqual(K.expandWeeks('2-16周（双）'),[2,4,6,8,10,12,14,16]);
 assert.equal(K.normalizeCourse({name:'晚课',day:1,start:16,span:2,weeks:[1]}).start,16);
});
async function execute(responses, schoolRuntime = ''){
 const calls=[],prompts=[]; const fake={location:{hostname:'tdjw.ntu.edu.cn'},__KB_NTU_TERM__:term,prompt:s=>prompts.push(s)};
 const context={window:fake,AbortController,setTimeout,clearTimeout,URL,console,
  fetch:async(url,options)=>{calls.push({url,options});const r=responses(calls.length,url,options);return {status:r.status||200,ok:!r.status||r.status===200,url:r.url||('https://tdjw.ntu.edu.cn'+url),text:async()=>r.body};}};
 vm.runInNewContext(schoolRuntime + '\n' + fs.readFileSync(require.resolve('../android/assets/jw-ntu.js'),'utf8'),context);
 for(let i=0;i<100 && fake.__KB_NTU_BUSY__;i++) await new Promise(r=>setTimeout(r,5));
 assert.equal(fake.__KB_NTU_BUSY__,false);return {calls,prompts,fake};
}
test('request contract: index then whole-term POST then calendar, same-origin session, no week filter',async()=>{
 const run=await execute(n=>({body:n===1?'<html>course index</html>':JSON.stringify(n===2?{kbList:rows}:cal)}));
 assert.equal(run.calls.length,3);assert.match(run.calls[1].url,/xskbcx_cxXsgrkb/);
 assert.equal(run.calls[1].options.body,'xnm=2026&xqm=3&kzlx=ck&xsdm=&kclbdm=');
 assert.equal(run.calls[1].options.credentials,'same-origin');assert.match(run.prompts[0],/^__KB_RESULT__/);
 const parsed=JSON.parse(run.prompts[0].slice(13));assert.equal(parsed.stats.apiRows,6);assert.equal(parsed.schoolApi,true);
 assert.ok(!/studentId|password|Cookie|ticket/.test(JSON.stringify(parsed)));
});
test('school runtime passes array index first in some callback', async () => {
 const schoolRuntime = `Array.prototype.some = function (callback) {
   for (let i = 0; i < this.length; i++) if (callback(i, this[i], this)) return true;
   return false;
 };
 Array.prototype.filter = function (callback) {
   const selected = [];
   for (let i = 0; i < this.length; i++) if (callback(i, this[i], this)) selected.push(this[i]);
   return selected;
 };`;
 const run = await execute(n => ({body: n === 1 ? '<html>course index</html>' : JSON.stringify(n === 2 ? {kbList: rows} : cal)}), schoolRuntime);
 assert.match(run.prompts[0], /^__KB_RESULT__/);
 const result = JSON.parse(run.prompts[0].slice('__KB_RESULT__'.length));
 assert.equal(result.courses.length, 6);
 assert.equal(result.stats.rejectedRows, 1);
 assert.equal(result.courses[0].start, 6);
 assert.equal(result.meta.termStart, '2026-08-31');
 assert.deepEqual(api.parseWeeks('11-13周(单),14-18周'), [11, 13, 14, 15, 16, 17, 18]);
});

test('redirected login terminates requests and produces actionable status',async()=>{
 const run=await execute(()=>({url:'https://authserver.ntu.edu.cn/authserver/login',body:'pwdEncryptSalt'}));
 assert.equal(run.calls.length,1);assert.match(run.prompts[0],/^__KB_NTU_STATUS__/);assert.match(run.prompts[0],/会话已失效/);
});
