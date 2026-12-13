import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.Enumeration;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * APK 落地验证：直接检查已签名的 APK。
 *
 * 检查项针对「装不上 / 装上打不开」这两类真实故障：
 *   - resources.arsc 必须 STORED（targetSdk>=30 强制要求，否则 INSTALL_PARSE_FAILED）
 *   - 条目路径必须用正斜杠（aapt2 在 Windows 上会写出反斜杠，Android 找不到 assets）
 *   - assets/www 下必须齐备 index.html / core.js / app.js / style.css / preset
 *   - 每个前端文件与仓库源文件 sha256 一致
 *   - AndroidManifest.xml 与 classes.dex 必须在
 *   - 无 native .so、无第三方 SDK 痕迹
 *
 * 用法：java -cp <classes> ApkPayloadTest <apk> <repoRoot>
 */
public class ApkPayloadTest {

    private static int pass = 0, fail = 0;

    public static void main(String[] args) throws Exception {
        final File apk = new File(args[0]);
        final File repo = new File(args[1]);
        final ZipFile zip = new ZipFile(apk);

        check("APK 可打开，条目数 " + zip.size(), zip.size() > 0);

        // 1) 安装可行性
        ZipEntry arsc = zip.getEntry("resources.arsc");
        check("resources.arsc 存在", arsc != null);
        if (arsc != null) {
            check("resources.arsc 未压缩（STORED，否则 Android 11+ 装不上）",
                    arsc.getMethod() == ZipEntry.STORED,
                    arsc.getMethod() == ZipEntry.STORED ? "STORED" : "DEFLATED");
            check("resources.arsc 压缩前后大小相等",
                    arsc.getCompressedSize() == arsc.getSize(),
                    arsc.getCompressedSize() + " vs " + arsc.getSize());
        }
        check("AndroidManifest.xml 存在", zip.getEntry("AndroidManifest.xml") != null);
        check("classes.dex 存在", zip.getEntry("classes.dex") != null);

        // 1.1) 第三方类必须真的被 dex 化：d8 的 --classpath 只做类型解析，不会把 jar 打进 dex。
        //      少这一步，扫码页一创建就 NoClassDefFoundError，表现是「点开相机就退回上一页」。
        ZipEntry dexE = zip.getEntry("classes.dex");
        if (dexE != null) {
            String dexText = new String(readAll(zip.getInputStream(dexE)), StandardCharsets.ISO_8859_1);
            check("dex 内含 zxing 扫码类（否则扫码页必闪退）",
                    dexText.contains("Lcom/google/zxing/MultiFormatReader;"));
            check("dex 内含 zxing 二维码生成类（身份码要用）",
                    dexText.contains("Lcom/google/zxing/MultiFormatWriter;"));
            check("dex 内含校园生活 Activity", dexText.contains("Lcn/ntu/kebiao/life/ScannerActivity;"));
            check("dex 内含校园服务容器", dexText.contains("Lcn/ntu/kebiao/life/CampusWebActivity;"));
            check("dex 内含宿舍电量接口", dexText.contains("Lcn/ntu/kebiao/life/PowerApi;")
                    && dexText.contains("/querySydl"));
        }

        // 2) 路径必须是正斜杠
        int backslash = 0;
        Enumeration<? extends ZipEntry> en = zip.entries();
        while (en.hasMoreElements()) {
            if (en.nextElement().getName().indexOf('\\') >= 0) backslash++;
        }
        check("APK 内条目全为正斜杠（Android 不认反斜杠）", backslash == 0, "反斜杠条目=" + backslash);

        // 3) 前端资源齐备且与仓库源文件字节一致
        String[][] files = {
                {"assets/www/index.html", "index.html"},
                {"assets/www/assets/core.js", "assets/core.js"},
                {"assets/www/assets/app.js", "assets/app.js"},
                {"assets/www/assets/style.css", "assets/style.css"},
                {"assets/www/assets/preset-ntu.js", "assets/preset-ntu.js"},
                {"assets/www/assets/holiday-data.js", "assets/holiday-data.js"},
                {"assets/www/assets/icon.svg", "assets/icon.svg"},
                {"assets/www/manifest.webmanifest", "manifest.webmanifest"},
        };
        for (String[] f : files) {
            ZipEntry e = zip.getEntry(f[0]);
            if (e == null) {
                check("APK 内含 " + f[0], false, "缺失");
                continue;
            }
            byte[] got = readAll(zip.getInputStream(e));
            byte[] want = Files.readAllBytes(new File(repo, f[1]).toPath());
            boolean same = sha(got).equals(sha(want)) && got.length == want.length;
            check("APK 内 " + f[1] + " 与源文件一致", same,
                    got.length + "B sha=" + sha(got).substring(0, 12));
        }

        // 4) 页面本身完整
        ZipEntry idx = zip.getEntry("assets/www/index.html");
        String html = new String(readAll(zip.getInputStream(idx)), StandardCharsets.UTF_8);
        check("index.html 含课表容器", html.contains("id=\"lanes\"") && html.contains("id=\"blocks\""));
        check("index.html 引入节假日数据", html.contains("holiday-data.js"));
        ZipEntry presetE = zip.getEntry("assets/www/assets/preset-ntu.js");
        String preset = presetE == null ? "" : new String(readAll(zip.getInputStream(presetE)), StandardCharsets.UTF_8);
        check("作息为南通大学官网冬令时", preset.contains("'11:20'") && preset.contains("'13:30'") && preset.contains("periodsFor"));
        check("冬夏令时切换数据齐备", preset.contains("'14:00'") && preset.contains("SUMMER_MONTHS"));
        check("index.html 引用 core.js / app.js",
                html.contains("assets/core.js") && html.contains("assets/app.js"));
        check("index.html 不引用 sw.js（file:// 下不需要）", !html.contains("sw.js"));

        ZipEntry appE = zip.getEntry("assets/www/assets/app.js");
        String app = new String(readAll(zip.getInputStream(appE)), StandardCharsets.UTF_8);
        ZipEntry cssE = zip.getEntry("assets/www/assets/style.css");
        String css = cssE == null ? "" : new String(readAll(zip.getInputStream(cssE)), StandardCharsets.UTF_8);
        check("app.js 含导入导出实现",
                app.contains("function openImport") && app.contains("function openExport"));
        check("课间红线默认关闭", app.contains("showNowLine === true") && app.contains("periodsFor"));
        // 洞察入口改成「长按标题」里的 t-insight，菜单列表已按用户要求清空
        check("课表洞察已打包", app.contains("weekInsights") && app.contains("t-insight"));
        check("更多页不再有菜单列表", !html.contains("menu-list"));
        check("头部教务导入按钮已移除", !html.contains("btnJwHead"));
        check("首页与快递 Tab 已打包", html.contains("homeView") && html.contains("navExpress"));
        check("课表右上角教务导入已删", !html.contains("id=\"btnJw\""));
        // 首页仿图一：问候 + 下一节课 + 校园生活；图二：大号月份 + 竖排课名样式
        check("首页含问候/下一节课/宿舍电量与洗衣", html.contains("id=\"greet\"")
                && html.contains("id=\"nextCard\"") && html.contains("id=\"cardLaundry\"")
                && html.contains("id=\"cardPower\"") && !html.contains("校园卡服务"));
        check("校园洗浴入口已移除、洗衣显示剩余时间", !html.contains("cardShower")
                && html.contains("id=\"laundrySub\""));
        check("首页按图一复刻：右上角三图标 + 资产占位 + 分区 + 底部留空",
                html.contains("home-tools") && html.contains("asset-card")
                        && html.contains("home-sec") && html.contains("home-blank"));
        check("资产占位不编造金额，且已无校园卡余额占位", html.contains(">——<")
                && html.contains("id=\"powerNum\"") && !html.contains("walletNum"));
        check("资产卡支持手动记录并保留房号", app.contains("editAsset") && app.contains("renderAssets")
                && html.contains("powerSub"));
        // 课程卡结构：周次标签 + 地点行 + 元信息行；不再输出「教师未填写」占位
        check("课程卡结构已更新", css.contains(".ci-head") && css.contains(".ci-weeks")
                && css.contains(".ci-room") && app.contains("ci-head"));
        check("课程卡不再输出教师占位", !app.contains("'教师未填写'"));
        check("app.js 启动时不强依赖 http（file:// 可用）",
                !app.contains("location.protocol !== 'file:'") || app.contains("serviceWorker"));

        ZipEntry coreE = zip.getEntry("assets/www/assets/core.js");
        String core = new String(readAll(zip.getInputStream(coreE)), StandardCharsets.UTF_8);
        check("core.js 含 ICS 与周次实现",
                core.contains("function toICS") && core.contains("function expandWeeks"));

        // 5) 壳代码
        String main = new String(Files.readAllBytes(
                new File(repo, "android/src/cn/ntu/kebiao/MainActivity.java").toPath()), StandardCharsets.UTF_8);
        check("MainActivity 加载 file:///android_asset/www/index.html",
                main.contains("file:///android_asset/"));
        check("MainActivity 开启 DOM Storage（localStorage 依赖）",
                main.contains("setDomStorageEnabled(true)"));
        check("MainActivity 开启 allowFileAccess",
                main.contains("setAllowFileAccess(true)"));
        check("MainActivity 无第三方 SDK import",
                !main.contains("com.google") && !main.contains("com.bytedance") && !main.contains("com.alibaba"));

        // 6) 无 native 库、无多余文件
        int so = 0;
        en = zip.entries();
        while (en.hasMoreElements()) {
            if (en.nextElement().getName().endsWith(".so")) so++;
        }
        check("APK 内无 native .so", so == 0, "count=" + so);
        check("APK 内无 sw.js", zip.getEntry("assets/www/sw.js") == null);

        // 7) 教务「一次导入」：自动脚本必须打进 APK
        ZipEntry inj = zip.getEntry("assets/jw-auto.js");
        check("APK 内含 assets/jw-auto.js（自动导入脚本）", inj != null);
        if (inj != null) {
            String js = new String(readAll(zip.getInputStream(inj)), StandardCharsets.UTF_8);
            check("自动脚本用 prompt 回传结果", js.contains("__KB_"));
            check("自动脚本有「抓到课表」分支", js.contains("__KB_RESULT__"));
            check("自动脚本有「找课表链接」分支", js.contains("__KB_LINK__"));
            check("自动脚本有「找不到」分支", js.contains("__KB_NONE__"));
            check("自动脚本含 rowspan 展开", js.contains("rowSpan"));
            check("自动脚本支持「一格多课」两种拆法",
                    js.contains("subBlocks") && js.contains("{3,}"),
                    "子元素分组=" + js.contains("subBlocks") + " 分隔线=" + js.contains("{3,}"));
            check("自动脚本会读 title 属性（画面上只有简称时靠它）",
                    js.contains("getAttribute('title')") || js.contains("getAttribute(\"title\")"));
            check("自动脚本会合并多个表格（上午/下午分表）",
                    js.contains("cands") && js.contains("concat"));
            check("自动脚本带诊断信息（哪些格子没解析）",
                    js.contains("unparsedCell") && js.contains("samples"));
            check("自动脚本含开学日期反推", js.contains("第\\s*(\\d{1,2})\\s*周"));
            check("自动脚本不写死任何 URL", !js.contains("http://") && !js.contains("https://"));
            check("自动脚本已取代旧的 jw-inject", zip.getEntry("assets/jw-inject.js") == null);
        }

        // 8) 壳里注册了教务导入 Activity 与 JS 桥
        String mfSrc = new String(Files.readAllBytes(
                new File(repo, "android/AndroidManifest.xml").toPath()), StandardCharsets.UTF_8);
        check("清单里注册了 ImportActivity", mfSrc.contains("ImportActivity"));
        check("清单声明 INTERNET 权限", mfSrc.contains("android.permission.INTERNET"));

        String importSrc = new String(Files.readAllBytes(
                new File(repo, "android/src/cn/ntu/kebiao/ImportActivity.java").toPath()), StandardCharsets.UTF_8);
        check("ImportActivity 打开南通大学统一身份认证",
                importSrc.contains("authserver.ntu.edu.cn"));
        check("ImportActivity 通过 onJsPrompt 收回结果",
                importSrc.contains("onJsPrompt") && importSrc.contains("__KB_RESULT__"));
        check("ImportActivity 登录后自动接管（非登录页触发）",
                importSrc.contains("authserver") && importSrc.contains("injected"));
        check("ImportActivity 会自动跳候选链接", importSrc.contains("onLinks")
                && importSrc.contains("triedLinks"));
        check("ImportActivity 有跳转上限防死循环", importSrc.contains("MAX_HOPS"));
        check("ImportActivity 不保存用户密码",
                !importSrc.contains("password") || importSrc.contains("不接触密码明文"));

        String main2 = new String(Files.readAllBytes(
                new File(repo, "android/src/cn/ntu/kebiao/MainActivity.java").toPath()), StandardCharsets.UTF_8);
        check("MainActivity 注册 JS 桥 NTU", main2.contains("addJavascriptInterface")
                && main2.contains("\"NTU\""));
        check("MainActivity 能接收导入结果", main2.contains("applyImportedCourses")
                && main2.contains("REQ_JW"));

        // New protocol modules must be identical to the files behavior-tested on disk.
        for (String name : new String[]{"jw-auto.js", "jw-observe.js", "jw-ntu.js"}) {
            ZipEntry entry = zip.getEntry("assets/" + name);
            check("APK 含协议模块 " + name, entry != null);
            if (entry != null) {
                byte[] packed = readAll(zip.getInputStream(entry));
                byte[] source = Files.readAllBytes(new File(repo, "android/assets/" + name).toPath());
                check("协议模块与已测试源码一致 " + name, sha(packed).equals(sha(source)));
            }
        }
        check("主界面接收后只预览，确认才保存", main2.contains("previewImport(JSON.parse(s)")
                && !main2.contains("importText(s,'replace')"));
        check("使用南通大学教务 SSO 入口", importSrc.contains("tdjw.ntu.edu.cn%2Fsso%2Fjziotlogin"));
        check("采集窗口不在第一批课程返回时自动覆盖", importSrc.contains("deliverPreview")
                && importSrc.contains("semesterResult") && importSrc.contains("handler.postDelayed"));

        // 图标一致性：旧前景位图必须清掉，各密度尺寸必须正确，避免桌面上出现两套设计
        check("APK 内无陈旧 ic_launcher_foreground.png",
                zip.getEntry("res/mipmap-mdpi-v4/ic_launcher_foreground.png") == null
                        && zip.getEntry("res/mipmap-xxhdpi-v4/ic_launcher_foreground.png") == null);
        String[] iconDirs = {"mdpi", "hdpi", "xhdpi", "xxhdpi", "xxxhdpi"};
        int[] iconSizes = {48, 72, 96, 144, 192};
        for (int k = 0; k < iconDirs.length; k++) {
            ZipEntry ie = zip.getEntry("res/mipmap-" + iconDirs[k] + "-v4/ic_launcher.png");
            if (ie == null) { check("图标存在 " + iconDirs[k], false, "缺失"); continue; }
            byte[] png = readAll(zip.getInputStream(ie));
            int w = pngWidth(png);
            check("图标尺寸正确 " + iconDirs[k] + "（应为 " + iconSizes[k] + "px）",
                    w == iconSizes[k], "实际 " + w + "px");
        }

        // 前端资源必须与源目录一一对应：少了会白屏，多了是打包残留
        java.util.Set<String> srcFiles = new java.util.TreeSet<String>();
        collectFiles(new File(repo, "assets"), "", srcFiles);
        srcFiles.remove("sw.js"); // 壳内不需要 Service Worker，构建时主动剔除
        // 本地备份文件（*.bak-* / *.bak）构建时统一剔除，不进包也不该算缺失
        java.util.Iterator<String> sit = srcFiles.iterator();
        while (sit.hasNext()) {
            String n = sit.next();
            if (n.matches(".*\\.bak($|-).*")) { sit.remove(); }
        }
        java.util.Set<String> apkFiles = new java.util.TreeSet<String>();
        java.util.Enumeration<? extends ZipEntry> zs = zip.entries();
        while (zs.hasMoreElements()) {
            String n = zs.nextElement().getName();
            if (n.startsWith("assets/www/assets/")) apkFiles.add(n.substring("assets/www/assets/".length()));
        }
        java.util.Set<String> missing = new java.util.TreeSet<String>(srcFiles);
        missing.removeAll(apkFiles);
        java.util.Set<String> orphan = new java.util.TreeSet<String>(apkFiles);
        orphan.removeAll(srcFiles);
        check("www 资源无缺失", missing.isEmpty(), missing.toString());
        check("www 资源无打包残留", orphan.isEmpty(), orphan.toString());
        // 备份文件绝不能进包：2.0.78 曾把 4 个 .bak 一起打进 APK，白占 340KB
        java.util.List<String> baks = new java.util.ArrayList<String>();
        for (String n : apkFiles) { if (n.matches(".*\\.bak($|-).*")) baks.add(n); }
        check("APK 内无 .bak 备份文件", baks.isEmpty(), baks.toString());

        // dex 规模下限：zxing 必须真的进来（历史故障：--classpath 不 dex 化导致扫码闪退）
        if (dexE != null) {
            byte[] dexBytes = readAll(zip.getInputStream(dexE));
            check("dex 体积合理（含 zxing 应 > 400KB）", dexBytes.length > 400 * 1024,
                    dexBytes.length + " B");
        }

        // 身份码必须是 CODE128 一维条形码（原包实测驿站机扫一维码，QR 扫不了）。
        // 注意：枚举引用在 dex 常量池里不是完整字符串，靠源码检查而不是在 dex 里搜文本。
        try {
            String src = new String(java.nio.file.Files.readAllBytes(
                    new File(repo, "android/src/cn/ntu/kebiao/life/PickupActivity.java").toPath()), StandardCharsets.UTF_8);
            check("源码：条形码 + 放大 + 手机号脱敏齐全",
                    src.contains("BarcodeFormat.CODE_128") && src.contains("showEnlarged") && src.contains("maskPhone"));
            check("源码：身份码出来后隐藏淘宝网页", src.contains("web.setVisibility(View.GONE)"));
            check("源码：有换号入口且只清淘宝 Cookie", src.contains("switchAccount")
                    && src.contains("Max-Age=0") && src.contains("passport.taobao.com") && src.contains("taobao.com"));
            check("源码：快递页含未取件列表与取件列表接口", src.contains("queryMultiStationPackages")
                    && src.contains("collectPackages") && src.contains("renderPackages"));
        } catch (Exception ignored) { check("源码检查", false, "读取失败"); }

        // 洗衣附加洗剂：照胖乖生活 WashSkuAct.toOrder() —— 主项 + 勾选的 AttachItem 拼同一张订单，
        // 附加项只带 goodsId / skuId / amount(=份数)。接口版本随门店灰度，v3 不通要退 v2。
        try {
            String life = new String(java.nio.file.Files.readAllBytes(
                    new File(repo, "android/src/cn/ntu/kebiao/life/LifeActivity.java").toPath()), StandardCharsets.UTF_8);
            check("源码：洗衣页请求附加洗剂清单", life.contains("goods/attachList/v3") && life.contains("goods/attachList/v2"));
            check("源码：附加洗剂分洗衣液/除菌液/柔顺剂三组",
                    life.contains("\"1001\"") && life.contains("\"1002\"") && life.contains("\"1003\""));
            check("源码：附加项与主项并进同一张订单", life.contains("attachOrderItems")
                    && life.contains("for(int i=0;i<extras.length();i++)items.put(extras.get(i))"));
            check("源码：附加清单失败不阻断下单", life.contains("attachItems=extraError==null?extractAttach(extra):null"));
        } catch (Exception ignored) { check("源码检查（洗衣附加洗剂）", false, "读取失败"); }

        zip.close();

        System.out.println();
        System.out.println("===== " + pass + "/" + (pass + fail) + " 通过 =====");
        System.exit(fail == 0 ? 0 : 1);
    }

    /** 读 PNG 头里的宽度（IHDR 第 16–19 字节，大端） */
    static int pngWidth(byte[] png) {
        if (png.length < 24 || png[0] != (byte) 0x89 || png[1] != 'P') return -1;
        return ((png[16] & 0xFF) << 24) | ((png[17] & 0xFF) << 16) | ((png[18] & 0xFF) << 8) | (png[19] & 0xFF);
    }

    /** 递归收集目录下的相对路径（正斜杠） */
    static void collectFiles(File dir, String prefix, java.util.Set<String> out) {
        File[] list = dir.listFiles();
        if (list == null) return;
        for (File f : list) {
            String rel = prefix.isEmpty() ? f.getName() : prefix + "/" + f.getName();
            if (f.isDirectory()) collectFiles(f, rel, out);
            else out.add(rel);
        }
    }

    static byte[] readAll(InputStream in) throws IOException {
        try {
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream(8192);
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) != -1) bos.write(buf, 0, n);
            return bos.toByteArray();
        } finally {
            in.close();
        }
    }

    static String sha(byte[] b) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        StringBuilder sb = new StringBuilder();
        for (byte x : md.digest(b)) sb.append(String.format("%02x", x));
        return sb.toString();
    }

    static void check(String name, boolean ok) { check(name, ok, ""); }

    static void check(String name, boolean ok, String extra) {
        if (ok) pass++; else fail++;
        System.out.println((ok ? "PASS  " : "FAIL  ") + name + (extra.isEmpty() ? "" : "  -> " + extra));
    }
}
