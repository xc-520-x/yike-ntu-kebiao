#requires -version 5.1
<#
  医刻 (cn.ntu.kebiao) 构建脚本 · 零 Gradle
  流程: aapt2 link -> javac -> d8 -> 打包 assets -> zipalign -> apksigner -> badging 断言 -> 载荷自检
  必须在 Windows PowerShell 5.1 / pwsh 下以 -File 方式运行:
      powershell -NoProfile -ExecutionPolicy Bypass -File .\build-apk.ps1
      powershell -NoProfile -ExecutionPolicy Bypass -File .\build-apk.ps1 -SkipTest
  注意: 本文件必须保存为 UTF-8 with BOM, 否则中文注释会被 5.1 读成乱码并导致解析失败。
#>
param(
    [switch]$SkipTest,
    [switch]$Release
)
$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'

# ───────────────────────── 路径 ─────────────────────────
$root      = Split-Path -Parent $MyInvocation.MyCommand.Path
$android   = Join-Path $root 'android'
$srcDir    = Join-Path $android 'src'
$assetsDir = Join-Path $android 'assets'
$resDir    = Join-Path $android 'res'
$libsDir   = Join-Path $android 'libs'
# libs-compile: 只给 javac/d8 解析引用、不 dex 进包的 jar（运行时由系统 <uses-library> 提供）
$compileOnlyDir = Join-Path $android 'libs-compile'
$manifest  = Join-Path $android 'AndroidManifest.xml'
$keystore  = Join-Path $android 'keystore.jks'

$sdk       = 'D:\apkbuild'
$jdkHome   = Join-Path $sdk 'jdk\jdk-17.0.21.1+2'
$btDir     = Join-Path $sdk 'bt\android-16'
$platDir   = Join-Path $sdk 'plat\android-36'

$javac     = Join-Path $jdkHome 'bin\javac.exe'
$java      = Join-Path $jdkHome 'bin\java.exe'
$jar       = Join-Path $jdkHome 'bin\jar.exe'
$keytool   = Join-Path $jdkHome 'bin\keytool.exe'
$aapt2     = Join-Path $btDir 'aapt2.exe'
$d8        = Join-Path $btDir 'd8.bat'
$zipalign  = Join-Path $btDir 'zipalign.exe'
$apksigner = Join-Path $btDir 'apksigner.bat'
$androidJar = Join-Path $platDir 'android.jar'
# zip 手术用 python（这台机 .NET ZipFile 的 Update 模式写回会把压缩方法弄坏，实测过）
$python    = 'C:\py312\python.exe'

$build     = Join-Path $root 'build'
$genDir    = Join-Path $build 'gen'
$resDirGen = Join-Path $build 'res'
$clsDir    = Join-Path $build 'classes'
$dexDir    = Join-Path $build 'dex'
$apkDir    = Join-Path $build 'apk'
$logDir    = Join-Path $build 'log'

function Step($msg) {
    $line = "==> $msg"
    Write-Host $line -ForegroundColor Cyan
    Add-Content -LiteralPath $script:buildLog -Value $line -Encoding UTF8
}
function Fail($msg) {
    $line = "!!! $msg"
    Write-Host $line -ForegroundColor Red
    Add-Content -LiteralPath $script:buildLog -Value $line -Encoding UTF8
    exit 1
}
function Run-Native($exe, [string[]]$argv, $errFile) {
    # 走文件重定向, 避免 Start-Process 弹窗, 也避开 PS 把 stderr 当异常
    & $exe @argv *> $errFile
    return $LASTEXITCODE
}

# ───────────────────────── 前置检查 ─────────────────────────
foreach ($p in @($javac, $aapt2, $d8, $zipalign, $apksigner, $androidJar, $manifest, $keystore)) {
    if (-not (Test-Path -LiteralPath $p)) { Write-Host "缺少依赖: $p" -ForegroundColor Red; exit 1 }
}
if (-not (Test-Path -LiteralPath $libsDir)) { New-Item -ItemType Directory -Path $libsDir -Force | Out-Null }

# d8.bat / apksigner.bat 靠 JAVA_HOME 找 java；只在本进程内设，不动系统环境
$env:JAVA_HOME = $jdkHome
$env:PATH = (Join-Path $jdkHome 'bin') + ';' + $env:PATH

foreach ($d in @($build, $genDir, $resDirGen, $clsDir, $dexDir, $apkDir, $logDir)) {
    if (Test-Path -LiteralPath $d) { Remove-Item -LiteralPath $d -Recurse -Force }
    New-Item -ItemType Directory -Path $d -Force | Out-Null
}
$script:buildLog = Join-Path $logDir 'build.log'
New-Item -ItemType File -Path $script:buildLog -Force | Out-Null

# ───────────────────────── 版本号（唯一来源: AndroidManifest.xml） ─────────────────────────
$manText = Get-Content -LiteralPath $manifest -Raw -Encoding UTF8
if ($manText -notmatch 'android:versionCode="(\d+)"')  { Fail 'AndroidManifest.xml 里找不到 versionCode' }
$versionCode = $Matches[1]
if ($manText -notmatch 'android:versionName="([^"]+)"') { Fail 'AndroidManifest.xml 里找不到 versionName' }
$versionName = $Matches[1]
$apkName = "YiKe-$versionName.apk"
Step "版本 $versionName (versionCode $versionCode) -> $apkName"

# 签名口令: 必须由环境变量提供, 仓库里不存口令
$ksPass = $env:YIKE_KS_PASS
if ([string]::IsNullOrEmpty($ksPass)) {
    $secretFile = Join-Path $root 'build-secret\ks.txt'
    if (Test-Path -LiteralPath $secretFile) {
        $ksPass = (Get-Content -LiteralPath $secretFile -Raw).Trim()
    }
}
if ([string]::IsNullOrEmpty($ksPass)) {
    Fail '缺少签名口令: 设置 $env:YIKE_KS_PASS, 或把口令写进 build-secret\ks.txt（该目录已被 .gitignore 排除）'
}
$ksAlias = $env:YIKE_KS_ALIAS
if ([string]::IsNullOrEmpty($ksAlias)) { $ksAlias = 'kebiao' }

# ───────────────────────── 1. 前端资源同步 ─────────────────────────
# 仓库根就是前端源码根：index.html / assets/*.js / manifest.webmanifest / sw.js
# 这里只做「按 assets/www/... 目录结构摆好」这一件事；进 zip 的路径由
# tools\apk_pack.py 用正斜杠生成（aapt2 的 -A 在 Windows 上会把子目录写成反斜杠）。
Step '0/8 同步 assets'
$assetsStage = Join-Path $build 'assets'
if (Test-Path -LiteralPath $assetsStage) { Remove-Item -LiteralPath $assetsStage -Recurse -Force }
$wwwStage = Join-Path $assetsStage 'www'
New-Item -ItemType Directory -Path $wwwStage -Force | Out-Null
New-Item -ItemType Directory -Path (Join-Path $wwwStage 'assets') -Force | Out-Null

$webRoots = @('index.html', 'manifest.webmanifest', 'sw.js', 'assets')
# sw.js 是 Service Worker，file:// 壳里用不上，测试也要求别进包 —— 同步时跳过
foreach ($item in $webRoots) {
    if ($item -eq 'sw.js') { continue }
    $s = Join-Path $root $item
    if (Test-Path -LiteralPath $s) {
        Copy-Item -LiteralPath $s -Destination $wwwStage -Recurse -Force
    } else {
        Step "   [警告] 缺少前端文件 $item"
    }
}
# 本地备份文件（*.bak-*）会被上面的 -Recurse 一起拷进来，凭空给 APK 加 300KB+ 死重量。
# 它们从不入库（.gitignore 已挡），也从不被引用，这里统一清掉。
$bakFiles = @(Get-ChildItem -LiteralPath $wwwStage -Recurse -File | Where-Object { $_.Name -match '\.bak($|-)' })
if ($bakFiles.Count -gt 0) {
    $bakBytes = ($bakFiles | Measure-Object Length -Sum).Sum
    foreach ($b in $bakFiles) { Remove-Item -LiteralPath $b.FullName -Force }
    Step ("   跳过 {0} 个 .bak 备份，省下 {1:N0} 字节" -f $bakFiles.Count, $bakBytes)
}
# android/assets 下的额外资源（jw-*.js / compat-profile.json）拷到 assets 根
foreach ($extra in @('jw-auto.js', 'jw-ntu.js', 'jw-observe.js', 'jw-data.js', 'compat-profile.json')) {
    $s = Join-Path $assetsDir $extra
    if (Test-Path -LiteralPath $s) { Copy-Item -LiteralPath $s -Destination $assetsStage -Force }
}
$stageCount = (Get-ChildItem -LiteralPath $assetsStage -Recurse -File | Measure-Object).Count
Step "   staged $stageCount 个文件"

# ───────────────────────── 1. aapt2 link ─────────────────────────
Step '1/8 aapt2 compile + link'
$hasRes = (Test-Path -LiteralPath $resDir) -and ((Get-ChildItem -LiteralPath $resDir -Recurse -File -ErrorAction SilentlyContinue | Measure-Object).Count -gt 0)
$linked = Join-Path $build 'resources.ap_'
$a2err = Join-Path $logDir 'aapt2.log'
if ($hasRes) {
    $flatZip = Join-Path $build 'res.zip'
    $rc = Run-Native $aapt2 @('compile', '--dir', $resDir, '-o', $flatZip) $a2err
    if ($rc -ne 0) { Get-Content -LiteralPath $a2err -Tail 40 | Write-Host; Fail "aapt2 compile 失败 rc=$rc" }
    $rc = Run-Native $aapt2 @('link', '-o', $linked, '-I', $androidJar, '--manifest', $manifest,
        '--java', $genDir, '--extra-packages', 'com.alipay.sdk', '--auto-add-overlay', '-0', 'apk', '-0', 'webp', $flatZip) $a2err
} else {
    $rc = Run-Native $aapt2 @('link', '-o', $linked, '-I', $androidJar, '--manifest', $manifest,
        '--java', $genDir, '--extra-packages', 'com.alipay.sdk') $a2err
}
if ($rc -ne 0) {
    Get-Content -LiteralPath $a2err -Tail 40 | Write-Host
    Fail "aapt2 link 失败 rc=$rc"
}

# ───────────────────────── 2. javac ─────────────────────────
Step '2/8 javac'
$sources = @()
$sources += Get-ChildItem -LiteralPath $srcDir -Recurse -File -Filter *.java | ForEach-Object { $_.FullName }
if (Test-Path -LiteralPath $genDir) {
    $sources += Get-ChildItem -LiteralPath $genDir -Recurse -File -Filter *.java -ErrorAction SilentlyContinue | ForEach-Object { $_.FullName }
}
if ($sources.Count -eq 0) { Fail "源码目录为空: $srcDir" }
$cp = $androidJar
$jars = @(Get-ChildItem -LiteralPath $libsDir -File -Filter *.jar -ErrorAction SilentlyContinue)
foreach ($j in $jars) { $cp = $cp + ';' + $j.FullName }
# libs-compile 里的 jar 只参与编译/解析引用，不打进 dex（运行时由系统提供实现）。
# 目前只有 org.apache.http.legacy.jar：支付宝 SDK 引用 55 个 org/apache/http 类型，
# android.jar 只含 18 个条目，不打进 dex 会 NoClassDefFoundError；而 manifest 里
# 已声明 <uses-library org.apache.http.legacy required=false>，Android 9+ 由系统提供。
$compileOnlyJars = @()
if (Test-Path -LiteralPath $compileOnlyDir) {
    $compileOnlyJars = @(Get-ChildItem -LiteralPath $compileOnlyDir -File -Filter *.jar -ErrorAction SilentlyContinue)
    foreach ($j in $compileOnlyJars) { $cp = $cp + ';' + $j.FullName }
}

$argFile = Join-Path $build 'javac.args'
$argLines = @()
$argLines += '-encoding'
$argLines += 'UTF-8'
$argLines += '-source'
$argLines += '17'
$argLines += '-target'
$argLines += '17'
$argLines += '-nowarn'
$argLines += '-Xlint:none'
$argLines += '-XDignore.symbol.file'

$argLines += '-classpath'
$argLines += ("`"" + ($cp -replace '\\', '/') + "`"")
$argLines += '-d'
$argLines += ('"' + ($clsDir -replace '\\', '/') + '"')
foreach ($s in $sources) { $argLines += ('"' + ($s -replace '\\', '/') + '"') }
# javac 读 @argfile 用系统默认编码；中文路径在 GBK 下能存活，UTF-8 会 MalformedInput
Set-Content -LiteralPath $argFile -Value $argLines -Encoding Default

$jerr = Join-Path $logDir 'javac.log'
& cmd /c "`"$javac`" @`"$argFile`" > `"$jerr`" 2>&1"
$jrc = $LASTEXITCODE
if ($jrc -ne 0) {
    Get-Content -LiteralPath $jerr -Tail 60 | Write-Host
    Fail "javac 失败 rc=$jrc"
}
Step "   javac ok, 类文件 $((Get-ChildItem -LiteralPath $clsDir -Recurse -File -Filter *.class | Measure-Object).Count) 个"

# ───────────────────────── 3. d8 ─────────────────────────
Step '3/8 d8'
$classInputs = @(Get-ChildItem -LiteralPath $clsDir -Recurse -File -Filter *.class | ForEach-Object { $_.FullName })
$dexOut = Join-Path $dexDir 'classes.dex'
$d8in = Join-Path $build 'd8.rsp'
$d8lines = @()
# 两条铁律（实测 d8 8.10.9）：
#   1. jar 必须挂 --classpath，否则被当程序输入报 Unsupported source file type
#   2. rsp 里的路径不能加引号，且要用正斜杠；加引号会把 " 当路径首字符
foreach ($j in $jars) {
    $d8lines += '--classpath'
    $d8lines += ($j.FullName -replace '\\', '/')
}
foreach ($j in $compileOnlyJars) {
    $d8lines += '--classpath'
    $d8lines += ($j.FullName -replace '\\', '/')
}
foreach ($c in $classInputs) {
    $d8lines += ($c -replace '\\', '/')
}
# 依赖 jar 既要 --classpath（解析引用），也要作为程序输入，否则 zxing 不会被 dex 进来
$d8lines += ($jars | ForEach-Object { $_.FullName -replace '\\', '/' })
Set-Content -LiteralPath $d8in -Value $d8lines -Encoding Default

$derr = Join-Path $logDir 'd8.log'
# cmd /c 不认 @"file" 这种写法（会报 The syntax of the command is incorrect），
# 只能 @file 不带引号 —— 所以先 cd 到 build 目录再用相对路径，避开空格与中文
Push-Location -LiteralPath $build
try {
    & cmd /c "`"$d8`" --min-api 24 --lib `"$androidJar`" --output `"$dexDir`" @d8.rsp 2>&1" | Tee-Object -FilePath $derr | Out-Null
} finally { Pop-Location }
if (-not (Test-Path -LiteralPath $dexOut)) {
    Get-Content -LiteralPath $derr -Tail 60 | Write-Host
    Fail 'd8 没有产出 classes.dex'
}
Step "   d8 ok, classes.dex $((Get-Item $dexOut).Length) 字节"

# ───────────────────────── 4. 组装 APK ─────────────────────────
Step '4/8 组装 APK'
$unsigned = Join-Path $build 'unsigned.apk'
$packer = Join-Path $root 'tools\apk_pack.py'
if (-not (Test-Path -LiteralPath $packer)) { Fail "缺少 $packer" }

# 三条实测结论（照着走，别换写法）：
#   1. .NET ZipFile 的 Update 模式在这台机上写回 zip 会把条目的长度/压缩方法弄坏
#      （python 读回来 size 对不上、zlib 报 incorrect header check）。
#   2. aapt2 直接在 NTFS 目录上做 -A，子目录条目会写成反斜杠
#      （assets/www\assets\app.js），Android 上 404；-A 传 zip 又报「系统找不到指定的设备」。
#   3. 所以 aapt2 只出「资源 + manifest」的 ap_，再由 apk_pack.py 从零写整个 zip：
#      逐条算 CRC、手写 local header / 中央目录 / EOCD，resources.arsc 保持 STORED。
& $python $packer $linked $dexOut $assetsStage $unsigned 2>&1 | Write-Host
if ($LASTEXITCODE -ne 0 -or -not (Test-Path -LiteralPath $unsigned)) { Fail '组装 APK 失败' }
Step "   unsigned.apk $((Get-Item $unsigned).Length) 字节"

# ───────────────────────── 5. zipalign ─────────────────────────
Step '5/8 zipalign'
$aligned = Join-Path $build 'aligned.apk'
$zerr = Join-Path $logDir 'zipalign.log'
$rc = Run-Native $zipalign @('-f', '-p', '4', $unsigned, $aligned) $zerr
if ($rc -ne 0 -or -not (Test-Path -LiteralPath $aligned)) {
    Get-Content -LiteralPath $zerr -Tail 30 | Write-Host
    Fail "zipalign 失败 rc=$rc"
}

# ───────────────────────── 6. apksigner ─────────────────────────
Step '6/8 apksigner'
$signed = Join-Path $apkDir $apkName
$serr = Join-Path $logDir 'apksigner.log'
& cmd /c "`"$apksigner`" sign --ks `"$keystore`" --ks-key-alias $ksAlias --ks-pass pass:$ksPass --key-pass pass:$ksPass --v1-signing-enabled true --v2-signing-enabled true --v3-signing-enabled true --out `"$signed`" `"$aligned`" 2>&1" | Tee-Object -FilePath $serr | Out-Null
if (-not (Test-Path -LiteralPath $signed)) {
    Get-Content -LiteralPath $serr -Tail 40 | Write-Host
    Fail 'apksigner 没有产出签名包'
}

# ───────────────────────── 7. badging 断言 ─────────────────────────
Step '7/8 aapt2 dump badging'
$badging = & $aapt2 dump badging $signed 2>&1 | Out-String
Set-Content -LiteralPath (Join-Path $logDir 'badging.txt') -Value $badging -Encoding UTF8
$expectVc = "versionCode='$versionCode' versionName='$versionName'"
if ($badging -notmatch [regex]::Escape("versionCode='$versionCode'") -or
    $badging -notmatch [regex]::Escape("versionName='$versionName'")) {
    Write-Host $badging -ForegroundColor Red
    Fail "badging 版本不匹配, 期望 $expectVc"
}
if ($badging -notmatch "package: name='cn\.ntu\.kebiao'") { Fail 'badging 包名不是 cn.ntu.kebiao' }
Step "   badging ok: $expectVc"

# ───────────────────────── 8. 载荷自检 ─────────────────────────
if (-not $SkipTest) {
    Step '8/8 APK 载荷自检'
    $apkTest = Join-Path $android 'test\ApkPayloadTest.java'
    if (Test-Path -LiteralPath $apkTest) {
        $testOut = Join-Path $build 'test-classes'
        New-Item -ItemType Directory -Path $testOut -Force | Out-Null
        $terr = Join-Path $logDir 'apktest.log'
        & $javac -encoding UTF-8 -nowarn -d $testOut $apkTest 2>&1 | Out-Null
        if ($LASTEXITCODE -ne 0) { Fail 'ApkPayloadTest 编译失败' }
        # ApkPayloadTest.main 签名: main(String[] args) 读 args[0]=APK、args[1]=仓库根
        $jout = & $java "-Dfile.encoding=UTF-8" -cp $testOut ApkPayloadTest $signed $root 2>&1 | Out-String
        Write-Host $jout
        Set-Content -LiteralPath $terr -Value $jout -Encoding UTF8
        if ($jout -match 'Exception in thread') { Fail "APK 载荷自检抛异常:`n$jout" }
        if ($jout -notmatch '(\d+)/(\d+) 通过') { Fail "APK 载荷自检没跑出结论:`n$jout" }
        $m = [regex]::Match($jout, '(\d+)/(\d+) 通过')
        if ($m.Groups[1].Value -ne $m.Groups[2].Value) { Fail "APK 载荷自检 $($m.Value) 有失败项" }
    } else {
        Step "   跳过: 没找到 $apkTest"
    }
} else {
    Step '8/8 已跳过载荷自检 (-SkipTest)'
}

# ───────────────────────── 汇总 ─────────────────────────
$hash = (Get-FileHash -LiteralPath $signed -Algorithm SHA256).Hash
$size = (Get-Item $signed).Length
$copy = Join-Path $root $apkName
Copy-Item -LiteralPath $signed -Destination $copy -Force

Write-Host ''
Write-Host "APK     : $copy" -ForegroundColor Green
Write-Host "包名    : cn.ntu.kebiao"
Write-Host "版本    : $versionName (versionCode $versionCode)"
Write-Host "大小    : $size 字节"
Write-Host "SHA-256 : $hash"
Write-Host "日志    : $logDir"
Write-Host ''
Write-Host "安装: D:\apkbuild\pt\platform-tools\adb.exe install -r `"$copy`"" -ForegroundColor Yellow
exit 0
