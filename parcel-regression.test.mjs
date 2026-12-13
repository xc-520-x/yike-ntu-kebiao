import fs from 'node:fs';
import assert from 'node:assert/strict';

const source = fs.readFileSync(new URL('./android/src/cn/ntu/kebiao/life/PickupActivity.java', import.meta.url), 'utf8');
const checks = [
  ['分页请求包含站点类型', /"stationType"\s*:\s*\\"XY\\"|\\"stationType\\":\\"XY\\"/.test(source) && source.includes('pageSize')],
  ['解析真实站点聚合路径', source.includes('stationPackageAssembleList') && source.includes('groupList') && source.includes('certainPickupWaybillList') && source.includes('waybillNo')],
  ['过滤已签收与非待取状态', source.includes('signTime') && source.includes('pickedWaybill') && source.includes('"3"')],
  ['取件码只来自 pickupCode，脱敏码不展示', /firstOf\(pkg, "pickupCode"\)/.test(source) && !/firstOf\(pkg, "pickupCode",/.test(source) && source.includes('pickup.contains("*")') && source.includes('取件码未公开')],
  ['身份码之外的包裹入口', (source.includes('查看待取件') || source.includes('代取快递')) && source.includes('fetchPackages')],
  ['包裹失败有独立提示', source.includes('包裹请求失败') && source.includes('explain(')],
  ['回前台立即刷新', /onResume\(\)[\s\S]*?fetchPackages\(/.test(source)],
  ['过期账号清理旧列表并屏蔽旧响应', source.includes('requestEpoch++') && source.includes('packageBox.removeAllViews()') && source.includes('epoch == requestEpoch')],
  ['身份码失败后仍发包裹请求', /requestMtopNative\(boolean packagesOnly, int epoch\)[\s\S]*?requestPackagePages\(epoch, packagesOnly, identityOk\)/.test(source)],
  // ── 2026-12-11 协议化改造后的不变量 ──────────────────────────────
  ['登录判据是双标记，不再单看 cookie2', source.includes('TaobaoCookie') && source.includes('authenticated()') && !source.includes('readCookieHeader') && !/contains\("cookie2"\)/.test(source)],
  ['登录走短信协议（4 位码），不再借 WebView 登录态', source.includes('TaobaoSmsLogin') && source.includes('sendSms') && source.includes('doLogin')],
  ['凭据整串落盘（SessionStore 加密）', source.includes('saveCredential') && source.includes('restoreCredential') && source.includes('new SessionStore(this)')],
  ['取数前先探活，探不通就清凭据', source.includes('verifyAndFetch') && source.includes('TaobaoMtop.alive') && source.includes('clearCredential')],
  ['WebView 只用于风控兜底，且只有一处借 Cookie', source.includes('webviewCookieHeader') && source.includes('mergeWebviewCookie') && source.includes('needRisk')],
];
let pass = 0;
for (const [name, ok] of checks) { console.log(`${ok ? 'PASS' : 'FAIL'} ${name}`); if (ok) pass++; }
console.log(`${pass}/${checks.length} passed`);
assert.equal(pass, checks.length);
