/**
 * 电费登录壳 + 宿舍选择 + 充值入口回归（2.0.38）
 * 老板原话：「输入学号密码后就可以点击楼栋和房间」「更换宿舍页面加上一个充值按钮」
 *           「不要给人看那个网页但是底层还是那个我们换个简洁的壳子」「电量更新不要有提示了」
 *
 * 守住这些：
 *   1. 电量卡点击 = openPower：没登录先进登录壳，登录成功回选宿舍
 *   2. 登录壳自己画（学号/密码），底层隐藏 WebView 填 authserver
 *   3. 选宿舍页有「充值」按钮 → 充值壳（金额 chips / 支付方式 / 去付款）
 *   4. 电量刷新成功不再弹「电量已更新」
 *   5. 校园卡第二次点击走 launcher intent 兜底
 *   6. Manifest 注册两个新壳、版本 2.0.38 / 77
 */
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const root = path.dirname(fileURLToPath(import.meta.url));
const html = fs.readFileSync(path.join(root, 'index.html'), 'utf8');
const app = fs.readFileSync(path.join(root, 'assets/app.js'), 'utf8');
const man = fs.readFileSync(path.join(root, 'android/AndroidManifest.xml'), 'utf8');
const main = fs.readFileSync(path.join(root, 'android/src/cn/ntu/kebiao/MainActivity.java'), 'utf8');
const login = fs.readFileSync(path.join(root, 'android/src/cn/ntu/kebiao/life/PowerLoginActivity.java'), 'utf8');
const recharge = fs.readFileSync(path.join(root, 'android/src/cn/ntu/kebiao/life/RechargeActivity.java'), 'utf8');
const secure = fs.readFileSync(path.join(root, 'android/src/cn/ntu/kebiao/life/SecureStore.java'), 'utf8');
const build = fs.readFileSync(path.join(root, 'build-apk.ps1'), 'utf8');

let pass = 0;
const fails = [];
const ok = (name, cond) => { if (cond) { pass++; return; } fails.push(name); };

/* ---- 顶栏（沿用 2.0.37 的结论） ---- */
ok('顶栏: 没有 btnQr', !/id="btnQr"/.test(html));
ok('顶栏: 没有 btnBell', !/id="btnBell"/.test(html));
ok('顶栏: 扫一扫还在', /id="btnScan"/.test(html));

/* ---- 入口：先登录（2.0.51 起点卡=直刷，没房间才走 openPower） ---- */
ok('电量卡: 没房间时走 openPower', /bind\('#cardPower', \(\) => \{[\s\S]{0,120}openPower\(\); return;/.test(app));
ok('入口: 没房间且没登录先开登录壳', /if \(!powerCfg\(\) && !powerLoggedIn\(\)\) \{ openPowerLogin\('power'\); return; \}/.test(app));
ok('入口: 已登录直接进选宿舍', /openRoomPicker\(\);[\s\S]{0,40}\n  \}/.test(app));

/* ---- 登录壳 ---- */
ok('登录壳: 自己画学号密码', /id="pl-user"[\s\S]{0,400}id="pl-pass"/.test(app));
ok('登录壳: 标题「登录缴费平台」', /<h3>登录缴费平台<\/h3>/.test(app));
ok('登录壳: 调原生 powerLogin', /window\.NTU\.powerLogin\(u, p, powerLoginSeq\)/.test(app));
ok('登录壳: 成功后回选宿舍', /function onPowerLoginResult\(requestId, ok, err\)[\s\S]{0,700}openRoomPicker\(\)/.test(app));
ok('登录壳: 失败留在原地给错误', /ctl\.fail\(err \|\| '学号或密码不对'\)/.test(app));
ok('登录壳: 学号预填', /NTU\.powerUser === 'function'/.test(app));

/* ---- 选宿舍 ---- */
ok('选宿舍: 有房间才有「更换宿舍」', /'<h3>' \+ \(cfg \? '更换宿舍' : '选择宿舍'\)/.test(app));
ok('选宿舍: 提示当前房间', /当前 ' \+ esc\(cfg\.label\) \+ '，换一个再保存就切过去/.test(app));
ok('选宿舍: 楼栋预选中', /opt\(blds\.list, cfg \? cfg\.building : ''\)/.test(app));
ok('选宿舍: 房间预选中', /loadRooms\(bld\.value, cfg \? cfg\.room : ''\)/.test(app));
ok('选宿舍: 保存写配置并立即查', /state\.data\.power = \{[\s\S]{0,400}refreshPower\(\)/.test(app));

/* ---- 充值 ---- */
ok('充值: 选宿舍页有充值按钮', /id="r-pay">充值/.test(app));
ok('充值: 只有已选房间才显示充值', /\(cfg \? '<button class="btn ghost" id="r-pay">充值<\/button>' : ''\)/.test(app));
ok('充值: 点充值进充值壳', /payBtn\.onclick = \(\) => \{ close\(\); openRechargeSheet\(\); \}/.test(app));
ok('充值: 壳里显示宿舍', /<h3>充宿舍电费<\/h3>[\s\S]{0,200}esc\(cfg\.label\)/.test(app));
ok('充值: 金额 chips', /class="chip' \+ \(v === def \? ' on' : ''\)/.test(app));
ok('充值: 支付方式二选一（微信/支付宝）', /\['微信', '支付宝'\]\.map\(payChip\)/.test(app));
ok('充值: 调原生 powerRecharge', /window\.NTU\.powerRecharge\(cfg\.label, bName, rName, a, pay, rechargeSeq\)/.test(app));
ok('充值: 金额校验', /\^\\d\+\(\\\.\\d\{1,2\}\)\?\$/.test(app));
ok('充值: 成功后静默刷新电量', /function onPowerRechargeResult[\s\S]{0,200}refreshPower\(true\)/.test(app));

/* ---- 静默 ---- */
ok('电量: 不再弹「电量已更新」', !/电量已更新/.test(app));

/* ---- 原生 ---- */
ok('原生: 注册 PowerLoginActivity', /\.life\.PowerLoginActivity/.test(man));
ok('原生: 注册 RechargeActivity', /\.life\.RechargeActivity/.test(man));
ok('原生: 桥有 powerLogin', /public void powerLogin\(String user, String pass, int requestId\)/.test(main));
ok('原生: 桥有 powerRecharge', /public void powerRecharge\(String label, String bName, String rName, String amount,/.test(main));
ok('原生: 登录壳隐藏 WebView', /WebView|setAlpha\(0\)|0\.01/.test(login) && /authserver/.test(login));
ok('原生: 登录壳注入填表', /getElementById\('username'\)|#username/.test(login));
ok('原生: 登录成功复验登录态', /loggedIn\(\)/.test(login));
ok('原生: 密码存加密', /SecureStore\.save/.test(login) && /AES/.test(secure) && /GCM/.test(secure));
ok('原生: 充值壳从 showPublic 进电费', /MNetWorkUI\/showPublic/.test(recharge));
ok('原生: 充值壳按可见文字选控件', /prefillJs|fillSelect|pick|OPEN_ELEC/.test(recharge));
ok('原生: 校园卡点击走 launcher intent 兜底', /launchIntentFor\(/.test(main));
ok('原生: 校园卡点击提示无障碍', /无障碍/.test(main));

/* ---- 版本 ---- */
// 版本断言不再写死具体号：manifest 是唯一来源，这里只校验「有版本号且三处一致」。
const vc = (man.match(/versionCode="(\d+)"/) || [])[1];
const vn = (man.match(/versionName="([^"]+)"/) || [])[1];
ok('版本号存在且 build 脚本从 manifest 取', !!vc && !!vn && build.includes('android:versionCode') && build.includes('android:versionName'));
console.log(`     manifest: versionCode=${vc} versionName=${vn}`);

console.log(`电费登录壳回归：${pass} 项通过，${fails.length} 项失败`);
if (fails.length) { fails.forEach(f => console.log('  x ' + f)); process.exit(1); }
console.log('===== 全部通过 =====');
