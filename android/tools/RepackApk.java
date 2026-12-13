import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Enumeration;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * 重打包 APK：
 *   1) 把条目名里的反斜杠换成正斜杠（aapt2 在 Windows 上会写出 assets\www\index.html）
 *   2) resources.arsc 用 STORED（不压缩）——targetSdk >= 30 时 Android 强制要求，
 *      否则安装报 INSTALL_PARSE_FAILED，.NET 的 CompressionLevel.NoCompression 做不到这点
 *      （它只是 0 级 deflate，method 仍是 8）
 *   3) 放入 classes.dex
 *   4) 固定时间戳，保证构建可复现
 *
 * 用法：java RepackApk <in.apk> <out.apk> <classes.dex>
 */
public final class RepackApk {

    private static final String MUST_STORE = "resources.arsc";
    // 固定为 2026-01-01 00:00:00 UTC 对应的 DOS 时间
    private static final long FIXED_TIME = 1767225600000L;

    public static void main(String[] args) throws Exception {
        if (args.length < 3) {
            System.err.println("用法: java RepackApk <in.apk> <out.apk> <classes.dex>");
            System.exit(2);
        }
        File in = new File(args[0]);
        File out = new File(args[1]);
        File dex = new File(args[2]);

        ZipFile src = new ZipFile(in);
        ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(out));
        zos.setMethod(ZipOutputStream.DEFLATED);

        int renamed = 0, stored = 0;
        Enumeration<? extends ZipEntry> en = src.entries();
        while (en.hasMoreElements()) {
            ZipEntry e = en.nextElement();
            String name = e.getName().replace('\\', '/');
            if (!name.equals(e.getName())) renamed++;
            if (name.endsWith("/") || e.isDirectory()) continue;

            byte[] data = readAll(src.getInputStream(e));
            boolean store = name.equals(MUST_STORE);
            putEntry(zos, name, data, store);
            if (store) stored++;
        }
        src.close();

        putEntry(zos, "classes.dex", readAll(new java.io.FileInputStream(dex)), false);
        zos.finish();
        zos.close();

        System.out.println("规范化路径 " + renamed + " 个；STORED 条目 " + stored + " 个（resources.arsc）；classes.dex 已加入");
    }

    private static void putEntry(ZipOutputStream zos, String name, byte[] data, boolean store)
            throws IOException {
        ZipEntry e = new ZipEntry(name);
        e.setTime(FIXED_TIME);
        if (store) {
            CRC32 crc = new CRC32();
            crc.update(data);
            e.setMethod(ZipEntry.STORED);
            e.setSize(data.length);
            e.setCompressedSize(data.length);
            e.setCrc(crc.getValue());
        } else {
            e.setMethod(ZipEntry.DEFLATED);
        }
        zos.putNextEntry(e);
        zos.write(data);
        zos.closeEntry();
    }

    private static byte[] readAll(InputStream in) throws IOException {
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
}
