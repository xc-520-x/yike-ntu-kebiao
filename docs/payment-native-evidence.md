# 校园卡支付与余额原生侧证据（2026-12-10）

## 当前可用性

| 功能 | 本次实测或代码证据 | 原生侧处理 |
| --- | --- | --- |
| 校园卡充值 | ego-browser 新会话打开 `https://pay.ntu.edu.cn/scardrecharge5118Z010`，实际跳转 `https://pay.ntu.edu.cn/innerUserLogin`，页面标题“南通大学在线南通大学在线缴费平台”，出现“统一身份认证 / 缴费平台账号登录”；未登入、未提交订单 | 保留缴费平台官方充值入口，用户在官方页面认证及支付 |
| 校园卡付款码、主扫 | `https://card.ntu.edu.cn/home/openHomePage` 在本次独立浏览器中显示“认证错误。请联系管理员”，未取得官方签码、扫码收单 API 或登录后的交易证据 | 显示未获接口说明，提供复制校园卡官方链接并在今日校园校园卡服务内操作；不生成付款码 |
| 校园卡余额 | `http://ecard.ntu.edu.cn/webportal/ykt/query` 本次浏览器导航 `net::ERR_HTTP_RESPONSE_CODE_FAILURE`；此前门户记录显示余额服务端返回 `**` 掩码，见 `research-live-20261202/campus-portal-findings.md:174` | 仅在 ecard/card 两个官方域名页面已有明确余额数字时读取并写入缓存；无认证数据时不承诺自动读取成功 |
| 电费入口对照 | `https://pay.ntu.edu.cn/elecdetails5118E017` 在本次浏览器跳转相同缴费平台登录页 | 保持原有入口 |

旧源码会把正文中的“卡号/账号”后的 12–24 位数字，甚至任意 16–24 位数字，直接绘成 QR_CODE 和 CODE_128 并标为付款码。现在移除这一路径。尚无官方付款码协议、签发接口、主扫订单与回调，因而没有原生支付码或主扫实现。官方网页实际行为需以已认证设备现场为准。

## 验证输出

```text
PASS no locally generated payment barcode
PASS official payment capability explicitly marked unavailable
PASS official recharge linked through confirmed bookmark
PASS campus card link is copied from official host only
PASS wallet extraction restricted to exact official hosts
PASS invalid balances rejected
PASS site Javascript alerts remain visible
PASS 7 payment native checks
```

命令：`node ntu-kebiao/tests/payment-native.test.mjs`。浏览器探测脚本：`ntu-kebiao/tests/payment-browser-round-01.mjs`；执行后用 `ntu-kebiao/tests/payment-browser-finish.mjs` 清理 TaskSpace 102。此轮未构建 APK，也没有实机登录与支付交易验证。

改前备份：`D:\apkbuild\backup\CampusWebActivity.payment-20261210.java`。回滚命令（在工作区根目录执行）：

```powershell
Copy-Item -LiteralPath 'D:\apkbuild\backup\CampusWebActivity.payment-20261210.java' -Destination 'ntu-kebiao\android\src\cn\ntu\kebiao\life\CampusWebActivity.java' -Force
```
