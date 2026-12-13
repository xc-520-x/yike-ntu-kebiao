# 医刻 · 项目规则（每个 agent 进这个仓库先读）

> 只写「读代码看不出来」的东西。风格与干活纪律见 `~/.dsh/AGENTS.md`，此处不重复。

## 一 · 先问再写（grilling 闸门）

老板 2026-12-13 批准（原话「可以」）。**任何要改产品行为的任务，动手前先把设计树问完，不许自己拍板。**

流程：

1. **画设计树**：把这件事拆成决策点，每个决策点挂在它的前置决策下面。
2. **按轮问**：一轮只问「前置已经确定、现在就能答」的那些问题（叫 frontier）。每条编号 + 给出我推荐的答案，让老板一个「是」就能确认。
3. **等回答再动**：老板没答之前不写实现代码。答完重算 frontier，问下一轮。
4. **frontier 空了才算共识**，共识之后才写代码。

什么算「要改产品行为」：新增功能、改交互、改文案、改协议参数、改默认值、改页面结构。
什么不算（可以直接干）：修崩溃、修 typo、补测试、补文档、改构建脚本的路径、跑验证。

查**事实**是我的活，不是老板的活：需要文件/接口/版本号就去查，不要问老板。只有**决策**才问老板。

提问格式：

```
❓ Q1 - 标题：问题正文（可以带选项）

➡️ 推荐答案

---

❓ Q2 - 标题：……

➡️ 推荐答案
```

## 二 · 构建

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File .\build-apk.ps1
```

- 零 Gradle：aapt2 link → javac → d8 → 打包 assets → zipalign → apksigner → badging 断言 → 载荷自检。
- **`build-apk.ps1` 必须是 UTF-8 with BOM**，否则 5.1 把中文注释读成乱码直接解析失败。改它要用
  `[System.IO.File]::ReadAllBytes` + 手写 BOM，别用 `Set-Content -Encoding UTF8`（5.1 会写成 BOM 但内容已乱）。
- **`edit` / `write` 工具会吃掉 BOM**（实测：改完前 3 字节从 `EF BB BF` 变成 `23 72 65`）。
  所以每次用 `edit` 改完 `build-apk.ps1`，必须补一步：

  ```powershell
  $f = 'build-apk.ps1'
  $text = [System.IO.File]::ReadAllText($f, [System.Text.Encoding]::UTF8)
  [System.IO.File]::WriteAllText($f, $text, (New-Object System.Text.UTF8Encoding($true)))
  # 验证
  $b = [System.IO.File]::ReadAllBytes($f); '{0:X2} {1:X2} {2:X2}' -f $b[0],$b[1],$b[2]  # 必须是 EF BB BF
  ```
- **版本号唯一来源是 `android/AndroidManifest.xml`**，`build-apk.ps1` 用正则从里面取，别再手改第二处。
- 签名口令：`$env:YIKE_KS_PASS`，或 `build-secret\ks.txt`（已被 .gitignore 排除）。仓库里不存口令。
- 构建末尾偶发 `[exit code: 1]` 出现在 badging 校验段，APK 仍然产出 —— 先看 `build/log/build.log` 确认是哪一步。
- 本机没有 `pwsh`，只有 Windows PowerShell 5.1，必须用 `powershell -File` 方式跑。

本机路径（换机器要改 `build-apk.ps1` 第 29、44 行）：

```
SDK     D:\apkbuild       （jdk-17.0.21.1+2 / plat\android-36 / bt\android-16）
adb     D:\apkbuild\pt\platform-tools\adb.exe
python  C:\py312\python.exe   （zip 手术用，.NET ZipFile 的 Update 模式会写坏压缩方法）
```

## 三 · 测试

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

- **不要在测试里写死版本号**。版本断言只校验「manifest 里有版本号、build 脚本从 manifest 取」，
  具体数字由 manifest 决定 —— 写死会导致每次升版本都要改测试（2.0.78 就踩过一次）。
- 离线那四个必须从任何 cwd 都能跑（用绝对路径跑过验证），CI 依赖这一点。
- `android/test/ApkPayloadTest.java` 是**载荷自检**，对打出来的 APK 断言 93 项，由 `build-apk.ps1` 最后一步调用。

## 四 · 隐私红线

- **不收集**任何多余个人信息。已有能力只做「读文本 + 本机存」，不上自有服务器。
- 校园卡余额靠无障碍读今日校园的界面文字，只读不点、不联网；开关由用户在系统设置里开。
- 登录凭据一律 AES-GCM + AndroidKeyStore 加密落盘（`SecureStore` / `SessionStore`），退出登录即删。
- 不代扣、不代付：付款一律拉起官方收银台，钱由用户在支付宝/微信里确认。

## 五 · 已知坑

- **targetSdk 34 包可见性**：不写 `<queries><package .../></queries>` 就 `getLaunchIntentForPackage` 返回 null，跳转静默失败。
  已声明：`com.wisedu.cpdaily`、支付宝四个包、`tbopen` scheme。
- **覆盖安装会清空无障碍授权**（荣耀 + Android 13 对侧载应用）。开关本身持久，只有更新 APK 后被系统清掉。
- **`aapt2 --version-code/--version-name` 不覆盖 manifest 里显式写的值**，所以版本必须改 manifest。
- **`Get-Content`/`Set-Content` 在 5.1 里默认 ANSI**，读中文文件一律 `-Encoding UTF8`。
- 支付宝 SDK 15.8.30 的 R 字段名是短的 `loading` / `loading_go_auth` / `loading_go_pay`
  （`alipay_standard_sdk_` 前缀是 15.8.36 以后才改的），名字必须完全一致否则 `NoSuchFieldError`。
- `org.apache.http.legacy.jar` 放 `android/libs-compile/`，**只参与编译不进 dex**，运行时由系统 `<uses-library>` 提供。

## 六 · 落盘位置

仓库在本机 `C:\Users\1\Documents\deepseek-harness\default-workspace\ntu-kebiao`。
临时探针脚本不要写进仓库，写 `D:\大肥鱼\work\`。仓库里只留源码、测试、文档、构建脚本。
