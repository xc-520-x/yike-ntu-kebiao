/**
 * 身份码读取提速回归（2.0.36）
 * 老板原话：「身份码读取变慢了，优化代码，加快读取，减短等待时间」
 *
 * 守住六条：
 *   1. mtop 超时收紧（连接 6s / 读 9s）且最多两次，不允许退回 15s+20s+3 次
 *   2. 令牌复用：同账号上次成功用过的 _m_h5_tk 直接塞回 jar，首轮就带有效 sign
 *   3. 身份码本机缓存 170 秒（秒显），进页面先读缓存、不开页面也能预热
 *   4. 缓存新鲜时不探活、不重取身份码，只补待取件
 *   5. WebView 懒加载 + 包裹分页 3 页 × 20
 *   6. 状态栏打真实耗时，改快了改慢了都看得见
 */
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const root = path.dirname(fileURLToPath(import.meta.url));
const read = rel => fs.readFileSync(path.join(root, rel), 'utf8');

let pass = 0;
const fails = [];
function ok(name, cond) {
  if (cond) { pass++; return; }
  fails.push(name);
}

const mtop = read('android/src/cn/ntu/kebiao/life/TaobaoMtop.java');
ok('mtop: 连接超时 6s', /CONNECT_TIMEOUT_MS\s*=\s*6000/.test(mtop));
ok('mtop: 读超时 9s', /READ_TIMEOUT_MS\s*=\s*9000/.test(mtop));
ok('mtop: 最多两次', /MAX_ATTEMPTS\s*=\s*2\b/.test(mtop));
ok('mtop: 退避 220ms', /BACKOFF_MS\s*=\s*220L/.test(mtop));
ok('mtop: 用常量而非硬写超时', /setConnectTimeout\(CONNECT_TIMEOUT_MS\)/.test(mtop) && /setReadTimeout\(READ_TIMEOUT_MS\)/.test(mtop));
ok('mtop: 旧值已清除', !/setConnectTimeout\(15000\)/.test(mtop) && !/sleep\(400L/.test(mtop));
ok('mtop: 令牌缓存表', /TOKEN_CACHE/.test(mtop) && /TOKEN_CACHE\.get\(jar\.fingerprint\(\)\)/.test(mtop));
ok('mtop: 成功后回写令牌', /TOKEN_CACHE\.put\(jar\.fingerprint\(\), freshToken\)/.test(mtop));
ok('mtop: 同账号串行化', /ACCOUNT_LOCKS\.computeIfAbsent/.test(mtop) && /synchronized \(lock\)/.test(mtop));

const pick = read('android/src/cn/ntu/kebiao/life/PickupActivity.java');
const pickBeforeEnsureWeb = pick.split('private void ensureWeb()')[0];
ok('pickup: 缓存 170s', /CACHE_TTL_MS\s*=\s*170_000L/.test(pick));
ok('pickup: 有新鲜标记', /private boolean identityFresh/.test(pick));
ok('pickup: 进页面先显缓存', /boolean cachedShown = showCachedIdentity\(\)/.test(pick));
ok('pickup: 缓存新鲜跳过探活', /if \(identityFresh\) \{[\s\S]{0,240}startRequest\(true\)/.test(pick));
ok('pickup: 缓存新鲜跳过身份码接口', /if \(!packagesOnly && identityFresh\)/.test(pick));
ok('pickup: 新码落盘', /private void saveIdentity\(/.test(pick) && /saveIdentity\(identity, phone\)/.test(pick));
ok('pickup: 刷新不清旧码', /if \(lastCode\.isEmpty\(\)\) \{[\s\S]{0,200}identitySection\.setVisibility\(View\.GONE\)/.test(pick));
ok('pickup: 手动刷新强制走网络', /private void fetchIdentity\(\) \{\s*identityFresh = false;/.test(pick));
ok('pickup: WebView 懒加载', /private void ensureWeb\(\)/.test(pick)
  && /webHolder = new android\.widget\.FrameLayout\(this\)/.test(pick)
  && !/new WebView\(this\)/.test(pickBeforeEnsureWeb));
ok('pickup: 包裹 3 页 × 20', /page <= 3; page\+\+/.test(pick) && /pageSize\\":20/.test(pick));
ok('pickup: 状态栏打真实耗时', /String\.format\(java\.util\.Locale\.CHINA, "%.1fs"/.test(pick));

const pre = read('android/src/cn/ntu/kebiao/life/Prefetch.java');
ok('prefetch: 独立预热入口', /public static void identity\(final Context context\)/.test(pre));
ok('prefetch: 与页面同 TTL', /TTL_MS = 170_000L/.test(pre));
ok('prefetch: 同样的偏好键', ['id_code', 'id_phone', 'id_at'].every(k => pre.includes('"' + k + '"')));
ok('prefetch: 并发去重', /private static volatile boolean running/.test(pre));

const main = read('android/src/cn/ntu/kebiao/MainActivity.java');
ok('main: prefetchIdentity 桥', /public void prefetchIdentity\(\)/.test(main) && /Prefetch\.identity\(MainActivity\.this\)/.test(main));

const appjs = read('assets/app.js');
ok('app.js: 启动即预热', /NTU\.prefetchIdentity\(\)/.test(appjs));

const man = read('android/AndroidManifest.xml');
const vc = Number((man.match(/android:versionCode="(\d+)"/) || [])[1] || 0);
ok('版本 ≥ 2.0.36 / 75（含本次提速）', vc >= 75 && /versionName="2\.0\.\d+"/.test(man));

console.log(`身份码提速回归：${pass} 项通过，${fails.length} 项失败`);
if (fails.length) { fails.forEach(f => console.log('  x ' + f)); process.exit(1); }
console.log('===== 全部通过 =====');
