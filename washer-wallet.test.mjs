// 钱包已按老板要求移除；洗衣机主链（扫码→套餐→下单→支付宝→启动）必须还在
import fs from 'node:fs';
import assert from 'node:assert/strict';

const root = new URL('./', import.meta.url);
const life = fs.readFileSync(new URL('./android/src/cn/ntu/kebiao/life/LifeActivity.java', root), 'utf8');
const apiClient = fs.readFileSync(new URL('./android/src/cn/ntu/kebiao/life/ApiClient.java', root), 'utf8');

const checks = [];
const check = (name, ok, note = '') => checks.push([name, ok, note]);

// ① 钱包相关：全部不许再出现
check('钱包余额接口已移除', !life.includes('"user/balance"'));
check('钱包支付接口已移除', !life.includes('"pay/unify/pay"'));
check('钱包字段与按钮已移除', !life.includes('walletAmount') && !life.includes('walletText') && !life.includes('余额支付'));
check('首页不再有「生活轻享钱包」卡', !life.includes('生活轻享钱包'));

// ② 洗衣机主链：一样不能少
check('扫码走 goods/scan/v2', life.includes('"goods/scan/v2"'));
check('设备详情 / SKU', life.includes('"goods/normal/details"') && life.includes('"goods/normal/skus"'));
check('价格预览 trade/preview/v4', life.includes('"trade/preview/v4"'));
check('下单带设备与定位头', life.includes('"trade/create"') && life.includes('"categoryCode"') && life.includes('locations.locate'));
check('风控签名在传输层拼（orderRiskSign）', apiClient.includes('"orderRiskSign"') && apiClient.includes('"orderRiskTimestamp"'));
check('支付宝通道仍在（付款主路）', life.includes('"pay/unify/prePay"') && life.includes('private void payAlipay()'));
check('下单后仍自动进支付宝（恢复原行为）', life.includes('showPayment();payAlipay()'));
check('付款结果后台确认 + 设备启动查询',
  life.includes('"order/pay_status"') && life.includes('"machine/device_is_start"'));

let pass = 0;
for (const [name, ok, note] of checks) {
  console.log(`${ok ? 'PASS' : 'FAIL'} ${name}${note ? '  -> ' + note : ''}`);
  if (ok) pass++;
}
console.log(`${pass}/${checks.length} passed`);
assert.equal(pass, checks.length);
