// 验证 WalletStore.EXTRACT_JS 的等价逻辑
function extract(t) {
  if (!t) return '';
  let m = t.match(/余额[^0-9\-]{0,6}(-?\d+(?:\.\d{1,2})?)/);
  if (m) return m[1];
  let m2 = t.match(/(?:卡内余额|账户余额|可用余额|当前余额)[^0-9\-]{0,6}(-?\d+(?:\.\d{1,2})?)/);
  if (m2) return m2[1];
  return '';
}

const cases = [
  ['卡内余额：12.34 元', '12.34'],
  ['余额 0.36', '0.36'],
  ['账户余额: 122.90 元', '122.90'],
  ['当前余额：5', '5'],
  ['余额：**', ''],
  ['暂无余额信息', ''],
  ['查询余额 请先登录', ''],
  ['卡内余额 -3.50 元', '-3.50'],
  ['消费记录 12.00 余额 88.80', '88.80'],
];

let pass = 0, fail = 0;
for (const [text, want] of cases) {
  const got = extract(text);
  const ok = got === want;
  console.log(`${ok ? 'PASS' : 'FAIL'}  "${text}"  →  "${got}"${ok ? '' : '  期望 "' + want + '"'}`);
  ok ? pass++ : fail++;
}
console.log(`\n===== ${pass}/${pass + fail} 通过 =====`);
process.exit(fail ? 1 : 0);