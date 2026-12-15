# 医刻 · 南通大学课程表与校园生活助手

一个零依赖、无广告的校园工具：**课表、校园卡、宿舍电量、代取快递**装在一个 APK 里，数据只在本机。

- 形态：Android WebView 壳（`assets/www` 前端 + 原生 Java），包名 `cn.ntu.kebiao`
- 技术栈：原生 HTML/CSS/JS + Java，**无框架、无 Gradle、无第三方统计 SDK**
- 构建：`build-apk.ps1` 一条命令（aapt2 → javac → d8 → zipalign → apksigner）

![桌面浅色](docs/shots/desktop-light.png)

## 1. 功能

| 模块 | 具体能力 |
| --- | --- |
| 周课表 | 7 天 × 12 节网格，连堂课自动合并，同格多课并排显示，当前时间红线 |
| 周次 | 任意跳周、单双周（`1-16单` / `3-14双`）、非本周课程淡显、本周课程高亮 |
| 今日/下一节 | 下一节课倒计时、今天课程清单，点条目直接改课 |
| 课程管理 | 增删改：课程名/教师/地点/星期/起始节次/连上几节/周次/颜色/备注 |
| 导入导出 | 教务系统一键导出（油猴脚本）、JSON / ICS / 纯文本导入、JSON 备份、ICS、PNG 课表图 |
| 校园卡 | 余额卡片，点一下直达今日校园「扫一扫」付款 |
| 宿舍电量 | 选校区/楼栋/房间直接查剩余电量 |
| 校园生活 | 首页点进先登录（手机号 + 4 位码），进去后可扫一扫付食堂 / 洗衣设备 |
| 洗衣下单 | 选设备 → 选模式 → 可选「加洗衣液 / 柔顺剂 / 除菌液」（按份数计价）→ 下单 |
| 隐私 | 首次启动必须同意隐私政策才联网；「我的」页可随时查看 |

## 2. 装到手机上

下载 Release 里的 `YiKe-<版本>.apk`，允许「安装未知来源应用」后安装。最新版直链：

```
https://github.com/xc-520-x/yike-ntu-kebiao/releases/latest/download/YiKe-2.1.46.apk
```

```powershell
adb install -r YiKe-2.1.46.apk
```

国内直连（GitHub 镜像加速，打不开 github.com 时用；把原始链接接在镜像域名后面即可）：

```text
https://gh-proxy.com/https://github.com/xc-520-x/yike-ntu-kebiao/releases/latest/download/YiKe-2.1.46.apk
https://gh.ddlc.top/https://github.com/xc-520-x/yike-ntu-kebiao/releases/latest/download/YiKe-2.1.46.apk
https://ghfile.geekertao.top/https://github.com/xc-520-x/yike-ntu-kebiao/releases/latest/download/YiKe-2.1.46.apk
https://ghproxy.imciel.com/https://github.com/xc-520-x/yike-ntu-kebiao/releases/latest/download/YiKe-2.1.46.apk
```

## 3. 自己构建

需要 JDK 17、Android SDK 构建工具（`aapt2` / `d8` / `zipalign` / `apksigner`）、Python 3。

`build-apk.ps1` 第 27–42 行写死了本机工具链路径，换机器改这几行即可：

```powershell
$sdk       = 'D:\apkbuild'                              # SDK 根
$jdkHome   = Join-Path $sdk 'jdk\jdk-17.0.21.1+2'       # JDK 17
$btDir     = Join-Path $sdk 'bt\android-16'             # build-tools
$platDir   = Join-Path $sdk 'plat\android-36'           # platform
$python    = 'C:\py312\python.exe'                      # Python 3
```

签名口令与别名走环境变量（不写进脚本）：

```powershell
$env:YIKE_KS_PASS  = '<你的 keystore 口令>'
$env:YIKE_KS_ALIAS = 'kebiao'
powershell -NoProfile -ExecutionPolicy Bypass -File build-apk.ps1
```

产物落在 `build/apk/YiKe-<版本>.apk`。

`build-apk.ps1` 必须存成 **UTF-8 带 BOM**，否则 PowerShell 5 会把中文读成乱码。

签名密钥 `android/keystore.jks` 不入库（`.gitignore` 已挡 `*.jks` / `*.keystore` / `build-secret/`），自建：

```powershell
& "$jdkHome\bin\keytool.exe" -genkeypair -v -keystore android\keystore.jks `
  -alias kebiao -keyalg RSA -keysize 2048 -validity 10000
```

`android/assets/compat-profile.json` 含第三方 appSecret，同样不入库。仓库只提供 `compat-profile.example.json`，复制成 `compat-profile.json` 后把两处 `PUT_APP_SECRET_HERE` 换成自己的值，否则洗衣机/缴费模块会在签名阶段抛 `兼容配置尚未准备完成`。

## 4. 目录

```
ntu-kebiao/
├── index.html                 前端入口
├── manifest.webmanifest       PWA 清单
├── sw.js                      Service Worker（PWA 离线用；APK 内不用）
├── start.cmd                  Windows 双击起本地服务
├── build-apk.ps1              零 Gradle 打 APK
├── assets/
│   ├── core.js                纯逻辑：周次/单双周/重叠排布/ICS/教务文本解析（可在 Node 里跑）
│   ├── app.js                 交互层：渲染、抽屉、导入导出、生活模块
│   ├── preset-ntu.js          南通大学预设：12 节作息、学期、演示课表
│   ├── holiday-data.js        节假日数据
│   ├── style.css / ui.css     样式（深浅色用 CSS 变量）
│   └── icon.svg / icon-*.png  图标
├── android/
│   ├── AndroidManifest.xml    package=cn.ntu.kebiao, minSdk 24, targetSdk 34
│   ├── assets/                随包资源：教务注入脚本 jw-*.js、compat-profile.json
│   ├── res/                   图标 5 档密度 + adaptive icon + 主题
│   ├── src/cn/ntu/kebiao/     MainActivity / ImportActivity / life/（生活模块 30+ 类）
│   ├── test/ApkPayloadTest.java  从签名后的 APK 读资源做 sha256 比对
│   └── README.md              APK 构建与验证说明
├── tools/
│   ├── ntu-export.user.js     教务系统导出油猴脚本（正方/强智通用表格解析）
│   ├── apk_pack.py            从零手写 zip 的 APK 组装器（build-apk.ps1 调用）
│   ├── make_icons.py          重新生成 PWA PNG 图标
│   └── make_android_icons.py  生成 Android launcher 图标
├── tests/                     Node 测试：单测、e2e（CDP）、协议回归
└── docs/
    ├── RESEARCH.md            调研：超级课程表体积审计 + 开源项目对比 + 选型结论
    ├── ecard-native.md        校园卡接口笔记
    ├── payment-native-evidence.md  缴费接口证据
    ├── 逆向-超级课程表.md      原 App 逆向记录
    └── 适配拾光.md             想直接用现成 App 的 fork 路线
```

## 5. 验证

**离线（不联网，CI 每次 push 都跑）** —— 四个文件都是纯文件读取 + 断言，从任何目录用绝对路径都能跑：

```powershell
node --check assets/app.js
node parcel-regression.test.mjs   # 快递模块 14 条
node perf-identity.test.mjs       # 身份码提速 27 项
node power-picker.test.mjs        # 电费登录壳 40 项
node washer-wallet.test.mjs       # 洗衣下单/付款 12 项
```

**需要联网（打真实接口，不在 CI 里跑）**：

```powershell
node campus-login.test.mjs        # 真打 pay.ntu.edu.cn + authserver，41 项
node power-login.test.mjs         # 真打 SSO，9 项
```

**端到端（需先起本地服务 + 无头 Edge 开调试端口）**：

```powershell
node --test tests/core.test.js
start.cmd
& "C:\Program Files (x86)\Microsoft\Edge\Application\msedge.exe" --headless=new --remote-debugging-port=9222 --user-data-dir="$env:TEMP\edge-e2e" about:blank
node tests/ui.test.mjs
node tests/e2e.mjs
```

CI 配置在 `.github/workflows/ci.yml`，三个 job：离线回归、Java 源文件检查（package 与目录一致性 + 编码损坏）、文档相对链接有效性。
**测试里不要写死版本号** —— 版本断言只校验「manifest 里有版本号、build 脚本从 manifest 取」，具体数字由 `android/AndroidManifest.xml` 决定。

## 6. 南通大学相关预设

| 项 | 默认值 | 在哪改 |
| --- | --- | --- |
| 作息 | 12 节：08:00 起，上午 4 节、下午 4 节（13:30 起）、晚上 4 节（18:30 起） | 设置 → 作息时间表，24 个输入框直接改 |
| 开学第一周 | 2026-09-07（周一） | 设置 → 开学第一周 |
| 学期总周数 | 20 | 设置 → 学期总周数 |
| 校区 | 啬园校区 | 设置 → 校区 |

开学日期错一周，整张表就错一周。教务系统页面右上角一般显示「第 N 周」，油猴脚本会据此反推开学日期，导出的 JSON 里已带好。

## 7. 已知边界

- 提醒靠浏览器通知：页面被系统杀掉就不响。装成 PWA 后常驻概率高很多。
- 教务系统在公网多为 502 / 连接失败，导出脚本因此不绑死 URL，只要页面里有课表表格就能抓。
- 校园卡、电量、快递都依赖学校/第三方接口，接口一改就得跟着改；相关协议笔记在 `docs/`。
- 无障碍服务只用于读取今日校园的校园卡余额，不做任何后台点击。
- 校园生活（今日校园登录态）与校园卡是两套独立凭据；换号后两边都要重新登录。

## 8. 声明

本应用为个人自用工具，与南通大学官方无关。源码公开仅供学习参考。
