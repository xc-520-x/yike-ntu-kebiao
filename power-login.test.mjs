// 电费 B 版（统一身份认证登录口）回归：静态断言 + 真实链路探针
import fs from 'node:fs';
import assert from 'node:assert/strict';

const root = new URL('./', import.meta.url);
const appJs = fs.readFileSync(new URL('./assets/app.js', root), 'utf8');
const campus = fs.readFileSync(new URL('./android/src/cn/ntu/kebiao/life/CampusWebActivity.java', root), 'utf8');
const powerApi = fs.readFileSync(new URL('./android/src/cn/ntu/kebiao/life/PowerApi.java', root), 'utf8');

const checks = [];
const check = (name, ok, note = '') => { checks.push([name, ok, note]); };

const SSO = 'https://pay.ntu.edu.cn/signAuthentication?url=openUserPayProList';

check('app.js 用统一身份认证登录口（不是 pay 根页）', appJs.includes('signAuthentication?url=openUserPayProList'));
check('app.js 已删掉失效路由 elecdetails5118E017', !appJs.includes('elecdetails5118E017'));
check('CampusWebActivity 电费入口也用登录口', campus.includes('signAuthentication?url=openUserPayProList'));
check('代码里不再残留失效电费路由', !campus.includes('elecdetails5118E017"'));
check('PowerApi 三个查询都带登录 Cookie', powerApi.includes('setRequestProperty("Cookie", cookie())'));
check('PowerApi 带 X-Requested-With（接口要这个头）', powerApi.includes('X-Requested-With'));
check('PowerApi 把 HTML 响应判成未登录', powerApi.includes('NO_LOGIN'));

// ── 真实链路：pay 的 SSO 入口必须把 service 指回自己 ─────────────────
const UA = 'Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36';
let chainOk = false, chainNote = '';
try {
  const r = await fetch(SSO, { headers: { 'User-Agent': UA }, redirect: 'manual' });
  const body = await r.text();
  const m = body.match(/authserver\.ntu\.edu\.cn\/authserver\/login\?service=([^'"]+)/);
  if (m) {
    const service = decodeURIComponent(m[1]);
    chainOk = service.includes('pay.ntu.edu.cn/signAuthentication?url=openUserPayProList');
    chainNote = `service=${service}`;
  } else {
    chainNote = `HTTP ${r.status} 未找到 authserver 跳转；body=${body.slice(0, 120)}`;
  }
} catch (e) {
  chainNote = 'ERR ' + e.message;
}
check('pay SSO 入口 → authserver，service 指回本入口', chainOk, chainNote);

// ── 未登录时接口必须要求登录（证明鉴权生效，不是随便就能读）──────────
let needLogin = false, loginNote = '';
try {
  const r = await fetch('https://pay.ntu.edu.cn/querybuildingList', {
    method: 'POST',
    redirect: 'manual',
    headers: { 'User-Agent': UA, 'Content-Type': 'application/x-www-form-urlencoded' },
    body: 'eletype=4&factorycode=E017&sign=qixiu',
  });
  const loc = r.headers.get('location') || '';
  needLogin = (r.status === 302 && /innerUserLogin|sysAccounting|openLogin/i.test(loc))
    || (r.status === 200 && (r.headers.get('content-type') || '').includes('text/html'));
  loginNote = `HTTP ${r.status} loc=${loc}`;
} catch (e) {
  loginNote = 'ERR ' + e.message;
}
check('未登录查电量被挡回登录', needLogin, loginNote);

let pass = 0;
for (const [name, ok, note] of checks) {
  console.log(`${ok ? 'PASS' : 'FAIL'} ${name}${note ? '  -> ' + note : ''}`);
  if (ok) pass++;
}
console.log(`${pass}/${checks.length} passed`);
assert.equal(pass, checks.length);
