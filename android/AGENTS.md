# 医刻 · Android 层规则

> 只在动 `android/**`、`build-apk.ps1`、manifest、签名、打包时才加载。
> 上层规则（闸门 / 隐私红线 / 仓库位置）见 [`../AGENTS.md`](../AGENTS.md)。

## 一 · 构建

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

## 二 · 源码地图

`android/src/cn/ntu/kebiao/` 与 `life/` 两层，按职责分：

| 区域 | 主文件 |
| --- | --- |
| 壳与桥 | `MainActivity.java`（44K，最大）、`core.js` 侧桥 |
| 教务 | `JwActivity.java`、`ImportActivity.java` |
| 校园生活 | `LifeActivity.java`（53K）、`CampusWebActivity.java`、`ScannerActivity.java` |
| 快递取件 | `PickupActivity.java`（62K）、`TaobaoCookie/TaobaoMtop/TaobaoSmsLogin.java` |
| 校园卡 / 电费 | `EcardActivity/EcardApi/EcardStore.java`、`PowerApi/PowerLoginActivity.java`、`RechargeActivity.java` |
| 洗衣 | `LaundryApi.java`、`LaundryTiming.java`、`WalletStore.java` |
| 网络底座 | `ApiClient.java`（签名/统一错误处理集中在此）、`RequestSigning.java`、`ClientRequestProfile.java` |
| 存储 | `SecureStore.java`、`SessionStore.java` |
| 无障碍 | `life/CardBalanceService.java` |

## 三 · 已知坑

- **targetSdk 34 包可见性**：不写 `<queries><package .../></queries>` 就 `getLaunchIntentForPackage` 返回 null，跳转静默失败。
  已声明：`com.wisedu.cpdaily`、支付宝四个包、`tbopen` scheme。
- **覆盖安装会清空无障碍授权**（荣耀 + Android 13 对侧载应用）。开关本身持久，只有更新 APK 后被系统清掉。
- **`aapt2 --version-code/--version-name` 不覆盖 manifest 里显式写的值**，所以版本必须改 manifest。
- **`Get-Content`/`Set-Content` 在 5.1 里默认 ANSI**，读中文文件一律 `-Encoding UTF8`。
- 支付宝 SDK 15.8.30 的 R 字段名是短的 `loading` / `loading_go_auth` / `loading_go_pay`
  （`alipay_standard_sdk_` 前缀是 15.8.36 以后才改的），名字必须完全一致否则 `NoSuchFieldError`。
- `org.apache.http.legacy.jar` 放 `android/libs-compile/`，**只参与编译不进 dex**，运行时由系统 `<uses-library>` 提供。
- 打包会把 `assets/*.bak-*` 一起塞进 APK（曾白占 340KB），`build-apk.ps1` 里有清理步骤，别删那段。
