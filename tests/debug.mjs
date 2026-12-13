import { setTimeout as sleep } from 'node:timers/promises';
const PORT = 9222;
const APP = 'http://127.0.0.1:8137/index.html';
const targets = await (await fetch(`http://127.0.0.1:${PORT}/json/list`)).json();
console.log(targets.map(t => t.type + ' ' + t.url).join('\n'));
const page = targets.find(t => t.type === 'page');
const ws = new WebSocket(page.webSocketDebuggerUrl);
await new Promise(r => ws.onopen = r);
let id = 0; const pending = new Map();
ws.onmessage = ev => {
  const m = JSON.parse(ev.data);
  if (m.id && pending.has(m.id)) { pending.get(m.id)(m); pending.delete(m.id); return; }
  if (m.method === 'Runtime.exceptionThrown') console.log('EXC:', JSON.stringify(m.params.exceptionDetails.exception?.description || m.params.exceptionDetails.text).slice(0, 600));
  if (m.method === 'Runtime.consoleAPICalled') console.log('CONSOLE:', m.params.args.map(a => a.value ?? a.description).join(' '));
  if (m.method === 'Log.entryAdded') console.log('LOG:', m.params.entry.level, m.params.entry.text.slice(0, 300));
};
const send = (method, params = {}) => { const mid = ++id; ws.send(JSON.stringify({ id: mid, method, params })); return new Promise(res => pending.set(mid, res)); };
await send('Runtime.enable'); await send('Log.enable'); await send('Page.enable');
await send('Page.navigate', { url: APP });
await sleep(2500);
const r = await send('Runtime.evaluate', { expression: `JSON.stringify({kb: typeof KB, preset: typeof NTU_PRESET, app: typeof window.__KB_APP__, blocks: document.querySelectorAll('.blk').length, title: document.title, body: document.body.innerText.slice(0,120)})`, returnByValue: true });
console.log('STATE:', r.result?.result?.value);
ws.close();
