# 医刻 · 测试层规则

> 只在动 `tests/**`、跑回归、改 CI 时才加载。
> 上层规则见 [`../AGENTS.md`](../AGENTS.md)。

## 一 · 怎么跑

```powershell
D:\nodejs\node.exe <test>.test.mjs
```

| 文件 | 需要联网 | 说明 |
| --- | --- | --- |
| `parcel-regression.test.mjs` | 否 | 快递模块 14 条 |
| `perf-identity.test.mjs` | 否 | 身份码提速 27 项 |
| `power-picker.test.mjs` | 否 | 电费登录壳 40 项 |
| `washer-wallet.test.mjs` | 否 | 洗衣下单/付款 12 项 |
| `campus-login.test.mjs` | **是** | 真打 pay.ntu.edu.cn / authserver，41 项 |
| `power-login.test.mjs` | **是** | 真打 SSO，9 项 |

## 二 · 硬规则

- **不要在测试里写死版本号**。版本断言只校验「manifest 里有版本号、build 脚本从 manifest 取」，
  具体数字由 manifest 决定 —— 写死会导致每次升版本都要改测试（2.0.78 就踩过一次）。
- **离线那四个必须从任何 cwd 都能跑**（用绝对路径跑过验证），CI 依赖这一点。
- `android/test/ApkPayloadTest.java` 是**载荷自检**，对打出来的 APK 断言 93 项，由 `build-apk.ps1` 最后一步调用。
  它不在这里跑，改它要重新打包才生效。

## 三 · CI

`.github/workflows/ci.yml` 三个 job：`offline-tests` / `android-source` / `docs-links`。

- 泄漏检查必须查 `git ls-files`，**不能扫工作区** —— 否则本机 `keystore.jks` 会误报。
- Java 语法检查用 package 一致性判断，**不能数大括号** —— `EcardApi.java` 字符串里有 `{` 会误报。

## 四 · fixtures

`tests/fixtures/` 里是真实教务数据（学号、成绩、考场），已 `.gitignore`，**不许提交**。
