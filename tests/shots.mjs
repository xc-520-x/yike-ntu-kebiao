/* 生成交付截图：桌面浅色 / 桌面深色 / 手机窄屏
 * 用法：node tests/shots.mjs（需 Edge CDP 9222 + 本地 8137 服务）
 */
import { setTimeout as sleep } from 'node:timers/promises';
import { writeFileSync, mkdirSync } from 'node:fs';

const PORT = 9222;
const BASE = 'http://127.0.0.1:8137';
const OUT = 'docs/shots';
mkdirSync(OUT, { recursive: true });

const page = await (await fetch(`http://127.0.0.1:${PORT}/json/new?${encodeURIComponent(BASE + '/index.html')}`, { method: 'PUT' })).json();
const ws = new WebSocket(page.webSocketDebuggerUrl);
await new Promise(r => ws.onopen = r);
let id = 0; const pending = new Map();
ws.onmessage = e => { const m = JSON.parse(e.data); if (m.id && pending.has(m.id)) { pending.get(m.id)(m); pending.delete(m.id); } };
const send = (m, p = {}) => { const i = ++id; ws.send(JSON.stringify({ id: i, method: m, params: p })); return new Promise(r => pending.set(i, r)); };
const ev = async x => (await send('Runtime.evaluate', { expression: x, returnByValue: true, awaitPromise: true })).result?.result?.value;

await send('Page.enable'); await send('Runtime.enable'); await send('Network.enable');
await send('Network.setCacheDisabled', { cacheDisabled: true });
await send('Page.navigate', { url: BASE + '/index.html?v=' + Date.now() });
await sleep(1600);
await ev(`(async () => { const rs = await navigator.serviceWorker.getRegistrations(); for (const r of rs) await r.unregister(); return true; })()`);
await send('Page.reload', { ignoreCache: true });
await sleep(1600);

await send('Emulation.setDeviceMetricsOverride', { width: 1440, height: 1000, deviceScaleFactor: 1, mobile: false });
// 清掉测试遗留数据，回到演示课表
await ev(`localStorage.clear()`);
await send('Page.reload', { ignoreCache: true });
await sleep(1600);
await ev(`document.documentElement.dataset.theme === 'dark' && document.querySelector('#btnTheme').click()`);
await sleep(400);
let shot = await send('Page.captureScreenshot', { format: 'png' });
writeFileSync(`${OUT}/desktop-light.png`, Buffer.from(shot.result.data, 'base64'));
console.log('wrote docs/shots/desktop-light.png');

// 深色
await ev(`document.querySelector('#btnTheme').click()`);
await sleep(500);
shot = await send('Page.captureScreenshot', { format: 'png' });
writeFileSync(`${OUT}/desktop-dark.png`, Buffer.from(shot.result.data, 'base64'));
console.log('wrote docs/shots/desktop-dark.png');

// 打开加课面板
await ev(`document.querySelector('#btnAdd').click()`);
await sleep(400);
shot = await send('Page.captureScreenshot', { format: 'png' });
writeFileSync(`${OUT}/course-sheet.png`, Buffer.from(shot.result.data, 'base64'));
console.log('wrote docs/shots/course-sheet.png');
await ev(`document.querySelector('#sheetHost').innerHTML = ''`);

// 手机窄屏（浅色）
await ev(`document.querySelector('#btnTheme').click()`);
await send('Emulation.setDeviceMetricsOverride', { width: 390, height: 844, deviceScaleFactor: 2, mobile: true });
await sleep(600);
shot = await send('Page.captureScreenshot', { format: 'png' });
writeFileSync(`${OUT}/mobile.png`, Buffer.from(shot.result.data, 'base64'));
console.log('wrote docs/shots/mobile.png');

ws.close();
