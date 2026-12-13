const task=await taskSpace(19);const page=task.page('p1');
const fs=await import('node:fs/promises');const root='C:/Users/1/Documents/deepseek-harness/default-workspace/ntu-kebiao/';
await page.goto('http://127.0.0.1:8137/tests/collector-regression.html');await page.evaluate('window.prompt=m=>{window.__P=m;return ""}');
await page.evaluate(`document.querySelector('iframe').contentWindow.lessonList=[{kcmc:'iframe数组课',jzgxm:'王老师',cdmc:'B301',xqj:'4',jc:'3-4',zcd:'1-16周'}]`);
const code=await fs.readFile(root+'android/assets/jw-auto.js','utf8');const returned=await page.evaluate(code);
const result=await page.evaluate(`(()=>{var p=JSON.parse(window.__P.slice(13));return {count:p.courses.length,frame:p.courses.find(c=>c.name==='iframe数组课'),stats:p.stats}})()`);
if(result.count!==9||!result.frame||typeof returned!=='string')throw Error(JSON.stringify(result));
console.log('PASS 同源iframe明确课程数组 + collector返回JSON字符串 '+JSON.stringify(result));
