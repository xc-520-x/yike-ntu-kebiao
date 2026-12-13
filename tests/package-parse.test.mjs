// 用与 PickupActivity.collectPackages/walk 等价的实现，验证解析算法
function firstOf(o, keys) {
  for (const k of keys) {
    const v = o[k];
    if (typeof v === 'string' && v && v !== 'null') return v;
    if (typeof v === 'number') return String(v);
  }
  return '';
}
function walk(node, out, depth = 0) {
  if (!node || depth > 6 || out.length >= 60) return;
  if (Array.isArray(node)) { for (const x of node) walk(x, out, depth + 1); return; }
  if (typeof node !== 'object') return;
  const code = firstOf(node, ['waybillCode', 'mailNo', 'cpCode', 'billCode']);
  const pickup = firstOf(node, ['pickupCode', 'pickCode', 'takeCode', 'code', 'shortCode']);
  const name = firstOf(node, ['packageName', 'goodsName', 'itemName', 'title', 'cpName']);
  const station = firstOf(node, ['stationName', 'pickupPoint', 'shopName']);
  if (code || pickup) {
    out.push({ code, pickup, name, station, status: firstOf(node, ['statusName', 'statusDesc', 'status']) });
    return;
  }
  for (const k of Object.keys(node)) {
    const v = node[k];
    if (v && typeof v === 'object') walk(v, out, depth + 1);
  }
}

// 三种可能的响应形状，模拟真实网关的嵌套
const fixtures = {
  '嵌套 data.data.list': {
    ret: ['SUCCESS::调用成功'],
    data: { data: { list: [
      { waybillCode: 'YT1234567890', pickupCode: '8-2-1024', packageName: '衣服', stationName: '南通大学菜鸟驿站', statusDesc: '待取件' },
      { waybillCode: 'SF9876543210', pickupCode: '3-1-0077', packageName: '书', stationName: '南通大学菜鸟驿站' },
    ] } },
  },
  '直接数组': {
    ret: ['SUCCESS::调用成功'],
    data: [{ mailNo: 'ZT5555', pickCode: 'A-12', title: '零食' }],
  },
  '包裹字段代际差异（只有 code）': {
    ret: ['SUCCESS::调用成功'],
    data: { result: { packages: [{ code: '5-3-0210', itemName: '日用品' }] } },
  },
  '空列表': { ret: ['SUCCESS::调用成功'], data: { data: { list: [] } } },
};

let pass = 0, fail = 0;
for (const [label, json] of Object.entries(fixtures)) {
  const out = [];
  walk(json, out);
  const ok = label === '空列表' ? out.length === 0 : out.length > 0 && out.every(p => p.pickup || p.code);
  console.log(`${ok ? 'PASS' : 'FAIL'}  ${label}  -> ${JSON.stringify(out)}`);
  ok ? pass++ : fail++;
}

// 关键回归：不能把外层容器当包裹
const noisy = { ret: ['SUCCESS::调用成功'], data: { data: { total: 2, list: [{ waybillCode: 'X1', pickupCode: 'P1' }], extra: { title: '这是容器标题不是包裹' } } } };
const out2 = [];
walk(noisy, out2);
const ok2 = out2.length === 1 && out2[0].code === 'X1';
console.log(`${ok2 ? 'PASS' : 'FAIL'}  不把带 title 的容器误判成包裹  -> ${JSON.stringify(out2)}`);
ok2 ? pass++ : fail++;

console.log(`\n===== ${pass}/${pass + fail} 通过 =====`);
process.exit(fail ? 1 : 0);
