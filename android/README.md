# 净课表 Android 1.4.0

这版改变了两件核心行为：按南通大学所选学期的学校接口读取课程，手机主界面重新排版。课程进入核对页后，确认才覆盖本机课表。学校账号完整登录链尚未在本机真机实测，测试数据通过不等于用户课表已经完整。

## 导入链路

1. 学校认证在自己的 WebView 页面完成，入口为 `https://authserver.ntu.edu.cn/authserver/login?service=https%3A%2F%2Ftdjw.ntu.edu.cn%2Fsso%2Fjziotlogin`。
2. 教务主机为 `tdjw.ntu.edu.cn`。登录后打开 `/jwglxt/kbcx/xskbcx_cxXskbcxIndex.html?gnmkdm=N2151&layout=default`。
3. 对 `/jwglxt/kbcx/xskbcx_cxXsgrkb.html?gnmkdm=N2151` 发送所选 `xnm`、`xqm`、`kzlx=ck`、空 `xsdm` 与 `kclbdm`，不按当前周过滤。
4. 按 `kbList` 中的 `kcmc/xm/cdmc/xqj/jcs/zcd` 取课名、教师、地点、星期、节次、周次，`jcs` 优先于 `jcor/jc`；不同地点、教师、周次和节长的记录分别保留。
5. 读取校历 `/jwglxt/kbcx/xskbcxZccx_cxZcByXnxq.html?gnmkdm=N2154`，从 `zs=1` 的 `rq` 取开学日期；校历失败则提示核对，不按电脑日期推测。
6. 学校接口失败时，DOM 后备仍可读取页面，但明确标注其范围不等于完整学期。等待异步加载、多表合并、同源 iframe、响应 JSON 观察均支持。
7. 点“核对课程”回到主界面逐条查看，再确认保存。账号、密码和 Cookie 不进入导入诊断。

入口及字段协议参考 [NTU 专用公开实现](https://github.com/MrZhencn/ntu-schedule)；本项目独立实现协议适配，未复制其 Kotlin 源码。入口重定向已在浏览器实际验证；认证后个人 JSON 内容尚未使用学生账号验证。

## 手机界面

- 课表位于首屏，七天网格在 360/390 像素宽度下无页面横向溢出。
- 顶部学校、周次选择、学期与周日期；底部课表、全部课程、教务导入、更多。
- 课块显示课名与地点，单节课同样显示地点；完整信息在课程详情和可搜索的全部课程列表中展开。
- 非本周课程不挤入本周课块；如启用查看非本周课程，在表下单独列出。
- 原 APK 的周表/日表层次、节次栏、日期栏与课程格 XML 曾实际读取（逆向原始材料未随仓库发布）。这不是原 App 原生界面的逐像素复制。

## 构建和验证

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File .\build-apk.ps1
node --test tests/ntu-api.test.cjs
node tests/collector-observer.mjs
node tests/collector-regression.mjs
node tests/integration.mjs
node tests/e2e.mjs
```

浏览器回归需本地 HTTP 8137 和 Edge CDP 9222。学校接口用模拟响应测试参数、会话失效、字段映射和记录保留；UI 用浏览器真实点击测试。最终 APK 的三份采集/协议脚本必须与已测试源码 SHA-256 一致。

## 交付与回滚

安装包是项目根目录 `净课表-南通大学-1.4.0.apk`，包名 `cn.ntu.kebiao`，versionCode 5，minSdk 24，targetSdk 34，沿用原项目签名。实际大小和 SHA-256 见项目根目录 `release-1.4.0.json`，构建输出见 `verification-final-1.4.0.log`。

修改前完整备份位于 `D:\apkbuild\backup\ntu-kebiao-20261201-231639`，包含旧 APK、源码和签名。恢复到新目录用于核查：

```powershell
Copy-Item -LiteralPath 'D:\apkbuild\backup\ntu-kebiao-20261201-231639' -Destination 'D:\apkbuild\rollback-review-1.3.0' -Recurse
```

原始超级课程表 APK 未修改，其 SHA-256 分析前后一致。
