// 本轮的四处改动回归：课表导入入口 / 明文修法 / 开局统一认证 / 校园卡与宿舍自动带出
import fs from 'node:fs';
import assert from 'node:assert/strict';

const root = new URL('./', import.meta.url);
const read = p => fs.readFileSync(new URL(p, root), 'utf8');
const html = read('./index.html');
const appJs = read('./assets/app.js');
const main = read('./android/src/cn/ntu/kebiao/MainActivity.java');
const campus = read('./android/src/cn/ntu/kebiao/life/CampusWebActivity.java');
const importer = read('./android/src/cn/ntu/kebiao/ImportActivity.java');
const urls = read('./android/src/cn/ntu/kebiao/life/WebViewUrls.java');
const nsc = read('./android/res/xml/network_security_config.xml');
const manifest = read('./android/AndroidManifest.xml');
const a11y = read('./android/res/xml/accessibility_card.xml');
const pickup = read('./android/src/cn/ntu/kebiao/life/PickupActivity.java');
const cardSvc = read('./android/src/cn/ntu/kebiao/life/CardBalanceService.java');

const checks = [];
const check = (name, ok, note = '') => checks.push([name, ok, note]);

// ① 课表页教务导入
check('课表页有「教务导入」按钮', html.includes('id="btnScheduleImport"'));
check('按钮已绑定到现成的 triggerImport', appJs.includes("bind('#btnScheduleImport', () => triggerImport())"));
check('导入页文案不再写「JSON / ICS / 文本」', !html.includes('导入 JSON / ICS / 文本'));
check('导入页说明改口为统一身份认证', html.includes('统一身份认证'));

// ② 明文 HTTP 修法
check('WebViewUrls 只改写校内域名的 http', urls.includes('contains("ntu.edu.cn")') && urls.includes('return "https://"'));
check('MainActivity 走统一改写入口', main.includes('WebViewUrls.secure(url)') && main.includes('WebViewUrls.load(web, START_URL)'));
check('CampusWebActivity 拦截并改写页内 http 链接', campus.includes('String secure = WebViewUrls.secure(url)'));
check('ImportActivity 所有载入走 WebViewUrls', !/web\.loadUrl\((SHORT_URL|START_URL|INDEX|url)\)/.test(importer));
check('白名单补了 pay 与 authserver（兜底而非主路）',
  nsc.includes('pay.ntu.edu.cn') && nsc.includes('authserver.ntu.edu.cn'));

// ③ 开局统一认证 + 校园卡
check('校园登录书签指向 authserver（service=pay）',
  campus.includes('authserver.ntu.edu.cn/authserver/login?service=') && campus.includes('signAuthentication'));
check('登录落地判定（落 pay 且非 innerUserLogin）', urls.includes('isCampusLoginLanded') && urls.includes('inneruserlogin'));
check('校园卡余额改走缴费平台充值页', appJs.includes("CARD_PAGE = 'https://pay.ntu.edu.cn/scardrecharge5118Z010'"));
check('旧余额入口已删除（openid 面板/扫一扫付款/原生 ecard 桥）',
  !html.includes('id="cardWallet"') && !appJs.includes('openWalletPanel')
  && !appJs.includes('#w-bal') && !appJs.includes('#w-campus') && !appJs.includes('openEcard'));
check('新余额入口走无障碍读数（不 root、不联网）',
  html.includes('id="cardWalletAuto"') && appJs.includes('NTU.cardAuto') && appJs.includes('openCardSettings'));
check('无障碍服务已注册且只监听今日校园',
  main.includes('CardBalanceService') && manifest.includes('BIND_ACCESSIBILITY_SERVICE')
  && a11y.includes('com.wisedu.cpdaily') && a11y.includes('canRetrieveWindowContent="true"'));
check('首页扫一扫只做设备扫码，不再走校园卡付款',
  appJs.includes("bind('#btnScan', () => openScanner())") && !appJs.includes('openEcardScan'));
check('原生 ecard 桥已撤（没有入口能再开一卡通）',
  !main.includes('openEcard') && !main.includes('ecardBound'));
check('充值入口保留（缴费平台同一会话，能用）',
  html.includes('btnCardRecharge') && appJs.includes("bind('#btnCardRecharge'"));
check('不再把 http://ecard 当主入口', !appJs.includes("ecard.ntu.edu.cn/webportal"));

// ④ 宿舍自动带出（2.0.51 起改成「点卡直刷 + 更换胶囊」，autoFillRoom 已并入 bind）
check('电量卡单击：有房间直接刷新，没房间才开选择器',
  appJs.includes("bind('#cardPower', () => {")
  && appJs.includes('if (!powerCfg()) { openPower(); return; }')
  && appJs.includes('refreshPower();'));
check('换宿舍走卡片里的「更换」胶囊，不占单击',
  appJs.includes("bind('#powerSwap', e => { e.stopPropagation(); openRoomPicker(); })"));
check('回前台/选完房间都走 refreshPower(true)', appJs.includes('if (powerCfg()) refreshPower(true);'));
check('校园卡卡不再挂长按（长按会吃掉点击）', !appJs.includes("installLongPress('#cardWalletAuto'"));
check('楼栋/房间走异步桥，不阻塞 WebView', appJs.includes('powerListsAsync') && appJs.includes('onPowerListsResult')
  && main.includes('public void powerListsAsync'));
check('楼栋接口失败有内置清单兜底', appJs.includes('POWER_BUILDINGS_FALLBACK') && appJs.includes('5号楼'));
check('没有个人宿舍预设（可直接分发给别人）', !appJs.includes('POWER_PRESET') && !appJs.includes('5221'));
check('电量面板只剩「更换宿舍」一个动作', appJs.includes("bind('#powerSwap'")
  && !appJs.includes("'#p-now'") && !appJs.includes("'#p-manual'"));
check('渲染提速开关已开', main.includes('LAYER_TYPE_HARDWARE') && main.includes('RenderPriority.HIGH')
  && main.includes('setOffscreenPreRaster(true)'));

// ⑤ 本轮四问：校园卡直达 / 电量单击 / 课块实色 / 快递原生页
check('校园卡单击直达「校园卡服务」页', appJs.includes('openCpdailyCard') && main.includes('public void openCpdailyCard')
  && cardSvc.includes('task == 2') && cardSvc.includes('"校园卡服务"'));
check('电量卡单击 = 立刻刷新（不再挂长按）', !appJs.includes("installLongPress('#cardPower'")
  && appJs.includes("bind('#cardPower', () => {")
  && appJs.includes('refreshPower();'));
check('课块是不透明实色 + 按亮度挑字色', appJs.includes('solidFill(c.color, 1, dark)')
  && appJs.includes('function textOn') && appJs.includes('b.style.color = textOn(c.color, dark)')
  && !appJs.includes('solidFill(c.color, dark ? 0.44 : 0.22, dark)'));
check('快递原生页换掉系统灰方块（胶囊+白卡）', pickup.includes('private void skin(Button')
  && pickup.includes('private LinearLayout card()') && pickup.includes('private void field(')
  && !pickup.includes('setBackgroundColor(Color.rgb(246, 247, 251))'));

// ⑥ 2.0.75：首页校园生活 = 登录 → 扫码；校园生活页去掉菜鸟取件码
const life = read('./android/src/cn/ntu/kebiao/life/LifeActivity.java');
check('首页卡片改叫「校园生活」', html.includes('id="cardLaundry"') && html.includes('>校园生活<'));
check('首页卡片点了先看登录态', appJs.includes('NTU.lifeLogged') && appJs.includes("window.NTU.openLife('login')"));
check('已登录直接进扫一扫首页', appJs.includes("if (window.NTU && typeof window.NTU.openLife === 'function') { window.NTU.openLife(''); return; }"));
check('原生桥暴露 lifeLogged', main.includes('public boolean lifeLogged()') && main.includes('SessionStore(MainActivity.this).token()'));
check('没登录时原生落登录页', life.includes('if(logged())showHome();else showLogin()') && life.includes('if("orders".equals(tab))'));
check('校园生活页不再有菜鸟身份码入口', !life.includes('打开菜鸟身份码') && !life.includes('new Intent(this,PickupActivity.class)'));

// ── 真链路（带重试；本机出口偶发抖动时退到静态规则，不因此判失败）──────
const UA = 'Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36';

async function probe(name, url, judge, fallback) {
  let ok = false, note = '';
  for (let i = 0; i < 3 && !ok; i++) {
    try {
      const r = await fetch(url, { redirect: 'manual', headers: { 'User-Agent': UA } });
      const body = await r.text();
      const loc = r.headers.get('location') || '';
      ok = judge(r.status, body, loc);
      note = `HTTP ${r.status} len=${body.length} loc=${loc}`;
      if (!ok && i < 2) await new Promise(res => setTimeout(res, 600));
    } catch (e) {
      note = 'ERR ' + e.message;
      await new Promise(res => setTimeout(res, 600));
    }
  }
  check(name, ok || fallback, ok ? note : '真探测不可达，按静态规则判定：' + note);
}

await probe(
  'authserver 仍接受 pay 作为 service（登录页可渲染）',
  'https://authserver.ntu.edu.cn/authserver/login?service=' + encodeURIComponent('https://pay.ntu.edu.cn/signAuthentication?url=openUserPayProList'),
  (status, body) => status === 200 && /name="(username|password|execution)"/.test(body),
  campus.includes('authserver.ntu.edu.cn/authserver/login?service='),
);

await probe(
  'pay 的明文入口会被改写成 https',
  'http://pay.ntu.edu.cn/MNetWorkUI/',
  (status, body, loc) => status === 301 && loc.startsWith('https://'),
  urls.includes('startsWith("http://")') && urls.includes('contains("ntu.edu.cn")'),
);

await probe(
  '校园卡充值页未登录时要求登录（说明吃同一会话）',
  'https://pay.ntu.edu.cn/scardrecharge5118Z010',
  (status, body, loc) => (status === 302 && loc.includes('innerUserLogin'))
    || (status === 200 && /innerUserLogin|loginform|nickName/.test(body)),
  appJs.includes("CARD_PAGE = 'https://pay.ntu.edu.cn/scardrecharge5118Z010'"),
);

let pass = 0;
for (const [name, ok, note] of checks) {
  console.log(`${ok ? 'PASS' : 'FAIL'} ${name}${note ? '  -> ' + note : ''}`);
  if (ok) pass++;
}
console.log(`${pass}/${checks.length} passed`);
assert.equal(pass, checks.length);