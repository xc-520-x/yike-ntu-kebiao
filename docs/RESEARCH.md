# 调研：南通大学课表该用什么替掉「超级课程表」

调研时间：2026-11-26 · 样本：`D:\qq文件\超级课程表.apk.1`

## 0. 结论

| 问题 | 结论 |
| --- | --- |
| 现成最值得 fork 的项目 | **拾光课程表**（`ShiGuangSchedule/shiguangschedule`，Kotlin/Compose Multiplatform，Apache-2.0，1072★） |
| 今天就能用的方案 | 本仓库 **PWA + 教务导出油猴脚本**，零依赖、离线、无广告 |
| 直接改超级课程表 | 不做。闭源 + 加固 + 广告 SDK 双向回调，改造成本高于重写 |
| 南通大学教务入口 | `ehall.ntu.edu.cn` 统一身份认证可达；`jwgl / jwxt / jw / cas` 校外不可直连 → 导出方案不绑死 URL |

## 1. 目标 APK 体检（实测）

```
安装包        92,688,543 字节 = 88.4 MB
解压后        131.5 MB / 7,821 个文件
```

按体积拆分（PowerShell 直接算，命令见文末）：

| 类别 | 体积 | 说明 |
| --- | --- | --- |
| `assets/` | 45.0 MB | 离线资源包、Weex 页面、字体、模型 |
| `res/` | 23.6 MB | 图片与多套密度资源 |
| `lib/arm64-v8a/libZegoExpressEngine.so` | 18.5 MB | 即构直播推流 SDK —— 课表 App 用不上 |
| `lib/arm64-v8a/libweexjss.so` | 13.2 MB | Weex 动态化 JS 引擎 |
| `lib/arm64-v8a/librealm-jni.so` | 9.3 MB | Realm 数据库 |
| `lib/arm64-v8a/libPglbizssdk_ml.so` | 1.1 MB | 穿山甲（Pangle）广告 SDK |
| `lib/arm64-v8a/libadalliance.so` | 0.37 MB | 阿里妈妈广告联盟 |
| `lib/arm64-v8a/libadscope_security.so` | 0.33 MB | 广告风控 |
| `lib/arm64-v8a/libttmplayer_lite.so` | 1.4 MB | 穿山甲系视频播放器 |
| `lib/arm64-v8a/libantitrace.so` | 10 KB | 反调试/埋点 |
| `lib/arm64-v8a/libalicomphonenumberauthsdk_core.so` | 6 KB | 阿里一键登录（手机号） |

一个「看课表」的功能，装了：直播推流、广告联盟 ×2、广告风控、视频播放器、一键登录、反调试、崩溃上报。
体积里**与课表无关的部分 ≥ 45 MB**。这就是要换掉它的直接理由。

## 2. 开源候选对比

| 项目 | ★ | 技术栈 | 许可证 | 可复用的部分 | 缺口 |
| --- | --- | --- | --- | --- | --- |
| [ShiGuangSchedule/shiguangschedule](https://github.com/ShiGuangSchedule/shiguangschedule) 拾光课程表 | 1072 | Kotlin / Compose Multiplatform（Android + 桌面 + iOS 实验） | **Apache-2.0**（已核对 LICENSE 原文） | 完整产品：周课表、今日课表、桌面小组件、单双周、教务导入（独立适配仓库 `shiguang_warehouse`）、JSON/ICS 导入导出、WebDAV 同步、上课提醒+自动勿扰、节假日数据 | 需要 Android SDK + Gradle 编译；南通大学适配包要自己写 |
| [ClassIsland/ClassIsland](https://github.com/ClassIsland/ClassIsland) | 2942 | C# / Avalonia（Windows 桌面） | 未核验（根目录无 LICENSE 文件，以仓库声明为准） | 班级大屏课表展示的交互与视觉、多源课表导入 | 桌面端，不做手机；与本需求方向不同 |
| [zfman/TimetableView](https://github.com/zfman/TimetableView) | 719 | Java（Android 自定义 View） | **MIT**（已核对 LICENSE 原文） | 课表控件的重叠处理、空白格点击、透明背景等渲染细节 | 只是个 View，业务/存储/导入全要自己写；且自带广告位设计 |
| 超级课程表 | 闭源 | Android + Weex | 商业闭源 | 无 | 广告、体积、加固 |

选型判断：

- **要今天就能用** → 自研 PWA。零依赖、60 KB、离线、可审计、跨端，改一行就能改行为。
- **要做长期产品（小组件、通知、后台提醒）** → fork 拾光。Apache-2.0 允许商用与闭源分发，只需保留版权声明与 NOTICE。
- ClassIsland / TimetableView 只借思路，不引入依赖。

## 3. 南通大学教务系统探测

```
https://ehall.ntu.edu.cn/     200  统一身份认证平台
https://jwc.ntu.edu.cn/       200  教务处（GB18030 编码）
https://jwgl.ntu.edu.cn/      502 / 连接被关闭
https://jwxt.ntu.edu.cn/      连接被关闭
https://jw.ntu.edu.cn/        连接被关闭
https://cas.ntu.edu.cn/       连接被关闭
```

含义：教务系统主体只对校内网/ VPN 开放，公网只剩统一身份认证门户。因此：

1. 导出脚本**不写死 URL**，改为「页面上有课表表格就能抓」——正方（`#kbtable`）、强智、ehall 内嵌页都吃。
2. 表头识别用「星期一…星期日」文字，节次用行号，合并单元格用 `rowspan` → 连堂节数。
3. 一格多课用 `----` 分隔（正方的写法），已做拆分。
4. 开学日期从页面「第 N 周」反推当周周一，避免手填错一周。

## 4. 交付形态

```
PWA（本仓库）  ← 今天可用，手机/电脑浏览器直接开，可添加到主屏幕
   │
   ├─ tools/ntu-export.user.js   教务系统一键导出 JSON
   ├─ 导入：JSON / ICS / 纯文本
   └─ 导出：JSON / ICS / PNG 课表图
   
拾光课程表 fork（docs/适配拾光.md）  ← 需要原生小组件与后台提醒时的升级路线
```

## 5. 复用了什么

| 来源 | 复用的东西 | 落地位置 |
| --- | --- | --- |
| 拾光课程表 | 数据模型约定（`weeks` 为数组、单双周、`meta.termStart`、JSON 备份 + ICS 导出这套组合） | `assets/core.js`、导入/导出面板 |
| TimetableView | 同格多课并排、连堂合并的排布思路 | `KB.layoutDay()` |
| RFC 5545 | ICS 事件、`RRULE` 展开（`COUNT` / `INTERVAL`） | `KB.toICS()` / `KB.fromICS()` |
| 自研 | 教务表格解析器、周次解析、布局、渲染、导出图 | 其余全部 |

## 6. 还没做的（按性价比排序）

1. **桌面小组件**：PWA 做不到，必须原生。走拾光 fork 或 Capacitor 壳。
2. **空教室查询 / 成绩 / 考试安排**：依赖教务接口，得先拿到校内网或 ehall 的 API。
3. **后台准点提醒**：`Notification` + 页面存活，够了但不完美；原生 `AlarmManager` 才稳。
4. **课表分享链接**：把 JSON 压缩进 URL hash，扫码即导入。

## 附：体积审计命令

```powershell
Add-Type -AssemblyName System.IO.Compression.FileSystem
$z=[System.IO.Compression.ZipFile]::OpenRead('D:\qq文件\超级课程表.apk.1')
$g=@{}
foreach($e in $z.Entries){
  $n=$e.FullName
  $k = if($n -like 'lib/*'){'lib/'+($n -split '/')[2]} elseif($n -like 'classes*.dex'){'dex'}
       elseif($n -like 'assets/*'){'assets'} elseif($n -like 'res/*'){'res'} else {'other'}
  if(-not $g.ContainsKey($k)){$g[$k]=0}; $g[$k]+=$e.Length
}
$g.GetEnumerator() | Sort-Object Value -Descending | Select-Object -First 15 |
  ForEach-Object { "{0,-60} {1,10:N0} KB" -f $_.Key, ($_.Value/1KB) }
$z.Dispose()
```
