# 校园卡原生模块（医刻 2.0.12 起）

## 只要一个 openid

绑定在今日校园里已经做过。`POST /bind/wechatBind` 只在第一次绑卡时用，同一个 openid 直接
`POST /home/queryUserMessage` 就能拿余额。所以本应用**不收学工号、证件号、手机号、卡密码**。

| 用途 | 接口 |
| --- | --- |
| 余额 | `POST /home/queryUserMessage {openid}` |
| 主扫付款 | `POST /scan/scanningConsume {openid, qrcode, paytime}` |

## 不做的事

- 不做「商户扫我」的付款码，因此不生成、不轮询任何码；
- 不保存任何身份资料，本机只有 openid、JSESSIONID、余额缓存，全部 AndroidKeystore AES-GCM。

## 安全开关

| 项 | 值 |
| --- | --- |
| allowBackup | false |
| 明文 HTTP | 仅 `ecard.ntu.edu.cn`（network_security_config 白名单），其余强制 TLS |
| 权限 | 网络、网络状态、震动、相机、定位（无短信 / 无蓝牙 / 无开机自启 / 无常驻服务） |

## 验证

```powershell
# 包内不应再出现绑卡与付款码相关符号
python -c "import zipfile;d=zipfile.ZipFile('ntu-kebiao/YiKe-2.0.12.apk').read('classes.dex');print([s for s in [b'wechatBind',b'cardpwd',b'identityno',b'queryOrderStatus',b'virtualcard'] if s in d])"
```
