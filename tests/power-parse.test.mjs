// 用实测返回结构验证 PowerApi 的解析逻辑（等价实现）
function parseBuildings(o) {
  const out = [];
  for (const b of (o.buildinglist || [])) out.push({ id: String(b.buildingid ?? ''), name: String(b.buildingname ?? '') });
  return out;
}
function parseRooms(o) {
  const out = [];
  for (const r of (o.roomlist || [])) out.push({ id: String(r.roomid ?? ''), name: String(r.roomname ?? '') });
  return out;
}
function parseBalance(o) {
  if (o.returncode !== 'SUCCESS') throw new Error(o.returnmsg || o.returncode);
  const v = Number(o.balance);
  if (!Number.isFinite(v)) throw new Error('balance 非数字');
  return v;
}

// 实测样本（2026-12-09，启秀校区 5号楼）
const F_BLD = { buildinglist: [
  { buildingid: '1', buildingname: '1号楼' },
  { buildingid: '14', buildingname: '5号楼' },
  { buildingid: '54', buildingname: '北区21号楼' },
], returncode: 'SUCCESS', returnmsg: 'ok' };
const F_ROOM = { roomlist: [
  { roomid: '5061', roomname: '5208' },
  { roomid: '5221', roomname: '5101' },
], returncode: 'SUCCESS', returnmsg: 'ok' };
const F_SYDL = { balance: 59.120117, returncode: 'SUCCESS', returnmsg: 'ok' };
const F_FAIL = { returncode: 'FAIL', returnmsg: '房间不存在' };
const F_EMPTY = { returncode: 'SUCCESS' };

let pass = 0, fail = 0;
const t = (label, fn, check) => {
  let ok = false, err = '';
  try { ok = check(fn()); } catch (e) { err = e.message; }
  console.log(`${ok ? 'PASS' : 'FAIL'}  ${label}${err ? '  (' + err + ')' : ''}`);
  ok ? pass++ : fail++;
};

t('楼栋列表解析', () => parseBuildings(F_BLD), r => r.length === 3 && r[1].id === '14' && r[1].name === '5号楼');
t('房间列表解析', () => parseRooms(F_ROOM), r => r.length === 2 && r[1].id === '5221' && r[1].name === '5101');
t('电量解析为数字', () => parseBalance(F_SYDL), v => Math.abs(v - 59.120117) < 1e-9);
try { parseBalance(F_FAIL); console.log('FAIL  失败响应未抛错'); fail++; }
catch (e) { console.log('PASS  失败响应抛错 -> ' + e.message); pass++; }
try { parseBalance(F_EMPTY); console.log('FAIL  缺 balance 未抛错'); fail++; }
catch (e) { console.log('PASS  缺 balance 抛错 -> ' + e.message); pass++; }

console.log(`\n===== ${pass}/${pass + fail} 通过 =====`);
process.exit(fail ? 1 : 0);
