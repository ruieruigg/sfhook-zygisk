package com.xhr.sfhook.tool;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

public final class ManifestTool {
    private ManifestTool() {}

    private static int u16(byte[] d, int o) {
        return (d[o] & 0xff) | ((d[o + 1] & 0xff) << 8);
    }

    private static int u32(byte[] d, int o) {
        return (d[o] & 0xff) | ((d[o + 1] & 0xff) << 8)
            | ((d[o + 2] & 0xff) << 16) | ((d[o + 3] & 0xff) << 24);
    }

    private static String[] parseStringPool(byte[] d, int off) {
        int count = u32(d, off + 8);
        if (count < 0 || count > 200000) return new String[0];
        if (off + 28 + count * 4 > d.length) return new String[0];
        int flags = u32(d, off + 16);
        int stringsStart = off + u32(d, off + 20);
        String[] out = new String[count];
        boolean utf8 = (flags & 0x100) != 0;
        for (int i = 0; i < count; i++) {
            int so = off + 28 + i * 4;
            if (so + 4 > d.length) break;
            int p = stringsStart + u32(d, so);
            try {
                int len;
                if (utf8) {
                    int b = d[p++] & 0xff;
                    if ((b & 0x80) != 0) {
                        len = ((b & 0x7f) << 8) | (d[p++] & 0xff);
                        int b2 = d[p++] & 0xff;
                        len = ((b2 & 0x80) != 0)
                            ? (((b2 & 0x7f) << 8) | (d[p++] & 0xff))
                            : b2;
                    } else {
                        int b2 = d[p++] & 0xff;
                        len = ((b2 & 0x80) != 0)
                            ? (((b2 & 0x7f) << 8) | (d[p++] & 0xff))
                            : b2;
                    }
                    out[i] = new String(d, p, len, StandardCharsets.UTF_8);
                } else {
                    int u = u16(d, p); p += 2;
                    if ((u & 0x8000) != 0) {
                        len = ((u & 0x7fff) << 16) | u16(d, p); p += 2;
                    } else len = u;
                    out[i] = new String(d, p, len * 2, StandardCharsets.UTF_16LE);
                }
            } catch (Throwable ignored) { out[i] = ""; }
        }
        return out;
    }

    private static void fail(String msg) {
        System.out.println("ERR=" + msg);
    }

    public static void main(String[] args) {
        try {
            if (args == null || args.length == 0) { fail("no apk"); return; }
            File apk = new File(args[0]);
            ZipFile zf = new ZipFile(apk);
            byte[] d;
            try {
                ZipEntry e = zf.getEntry("AndroidManifest.xml");
                if (e == null) { fail("no manifest"); return; }
                InputStream in = zf.getInputStream(e);
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                try {
                    byte[] buf = new byte[8192];
                    int n;
                    long total = 0;
                    while ((n = in.read(buf)) > 0) {
                        total += n;
                        if (total > 16L * 1024L * 1024L) { fail("manifest too big"); return; }
                        bos.write(buf, 0, n);
                    }
                } finally { in.close(); }
                d = bos.toByteArray();
            } finally { zf.close(); }
            if (d.length < 8 || u16(d, 0) != 0x0003) { fail("not axml"); return; }
            String pkg = "";
            int versionCode = 0;
            int versionCodeMajor = 0;
            ArrayList<String> perms = new ArrayList<String>();
            String[] strings = new String[0];
            int off = 8;
            while (off + 8 <= d.length) {
                int type = u16(d, off);
                int size = u32(d, off + 4);
                if (size < 8 || off + size > d.length) break;
                if (type == 0x0001) {
                    strings = parseStringPool(d, off);
                } else if (type == 0x0102) {
                    if (off + 28 > d.length) break;
                    int nameIdx = u32(d, off + 20);
                    String elem = nameIdx < strings.length ? strings[nameIdx] : "";
                    int attrStart = u16(d, off + 24);
                    int attrSize = u16(d, off + 26);
                    int attrCount = u16(d, off + 28);
                    if (attrCount > 4096 || attrSize < 20) { off += size; continue; }
                    int base = off + 16 + attrStart;
                    for (int i = 0; i < attrCount; i++) {
                        int a = base + i * attrSize;
                        if (a + 20 > off + size) break;
                        int nameString = u32(d, a + 4);
                        int raw = u32(d, a + 8);
                        int dataType = d[a + 15] & 0xff;
                        int data = u32(d, a + 16);
                        String aname = nameString < strings.length ? strings[nameString] : "";
                        String val = null;
                        if (raw >= 0 && raw < strings.length) val = strings[raw];
                        else if (dataType == 0x03 && data >= 0 && data < strings.length) val = strings[data];
                        if ("manifest".equals(elem)) {
                            if ("package".equals(aname) && val != null) pkg = val;
                            else if ("versionCode".equals(aname) && (dataType == 0x10 || dataType == 0x11)) versionCode = data;
                            else if ("versionCodeMajor".equals(aname) && (dataType == 0x10 || dataType == 0x11)) versionCodeMajor = data;
                        } else if ("uses-permission".equals(elem) || "uses-permission-sdk-23".equals(elem)) {
                            if ("name".equals(aname) && val != null && val.matches("[A-Za-z0-9_.]+")
                                    && !perms.contains(val)) {
                                perms.add(val);
                            }
                        }
                    }
                }
                off += size;
            }
            System.out.println("PKG=" + pkg);
            System.out.println("VC=" + versionCode);
            System.out.println("VCMAJOR=" + versionCodeMajor);
            for (String p : perms) System.out.println("PERM=" + p);
        } catch (Throwable t) {
            fail(String.valueOf(t));
        }
    }
}
