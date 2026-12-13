import {readFileSync} from 'node:fs';
import assert from 'node:assert/strict';
const base='http://127.0.0.1:8137';
const page=await(await fetch('http://127.0.0.1:9222/json/new?'+encodeURIComponent(base+'/tests/collector-regression.html'),{method:'PUT'})).json();
const ws=new WebSocket(page.webSocketDebuggerUrl); await new Promise((r,j)=>{ws.onopen=r;ws.onerror=j});
let id=0;const pending=new Map();ws.onmessage=e=>{const m=JSON.parse(e.data);if(m.id){pending.get(m.id)?.(m);pending.delete(m.id)}};
const send=(method,params={})=>new Promise((resolve,reject)=>{let i=++id;const timer=setTimeout(()=>{pending.delete(i);reject(Error('CDP timeout: '+method));},8000);pending.set(i,m=>{clearTimeout(timer);resolve(m);});ws.send(JSON.stringify({id:i,method,params}));});
const ev=async expression=>{const m=await send('Runtime.evaluate',{expression,awaitPromise:true,returnByValue:true});if(m.result?.exceptionDetails)throw Error(JSON.stringify(m.result.exceptionDetails));return m.result?.result?.value};
let failed=0;const check=(name,ok,detail='')=>{console.log(`${ok?'PASS':'FAIL'} ${name} ${detail}`);if(!ok)failed++};
try{
await send('Page.enable');await ev(`new Promise((resolve,reject)=>{let tries=0;const timer=setInterval(()=>{const frame=document.querySelector('iframe[srcdoc]');if(document.querySelector('#kbtable')&&frame&&frame.contentDocument&&frame.contentDocument.querySelector('table')){clearInterval(timer);resolve(true);}else if(++tries>=200){clearInterval(timer);reject(Error('fixture content did not load'));}},25);})`);
await ev('window.prompt=m=>{window.__RESULT=m;return ""}');await ev(readFileSync('android/assets/jw-auto.js','utf8'));
const raw=await ev('window.__RESULT');const p=JSON.parse(raw.replace('__KB_RESULT__',''));const c=p.courses||[];
console.log('COURSES',JSON.stringify(c));
check('kbcontent内分隔线保留两课',c.some(x=>x.name==='诗经')&&c.some(x=>x.name==='数学'));
check('所有HTML表全部合并',c.filter(x=>x.name==='下午课').length===2);
check('title语义保留教师地点',c.some(x=>x.name==='诗经'&&x.teacher==='欧阳老师'&&x.room==='南楼101'));
check('括号节次范围',c.some(x=>x.name==='诗经'&&x.start===1&&x.span===2));
check('同源iframe递归',c.some(x=>x.name==='框架课'));
check('缺周次明确上报',p.warnings?.some(x=>/周次/.test(x))&&c.some(x=>x.name==='未知周次'&&x.weeks===''));
check('跨源frame计数',p.stats?.crossOriginFrames>=1);
check('scope明确',p.scope==='当前页面'&&p.stats.scope===p.scope);
console.log('RESULT',JSON.stringify({stats:p.stats,warnings:p.warnings,scope:p.scope,status:p.status}));
}finally{try{await Promise.race([send('Page.close'),new Promise(r=>setTimeout(r,1000))]);}finally{ws.close();}}
console.log(`collector-regression: ${failed===0?'PASS':'FAIL'} failures=${failed}`);process.exitCode=failed?1:0;
