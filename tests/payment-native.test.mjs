import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
const file = new URL('../android/src/cn/ntu/kebiao/life/CampusWebActivity.java', import.meta.url);
const s = readFileSync(file, 'utf8');
const checks = [
  ['no locally generated payment barcode', !/showCodeDialog|BarcodeFormat|MultiFormatWriter|\\d\{16,24\}/.test(s)],
  ['official payment capability explicitly marked unavailable', s.includes('当前没有取得可核验的接口') && s.includes('主扫支付')],
  // 2.0.3x 起统一走 WebViewUrls.load（会带上 Referer/UA 与首屏优化），这里跟随实现，
  // 断言点仍是「打开充值页面」这个按钮必须落到 BOOKMARKS[1]（缴费平台），不能是自造地址。
  ['official recharge linked through confirmed bookmark', /setPositiveButton\("打开充值页面"[\s\S]*?WebViewUrls\.load\(web,\s*BOOKMARKS\[1\]\[1\]\)/.test(s)],
  ['campus card link is copied from official host only', s.includes('ClipboardManager') && s.includes('card.ntu.edu.cn/home/openHomePage') && s.includes('current.startsWith("https://card.ntu.edu.cn/")')],
  ['wallet extraction restricted to exact official hosts', s.includes('"ecard.ntu.edu.cn".equalsIgnoreCase(host)') && s.includes('"card.ntu.edu.cn".equalsIgnoreCase(host)') && s.includes('sourceUrl.equals(web.getUrl())')],
  ['invalid balances rejected', s.includes('!Double.isFinite(d) || d < 0')],
  ['site Javascript alerts remain visible', !s.includes('result.confirm()')],
];
for (const [name, ok] of checks) {
  console.log(`${ok ? 'PASS' : 'FAIL'} ${name}`);
  assert.ok(ok, name);
}
console.log(`PASS ${checks.length} payment native checks`);
