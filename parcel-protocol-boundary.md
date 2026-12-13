# 代取快递入口：协议依据与功能边界

- 请求来源：第三方淘宝适配器（开源项目 MaShangQu）中 `TaobaoAdapter.kt` 的历史实测记录（身份协议笔记未随仓库发布）。已阅读的是第三方适配器的历史实测记录；当前工作区没有可核验的已登录网关原始响应样本。
- 请求：`mtop.cainiao.pickup.search.queryMultiStationPackages` v1.0，`data={"stationType":"XY","pageNo":1..3,"pageSize":20}`；Cookie 与 token 仍由现有登录态和 `callMtop` 处理。每次刷新最多取三页，按运单号去重。
- 响应：只解析 `data.data.stationPackageAssembleList[].groupList[].certainPickupWaybillList[]`；站点名取同级 `stationMessageDTO.stationName`，运单号取 `waybillNo`，取件码只取 `pickupCode`。
- 待取件判断：`status="3"` 且没有 `signTime`、`pickedWaybill` 不是 true。仅当 `pickupCode` 有非脱敏值时显示真实码；`*` 或 `•` 遮盖码一律显示“取件码未公开”，保留运单号供人工咨询。`status` 缺失或未知时不列为待取件。
- 身份码请求失败不阻断独立包裹入口。顶栏刷新在包裹模式刷新包裹，回前台立即刷新当前模式；请求失败、响应结构缺失、空结果分别有不同提示。换号清空已展示码和包裹、忽略旧响应。
- 功能边界：没有真实账户 Cookie 时只显示登录提示；淘宝网关如拒绝原生请求 (`FAIL_SYS_ILLEGAL_ACCESS`) 则显示错误，无法从未授权响应推断真实取件码；本次未进行已登录设备端到端测试。代取入口仅查看账号下已确认待取包裹及真实码，不代下单、不代完成取件。
- 本地验证：`node parcel-regression.test.mjs` 是源码结构回归；用 JDK 17 单独编译 `android/src/cn/ntu/kebiao/life/PickupActivity.java`（classpath 含 `android/libs/core-3.5.3.jar`）验证语法。未改构建、通用测试、Web 或其他 Android 文件。
- 回滚：`git checkout -- android/src/cn/ntu/kebiao/life/PickupActivity.java`（从项目根目录执行）。
