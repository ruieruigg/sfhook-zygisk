package com.xhr.sfhook.webui;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.StringReader;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import android.os.Build;

import org.json.JSONObject;
import org.xmlpull.v1.XmlPullParser;

public final class WebUiServer {
    private static final int PORT = 8787;
    private static final String[] CARD_HOSTS = {"www.keyt.cn", "keyt.srwz.net", "vip.keyt.top"};
    private static final String USER_ID = "xuhairui888";
    private static final String APP_ID = "comxhrsfhook";
    private static final String CARD_PATH = "/kami/" + USER_ID + "/check.php";

    private static Object bootCall(String name, Class<?>[] types, Object... args) throws Exception {
        Class<?> c = Class.forName("com.xhr.sfhook.boot.WebUiBootstrap");
        java.lang.reflect.Method m = c.getMethod(name, types);
        return m.invoke(null, args);
    }

    private static String nativeNonce() throws Exception {
        Object v = bootCall("v2Nonce", new Class[0]);
        return v == null ? null : String.valueOf(v);
    }

    private static String nativeVerifyV2(String raw, String user, String app, String card, String nonce) throws Exception {
        Object v = bootCall("v2Verify",
            new Class[]{String.class, String.class, String.class, String.class, String.class},
            raw, user, app, card, nonce);
        return v == null ? null : String.valueOf(v);
    }

    private static String nativeReceiptSign(String data) throws Exception {
        Object v = bootCall("receiptSign", new Class[]{String.class}, data);
        return v == null ? null : String.valueOf(v);
    }
    private static final long HEARTBEAT_OK_TTL = 28800000L;
    private static final long HEARTBEAT_FAIL_LIMIT = 9000000L;

    private static String moduleDir = "/data/adb/modules/sfhook_zygisk";
    private static String dataDir = "/data/adb/sfhook";
    private static String webroot;
    private static String licenseFile;
    private static String receiptFile;
    private static String configFile;
    private static String tokenFile;
    private static String logDir;
    private static String logFile;
    private static final Object LOG_LOCK = new Object();
    private static final long LOG_MAX_BYTES = 4L * 1024L * 1024L;
    private static Thread logThread;
    private static Process logcatProc;
    private static final String[] LOG_TAGS = {"SfHook", "SfHookZygisk", "SfHookCore", "SfHookLsplant", "SfMicRelay", "RelayBootstrap"};
    private static final String UPDATE_MANIFEST_URL =
        "https://gitee.com/xhr-git/release/raw/sfhook-zygisk/update.json";
    private static final String UPDATE_MANIFEST_MIRROR_URL =
        "https://raw.gitcode.com/xuhairui/release-repo/raw/sfhook-zygisk/update.json";
    private static final long UPDATE_MAX_BYTES = 64L * 1024L * 1024L;
    private static volatile boolean updating = false;
    private static volatile String updateStage = "";
    private static volatile long updateDone = 0;
    private static volatile long updateTotal = 0;
    private static final ThreadLocal<String> LAST_SIGNED_DATA = new ThreadLocal<String>();
    private static final ThreadLocal<String> LAST_SIGNED_SIGN = new ThreadLocal<String>();

    private static final Object LICENSE_LOCK = new Object();
    private static JSONObject license = new JSONObject();
    private static JSONObject config = new JSONObject();
    private static volatile long failSince = 0L;
    private static volatile boolean networkError = false;

    private WebUiServer() {}

    public static void main(String[] args) {
        if (args.length > 0 && args[0] != null && !args[0].isEmpty()) {
            moduleDir = args[0];
        }
        try { new File(dataDir).mkdirs(); } catch (Throwable ignored) {}
        webroot = moduleDir + "/webroot";
        licenseFile = dataDir + "/license.json";
        receiptFile = dataDir + "/license.receipt";
        configFile = dataDir + "/config.json";
        tokenFile = moduleDir + "/webui.token";
        logDir = dataDir + "/logs";
        try { new File(logDir).mkdirs(); } catch (Throwable ignored) {}
        logFile = logDir + "/sfhook.log";
        loadState();
        applyProps();
        syncLogCapture();
        startHeartbeat();
        try {
            ServerSocket server = new ServerSocket(PORT, 16, InetAddress.getByName("127.0.0.1"));
            System.out.println("WebUiServer listening on 127.0.0.1:" + PORT);
            while (true) {
                final Socket socket = server.accept();
                Thread t = new Thread(new Runnable() {
                    public void run() {
                        handle(socket);
                    }
                });
                t.setDaemon(true);
                t.start();
            }
        } catch (Throwable t) {
            System.err.println("WebUiServer error: " + t);
        }
    }

    private static void loadState() {
        synchronized (LICENSE_LOCK) {
            license = readJson(licenseFile);
            if (license == null) {
                license = new JSONObject();
            }
            config = readJson(configFile);
            if (config == null) {
                config = new JSONObject();
            }
            try {
                boolean changed = false;
                if (!config.has("enabled")) {
                    config.put("enabled", true);
                    changed = true;
                }
                if (!config.has("debug_log")) {
                    config.put("debug_log", false);
                    changed = true;
                }
                if (!config.has("mode")) {
                    config.put("mode", defaultMode());
                    changed = true;
                }
                if (!config.has("mode_user_set")) {
                    config.put("mode_user_set", false);
                    changed = true;
                }
                if (!config.optBoolean("mode_user_set", false) && Build.VERSION.SDK_INT <= 33) {
                    if (!"hook".equals(config.optString("mode", "hook"))) {
                        config.put("mode", "hook");
                        changed = true;
                    }
                }
                if (!config.has("inject_sources")) {
                    config.put("inject_sources", "4");
                    changed = true;
                }
                if (changed) {
                    writeJson(configFile, config);
                }
            } catch (Throwable ignored) {}
        }
    }

    private static JSONObject readJson(String path) {
        try {
            File file = new File(path);
            if (!file.isFile() || file.length() == 0) {
                return null;
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            FileInputStream in = new FileInputStream(file);
            try {
                byte[] buf = new byte[4096];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                }
            } finally {
                in.close();
            }
            return new JSONObject(new String(out.toByteArray(), StandardCharsets.UTF_8));
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void writeJson(String path, JSONObject obj) {
        try {
            File file = new File(path);
            File tmp = new File(path + ".tmp");
            FileOutputStream out = new FileOutputStream(tmp, false);
            try {
                out.write(obj.toString().getBytes(StandardCharsets.UTF_8));
                out.flush();
                out.getFD().sync();
            } finally {
                out.close();
            }
            if (!tmp.renameTo(file)) {
                byte[] data = obj.toString().getBytes(StandardCharsets.UTF_8);
                FileOutputStream fallback = new FileOutputStream(file, false);
                try {
                    fallback.write(data);
                } finally {
                    fallback.close();
                }
                tmp.delete();
            }
        } catch (Throwable ignored) {}
    }

    private static boolean isLicensed() {
        synchronized (LICENSE_LOCK) {
            long lastOk = license.optLong("last_ok", 0L);
            return license.optBoolean("activated", false) &&
                lastOk > 0L &&
                System.currentTimeMillis() - lastOk <= HEARTBEAT_OK_TTL;
        }
    }

    private static boolean isEnabled() {
        synchronized (LICENSE_LOCK) {
            return isLicensed() && config.optBoolean("enabled", true);
        }
    }

    private static boolean isDebugLog() {
        synchronized (LICENSE_LOCK) {
            return config.optBoolean("debug_log", false);
        }
    }

    private static void applyProps() {
        boolean enabled = isEnabled();
        setProp("persist.sfhook.licensed", isLicensed() ? "1" : "0");
        setProp("persist.sfhook.enabled", enabled ? "1" : "0");
        setProp("persist.sfhook.log", isDebugLog() ? "1" : "0");
        updateModuleStatus(enabled);
        long remain;
        String device;
        synchronized (LICENSE_LOCK) {
            remain = license.optLong("remain_sec", Long.MIN_VALUE);
            device = license.optString("mac", "");
        }
        setProp("persist.sfhook.expire", remain == Long.MIN_VALUE ? "" : (remain < 0 ? "forever" : String.valueOf(remain)));
        setProp("persist.sfhook.device", device == null ? "" : device);
    }

    private static void setProp(String key, String value) {
        try {
            Process process = Runtime.getRuntime().exec(new String[]{"/system/bin/setprop", key, value == null ? "" : value});
            process.waitFor();
        } catch (Throwable ignored) {}
    }

    private static String defaultMode() {
        return Build.VERSION.SDK_INT <= 33 ? "hook" : "relay";
    }

    private static String getMode() {
        synchronized (LICENSE_LOCK) {
            String m = config.optString("mode", defaultMode());
            return "hook".equals(m) ? "hook" : "relay";
        }
    }

    private static String getInjectSources() {
        synchronized (LICENSE_LOCK) {
            return config.optString("inject_sources", "4");
        }
    }

    private static boolean validSources(String sources) {
        if (sources == null || sources.trim().isEmpty()) return false;
        String[] parts = sources.split(",");
        for (String part : parts) {
            part = part.trim();
            if (part.isEmpty()) continue;
            try {
                int v = Integer.parseInt(part);
                if (v < 0 || v > 10) return false;
            } catch (Throwable t) {
                return false;
            }
        }
        return true;
    }

    private static void updateModuleStatus(boolean enabled) {
        try {
            File prop = new File(moduleDir, "module.prop");
            String text = readText(prop);
            if (text == null || text.isEmpty()) return;
            String mode = getMode();
            String status;
            if (!enabled || !isLicensed()) status = "[未启用]";
            else if ("hook".equals(mode)) status = "[Hook模式]";
            else status = "[中继模式]";
            StringBuilder out = new StringBuilder();
            String[] lines = text.replace("\r\n", "\n").split("\n");
            for (String line : lines) {
                if (line.startsWith("description=")) {
                    out.append("description=").append(status).append('\n');
                } else if (!line.isEmpty()) {
                    out.append(line).append('\n');
                }
            }
            File tmp = new File(moduleDir, "module.prop.tmp");
            FileOutputStream fos = new FileOutputStream(tmp);
            fos.write(out.toString().getBytes(StandardCharsets.UTF_8));
            fos.close();
            tmp.renameTo(prop);
        } catch (Throwable ignored) {}
    }

    private static String readText(File file) {
        try {
            FileInputStream in = new FileInputStream(file);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[1024];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            in.close();
            return out.toString("UTF-8");
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void forceStopTarget() {
        try {
            Process process = Runtime.getRuntime().exec(new String[]{"/system/bin/am", "force-stop", "com.sgs.next"});
            process.waitFor();
        } catch (Throwable ignored) {}
    }

    private static String readSavedDeviceId() {
        try {
            File f = new File(dataDir, "device_id");
            if (!f.isFile() || f.length() == 0) return "";
            String s = readText(f);
            return s == null ? "" : s.trim();
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static void saveDeviceId(String id) {
        try {
            if (id == null || id.isEmpty()) return;
            File f = new File(dataDir, "device_id");
            File tmp = new File(dataDir, "device_id.tmp");
            FileOutputStream out = new FileOutputStream(tmp);
            out.write(id.getBytes(StandardCharsets.UTF_8));
            out.close();
            tmp.renameTo(f);
            try { Runtime.getRuntime().exec(new String[]{"/system/bin/chmod", "600", f.getAbsolutePath()}).waitFor(); } catch (Throwable ignored) {}
        } catch (Throwable ignored) {}
    }

    private static String deviceId() {
        String saved = readSavedDeviceId();
        if (!saved.isEmpty()) return saved;
        synchronized (LICENSE_LOCK) {
            String licensedMac = license.optString("mac", "");
            if (licensedMac != null && !licensedMac.isEmpty()) {
                saveDeviceId(licensedMac);
                return licensedMac;
            }
        }
        String id = computeDeviceId();
        saveDeviceId(id);
        return id;
    }

    private static boolean validSerial(String s) {
        return s != null && !s.isEmpty() &&
            !"unknown".equalsIgnoreCase(s) &&
            !"0123456789abcdef".equalsIgnoreCase(s);
    }

    private static String computeDeviceId() {
        String serial = execLine("/system/bin/getprop", "ro.ril.oem.psno");
        if (!validSerial(serial)) serial = execLine("/system/bin/getprop", "ro.vendor.oem.psno");
        if (!validSerial(serial)) serial = execLine("/system/bin/getprop", "ro.serialno");
        if (!validSerial(serial)) serial = execLine("/system/bin/getprop", "ro.boot.serialno");
        if (validSerial(serial)) return serial;
        String mac = null;
        try {
            List<NetworkInterface> interfaces = Collections.list(NetworkInterface.getNetworkInterfaces());
            for (NetworkInterface ni : interfaces) {
                if (ni != null && "wlan0".equalsIgnoreCase(ni.getName())) {
                    byte[] address = ni.getHardwareAddress();
                    if (address != null && address.length > 0) {
                        StringBuilder sb = new StringBuilder();
                        for (byte b : address) {
                            sb.append(String.format(Locale.US, "%02x", b & 255));
                        }
                        String candidate = sb.toString();
                        if (!"020000000000".equals(candidate)) {
                            for (int i = 0; i < candidate.length(); i++) {
                                if (candidate.charAt(i) != '0') {
                                    mac = candidate;
                                    break;
                                }
                            }
                        }
                    }
                    break;
                }
            }
        } catch (Throwable ignored) {}
        if (mac == null || mac.isEmpty()) {
            mac = execLine("/system/bin/settings", "get", "secure", "android_id");
        }
        if (mac == null) {
            mac = "";
        }
        return mac.replace(":", "").toLowerCase(Locale.US) + "MAC";
    }

    private static String execLine(String... cmd) {
        try {
            Process process = Runtime.getRuntime().exec(cmd);
            InputStream in = process.getInputStream();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[256];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            process.waitFor();
            String value = new String(out.toByteArray(), StandardCharsets.UTF_8).trim();
            return value.isEmpty() ? null : value;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String httpGet(String url) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        try {
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(8000);
            conn.setRequestMethod("GET");
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 13; Mobile) AppleWebKit/537.36 Chrome/120.0.0.0 Safari/537.36");
            conn.setRequestProperty("Accept", "*/*");
            conn.setRequestProperty("Accept-Encoding", "identity");
            conn.setRequestProperty("Cache-Control", "no-cache");
            conn.setRequestProperty("X-Kami-SigVer", "2");
            int code = conn.getResponseCode();
            InputStream in = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
            if (in == null) {
                throw new IOException("HTTP " + code);
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            in.close();
            byte[] data = out.toByteArray();
            if (data.length >= 2 && (data[0] & 255) == 31 && (data[1] & 255) == 139) {
                GZIPInputStream gzip = new GZIPInputStream(new java.io.ByteArrayInputStream(data));
                ByteArrayOutputStream gunzip = new ByteArrayOutputStream();
                byte[] gbuf = new byte[4096];
                int gn;
                while ((gn = gzip.read(gbuf)) > 0) {
                    gunzip.write(gbuf, 0, gn);
                }
                gzip.close();
                data = gunzip.toByteArray();
            }
            String text = new String(data, StandardCharsets.UTF_8);
            if (code >= 400) {
                throw new IOException("HTTP " + code + ": " + text);
            }
            return text;
        } finally {
            conn.disconnect();
        }
    }

    private static String md5(String value) throws Exception {
        byte[] digest = MessageDigest.getInstance("MD5").digest(value.getBytes(StandardCharsets.UTF_8));
        StringBuilder sb = new StringBuilder(digest.length * 2);
        for (byte b : digest) {
            sb.append(String.format(Locale.US, "%02x", b & 255));
        }
        return sb.toString();
    }

    private static String verifyResponse(String raw, String card, String nonce) throws Exception {
        if (raw == null) throw new Exception("空响应");
        String s = raw.replace("\ufeff", "").trim();
        if (s.indexOf('\n') >= 0) {
            String[] lines = s.split("\n");
            for (String line : lines) {
                String trimmed = line.trim();
                if (trimmed.contains("|sign=")) {
                    s = trimmed;
                    break;
                }
            }
        }
        if (s.indexOf("|sign=") < 0) {
            throw new Exception("响应格式错误");
        }
        String biz = nativeVerifyV2(s, USER_ID, APP_ID, card == null ? "" : card, nonce == null ? "" : nonce);
        if (biz == null || biz.isEmpty()) {
            throw new Exception("签名校验失败");
        }
        LAST_SIGNED_DATA.set(biz);
        return biz;
    }

    private static String cardRequest(String query, String card) throws Exception {
        Exception last = null;
        for (String host : CARD_HOSTS) {
            try {
                String nonce = nativeNonce();
                if (nonce == null || nonce.length() != 32) throw new Exception("nonce 生成失败");
                String url = "https://" + host + CARD_PATH + "?" + query + "&_n=" + nonce;
                return verifyResponse(httpGet(url), card, nonce);
            } catch (Exception e) {
                last = e;
            }
        }
        if (last == null) throw new Exception("网络请求失败");
        throw last;
    }

    private static String nowStamp() {
        return new java.text.SimpleDateFormat("yyyyMMddHHmmss", Locale.US).format(new java.util.Date());
    }

    private static String cardActivate(String card, String mac) throws Exception {
        String query = "card=" + URLEncoder.encode(card, "UTF-8") +
            "&mac=" + URLEncoder.encode(mac, "UTF-8") +
            "&app=" + URLEncoder.encode(APP_ID, "UTF-8") +
            "&heart=1&t=" + nowStamp() +
            "&_t=" + (System.currentTimeMillis() / 1000L);
        return cardRequest(query, card);
    }

    private static String cardUnbind(String card, String mac) throws Exception {
        String query = "act=self_unbind&card=" + URLEncoder.encode(card, "UTF-8") +
            "&mac=" + URLEncoder.encode(mac, "UTF-8") +
            "&app=" + URLEncoder.encode(APP_ID, "UTF-8") +
            "&_t=" + (System.currentTimeMillis() / 1000L);
        return cardRequest(query, card);
    }

    private static String cardSwitch() throws Exception {
        String query = "act=get_switch&app=" + URLEncoder.encode(APP_ID, "UTF-8") +
            "&t=" + nowStamp() +
            "&_t=" + (System.currentTimeMillis() / 1000L);
        return cardRequest(query, "");
    }

    private static String cardNotice() throws Exception {
        String query = "act=get_notice&app=" + URLEncoder.encode(APP_ID, "UTF-8") +
            "&_t=" + (System.currentTimeMillis() / 1000L);
        for (String host : CARD_HOSTS) {
            try {
                String raw = httpGet("https://" + host + CARD_PATH + "?" + query);
                String trimmed = raw.replace("\ufeff", "").trim();
                if (!trimmed.isEmpty()) return trimmed;
            } catch (Exception ignored) {}
        }
        throw new Exception("公告获取失败");
    }

    private static boolean isOk(String resp) {
        if (resp == null) {
            return false;
        }
        String s = resp.trim();
        return "ok".equalsIgnoreCase(s) || s.startsWith("ok|");
    }

    private static boolean isTooFrequent(String resp) {
        if (resp == null) {
            return false;
        }
        String s = resp.toLowerCase(Locale.US);
        return s.contains("too_frequent") || s.contains("too frequent");
    }

    private static boolean isUnbindOk(String resp) {
        if (resp == null) {
            return false;
        }
        String s = resp.trim();
        String lower = s.toLowerCase(Locale.US);
        if ("ok".equals(lower) || s.startsWith("ok|") || "success".equals(lower) ||
            "unbind_ok".equals(lower) || "unbound".equals(lower) || "1".equals(lower) ||
            s.contains("解绑成功") || lower.contains("unbind success")) {
            return true;
        }
        if (s.startsWith("{")) {
            try {
                JSONObject obj = new JSONObject(s);
                int code = obj.optInt("code", Integer.MIN_VALUE);
                if (code == 1 || code == 200) {
                    return true;
                }
                String msg = obj.optString("msg", obj.optString("message", ""));
                String ml = msg.toLowerCase(Locale.US);
                return "ok".equals(ml) || "success".equals(ml) || msg.contains("解绑成功");
            } catch (Exception ignored) {}
        }
        return false;
    }

    private static long parseRemainSeconds(String resp) {
        if (resp == null) {
            return Long.MIN_VALUE;
        }
        String[] parts = resp.trim().split("\\|");
        List<Long> values = new ArrayList<Long>();
        int start = (parts.length > 0 && "ok".equalsIgnoreCase(parts[0].trim())) ? 1 : 0;
        Pattern pattern = Pattern.compile("(?i)^(\\d+)\\s*(d|day|days|天|h|hour|hours|小时|m|min|mins|minute|minutes|分钟|s|sec|secs|second|seconds|秒)?$");
        for (int i = start; i < parts.length; i++) {
            String value = parts[i].trim();
            if (value.isEmpty()) {
                continue;
            }
            String lower = value.toLowerCase(Locale.US);
            if ("permanent".equals(lower) || "forever".equals(lower) || "lifetime".equals(lower) ||
                "bypass".equals(lower) || "永久".equals(value)) {
                return -1L;
            }
            if ("valid".equals(lower) || "success".equals(lower) || "ok".equals(lower) || "true".equals(lower)) {
                continue;
            }
            Matcher matcher = pattern.matcher(value);
            if (matcher.matches()) {
                try {
                    long amount = Long.parseLong(matcher.group(1));
                    String unit = matcher.group(2);
                    if (unit == null) {
                        values.add(amount);
                    } else {
                        String u = unit.toLowerCase(Locale.US);
                        if ("d".equals(u) || "day".equals(u) || "days".equals(u) || "天".equals(unit)) {
                            values.add(amount * 1440L);
                        } else if ("h".equals(u) || "hour".equals(u) || "hours".equals(u) || "小时".equals(unit)) {
                            values.add(amount * 60L);
                        } else if ("s".equals(u) || "sec".equals(u) || "secs".equals(u) ||
                            "second".equals(u) || "seconds".equals(u) || "秒".equals(unit)) {
                            values.add(Math.max(1L, (amount + 59L) / 60L));
                        } else {
                            values.add(amount);
                        }
                    }
                } catch (NumberFormatException ignored) {}
            }
        }
        if (values.isEmpty()) {
            return Long.MIN_VALUE;
        }
        if (values.size() == 1) {
            return values.get(0) * 60L;
        }
        if (values.size() == 2) {
            return values.get(1) * 60L + values.get(0) * 86400L;
        }
        return values.get(2) * 60L + values.get(1) * 3600L + values.get(0) * 86400L;
    }

    private static String formatRemain(long seconds) {
        if (seconds == Long.MIN_VALUE) {
            return "";
        }
        if (seconds < 0) {
            return "永久";
        }
        long days = seconds / 86400L;
        long hours = (seconds % 86400L) / 3600L;
        long mins = (seconds % 3600L) / 60L;
        if (days > 0) {
            return days + "天" + hours + "小时";
        }
        if (hours > 0) {
            return hours + "小时" + mins + "分";
        }
        return Math.max(1L, mins) + "分钟";
    }

    private static String errorMessage(String resp) {
        if (resp == null || resp.trim().isEmpty()) {
            return "验证失败";
        }
        String s = resp.trim();
        String lower = s.toLowerCase(Locale.US);
        if (lower.startsWith("error|")) {
            lower = lower.substring(6);
        }
        if (lower.contains("card_empty")) return "请输入卡密";
        if (lower.contains("card_off") || lower.contains("card_closed")) return "卡密通道已关闭";
        if (lower.contains("invalid_card") || lower.contains("card_invalid") ||
            lower.contains("not_exist") || lower.contains("not_exist_card") ||
            lower.contains("no_card") || lower.contains("card_not_found") ||
            lower.contains("not found") || "invalid".equals(lower)) return "卡密不存在或无效";
        if (lower.contains("already_used") || lower.contains("already_use") ||
            lower.contains("card_used") || "used".equals(lower)) return "卡密已被使用";
        if (lower.contains("expired") || lower.contains("timeout") || lower.contains("card_expired")) return "卡密已过期";
        if (lower.contains("disabled") || lower.contains("banned") || lower.contains("ban") ||
            lower.contains("forbid") || lower.contains("card_disabled")) return "卡密已禁用";
        if (lower.contains("too_frequent") || lower.contains("too frequent")) return "请求过快，请稍后再试";
        if (lower.contains("device_mismatch") || lower.contains("devicemismatch") ||
            lower.contains("already_bind") || lower.contains("already_bound") ||
            lower.contains("mac_error") || lower.contains("bind_error") ||
            lower.contains("other_mac") || lower.contains("bound") ||
            lower.contains("bind_other") || lower.contains("other_bind") ||
            lower.contains("other_device") || lower.contains("another")) return "已绑定其他设备，请先解绑";
        if (lower.contains("not_bind") || lower.contains("unbind_mac")) return "未绑定本机";
        if (lower.contains("unbind_fail") || lower.contains("unbind_error")) return "解绑失败";
        if (lower.contains("heartbeat")) return "心跳失败";
        if ("error".equals(lower) || "fail".equals(lower) || "failed".equals(lower) ||
            "false".equals(lower) || "0".equals(lower)) return "验证失败";
        if (s.startsWith("{")) {
            try {
                JSONObject obj = new JSONObject(s);
                String msg = obj.optString("msg", obj.optString("message", ""));
                if (!msg.isEmpty()) {
                    return errorMessage(msg);
                }
            } catch (Exception ignored) {}
        }
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= 19968 && c <= 40959) {
                return s;
            }
        }
        return s.isEmpty() ? "验证失败" : ("验证失败（" + s + "）");
    }

    private static String activationMessage(long remain) {
        return "已激活";
    }

    private static String localizedLicenseMessage(JSONObject lic) {
        boolean activated = lic.optBoolean("activated", false);
        long remain = lic.optLong("remain_sec", Long.MIN_VALUE);
        String raw = lic.optString("message", "");
        if (activated) {
            if (remain == Long.MIN_VALUE && raw.startsWith("ok")) {
                remain = parseRemainSeconds(raw);
            }
            return activationMessage(remain);
        }
        if (raw.startsWith("error") || raw.startsWith("fail") || raw.startsWith("false") || raw.startsWith("0")) {
            return errorMessage(raw);
        }
        return raw;
    }

    private static void saveLicense(String card, String mac, String response) {
        long remain = Long.MIN_VALUE;
        synchronized (LICENSE_LOCK) {
            try {
                remain = parseRemainSeconds(response);
                license.put("card", card == null ? "" : card);
                license.put("mac", mac == null ? "" : mac);
                license.put("activated", true);
                license.put("last_ok", System.currentTimeMillis());
                license.put("remain_sec", remain);
                license.put("message", activationMessage(remain));
                writeJson(licenseFile, license);
            } catch (Throwable ignored) {}
        }
        writeReceipt(mac, remain);
        networkError = false;
        failSince = 0L;
        applyProps();
    }

    private static void writeReceipt(String mac, long remain) {
        try {
            String data = LAST_SIGNED_DATA.get();
            if (data == null || data.isEmpty()) return;
            String sign = nativeReceiptSign(data);
            if (sign == null || sign.isEmpty()) return;
            long expire = remain < 0L ? Long.MAX_VALUE : System.currentTimeMillis() + remain * 1000L;
            String body = "device=" + (mac == null ? "" : mac) + "\n"
                + "expire=" + expire + "\n"
                + "data=" + data + "\n"
                + "sign=" + sign + "\n";
            File tmp = new File(receiptFile + ".tmp");
            FileOutputStream out = new FileOutputStream(tmp);
            out.write(body.getBytes(StandardCharsets.UTF_8));
            out.close();
            tmp.renameTo(new File(receiptFile));
            try { Runtime.getRuntime().exec(new String[]{"/system/bin/chmod", "644", receiptFile}).waitFor(); } catch (Throwable ignored) {}
        } catch (Throwable ignored) {}
    }

    private static void clearLicense(String message) {
        synchronized (LICENSE_LOCK) {
            try {
                license.put("activated", false);
                license.put("last_ok", 0L);
                license.put("remain_sec", Long.MIN_VALUE);
                license.put("card", "");
                license.put("message", message == null ? "" : message);
                writeJson(licenseFile, license);
            } catch (Throwable ignored) {}
        }
        try { new File(receiptFile).delete(); } catch (Throwable ignored) {}
        applyProps();
        forceStopTarget();
        runRelayCtl();
    }

    private static JSONObject statusJson() {
        JSONObject out = new JSONObject();
        try {
            synchronized (LICENSE_LOCK) {
                boolean licensed = isLicensed();
                long remain = license.optLong("remain_sec", Long.MIN_VALUE);
                String card = license.optString("card", "");
                out.put("ok", true);
                out.put("licensed", licensed);
                out.put("activated", license.optBoolean("activated", false));
                out.put("remain_sec", remain);
                out.put("remain_text", formatRemain(remain));
                out.put("message", localizedLicenseMessage(license));
                out.put("card", maskCard(card));
                out.put("device_id", deviceId());
                out.put("enabled", isEnabled());
                out.put("debug_log", isDebugLog());
                out.put("mode", getMode());
                out.put("inject_sources", getInjectSources());
                out.put("log_size", logSize());
                out.put("network_error", networkError);
                if (networkError && !licensed) out.put("message", "网络异常，等待恢复");
                out.put("module_version", moduleVersion());
            }
        } catch (Throwable t) {
            try {
                out.put("ok", false);
                out.put("message", String.valueOf(t));
            } catch (Throwable ignored) {}
        }
        return out;
    }

    private static String maskCard(String card) {
        return card == null ? "" : card;
    }

    private static boolean isPermanentLicenseError(String resp) {
        String lower = resp == null ? "" : resp.toLowerCase(Locale.US);
        return lower.contains("invalid_card") || lower.contains("card_invalid") ||
            lower.contains("not_exist") || lower.contains("no_card") ||
            lower.contains("card_not_found") || lower.contains("card_used") ||
            lower.contains("card_expired") || lower.contains("expired") ||
            lower.contains("card_disabled") || lower.contains("forbid") ||
            lower.contains("card_off") || lower.contains("card_closed") ||
            lower.contains("device_mismatch") || lower.contains("device_bound") ||
            lower.contains("unbind");
    }

    private static void startHeartbeat() {
        Thread thread = new Thread(new Runnable() {
            public void run() {
                try {
                    Thread.sleep(55000L);
                } catch (InterruptedException ignored) {
                    return;
                }
                long retryDelay = 55000L;
                while (true) {
                    String card;
                    String mac;
                    synchronized (LICENSE_LOCK) {
                        card = license.optString("card", "");
                        mac = license.optString("mac", "");
                    }
                    if (card.isEmpty()) {
                        networkError = false;
                        retryDelay = 55000L;
                        sleepQuietly(10000L);
                        continue;
                    }
                    if (mac.isEmpty()) {
                        mac = deviceId();
                    }
                    try {
                        boolean wasLicensed = isLicensed();
                        String resp = cardActivate(card, mac);
                        if (isOk(resp)) {
                            saveLicense(card, mac, resp);
                            if (!wasLicensed) runRelayCtl();
                            retryDelay = 55000L;
                            sleepQuietly(55000L);
                        } else if (isTooFrequent(resp)) {
                            sleepQuietly(80000L);
                        } else if (isPermanentLicenseError(resp)) {
                            clearLicense(errorMessage(resp));
                            retryDelay = 55000L;
                            sleepQuietly(10000L);
                        } else {
                            if (!networkError) {
                                networkError = true;
                                if (failSince == 0L) failSince = System.currentTimeMillis();
                            }
                            boolean beforeApply = isLicensed();
                            applyProps();
                            if (beforeApply && !isLicensed()) {
                                forceStopTarget();
                                runRelayCtl();
                            }
                            retryDelay = Math.min(300000L, retryDelay * 2L);
                            sleepQuietly(retryDelay + (long) (Math.random() * 5000L));
                        }
                    } catch (Exception e) {
                        if (String.valueOf(e.getMessage()).contains("签名校验失败")) {
                            clearLicense("安全校验失败");
                            retryDelay = 55000L;
                            sleepQuietly(10000L);
                            continue;
                        }
                        if (!networkError) {
                            networkError = true;
                            if (failSince == 0L) failSince = System.currentTimeMillis();
                        }
                        boolean beforeApply = isLicensed();
                        applyProps();
                        if (beforeApply && !isLicensed()) {
                            forceStopTarget();
                            runRelayCtl();
                        }
                        retryDelay = Math.min(300000L, retryDelay * 2L);
                        sleepQuietly(retryDelay + (long) (Math.random() * 5000L));
                    }
                }
            }
        }, "sfhook-heartbeat");
        thread.setDaemon(true);
        thread.start();
    }

    private static void sleepQuietly(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {}
    }

    private static void handle(Socket socket) {
        try {
            InputStream in = socket.getInputStream();
            OutputStream out = socket.getOutputStream();
            ByteArrayOutputStream headBuf = new ByteArrayOutputStream();
            int tail = 0;
            while (true) {
                int b = in.read();
                if (b < 0) {
                    return;
                }
                headBuf.write(b);
                if (b == '\r') {
                    tail = (tail == 0 || tail == 2) ? tail + 1 : 0;
                } else if (b == '\n') {
                    tail = (tail == 1 || tail == 3) ? tail + 1 : 0;
                } else {
                    tail = 0;
                }
                if (tail == 4) {
                    break;
                }
            }
            String head = new String(headBuf.toByteArray(), StandardCharsets.ISO_8859_1);
            String[] lines = head.split("\r\n");
            if (lines.length == 0) {
                send(out, 400, "application/json", "{\"ok\":false,\"message\":\"bad request\"}", false);
                return;
            }
            String[] requestLine = lines[0].split(" ");
            if (requestLine.length < 2) {
                send(out, 400, "application/json", "{\"ok\":false,\"message\":\"bad request\"}", false);
                return;
            }
            String method = requestLine[0];
            String rawPath = requestLine[1];
            Map<String, String> headers = new HashMap<String, String>();
            for (int i = 1; i < lines.length; i++) {
                int idx = lines[i].indexOf(':');
                if (idx > 0) {
                    headers.put(lines[i].substring(0, idx).trim().toLowerCase(Locale.US),
                        lines[i].substring(idx + 1).trim());
                }
            }
            int contentLength = 0;
            try {
                if (headers.containsKey("content-length")) {
                    contentLength = Integer.parseInt(headers.get("content-length"));
                }
            } catch (Exception ignored) {}
            byte[] bodyBytes = new byte[Math.max(0, Math.min(contentLength, 65536))];
            int read = 0;
            while (read < bodyBytes.length) {
                int n = in.read(bodyBytes, read, bodyBytes.length - read);
                if (n < 0) {
                    break;
                }
                read += n;
            }
            String body = new String(bodyBytes, 0, read, StandardCharsets.UTF_8);
            String path = rawPath;
            int q = path.indexOf('?');
            if (q >= 0) {
                path = path.substring(0, q);
            }
            path = URLDecoder.decode(path, "UTF-8");
            if ("OPTIONS".equals(method)) {
                send(out, 204, "text/plain", "", true);
                return;
            }
            if (!path.startsWith("/api/")) {
                serveStatic(out, path);
                return;
            }
            if (!tokenOk(headers)) {
                send(out, 403, "application/json", "{\"ok\":false,\"message\":\"forbidden\"}", true);
                return;
            }
            if ("/api/status".equals(path) && "GET".equals(method)) {
                send(out, 200, "application/json", statusJson().toString(), true);
            } else if ("/api/notice".equals(path) && "GET".equals(method)) {
                try {
                    JSONObject obj = new JSONObject();
                    obj.put("ok", true);
                    obj.put("notice", cardNotice());
                    send(out, 200, "application/json", obj.toString(), true);
                } catch (Exception e) {
                    send(out, 200, "application/json", "{\"ok\":false,\"message\":" + JSONObject.quote(String.valueOf(e.getMessage())) + "}", true);
                }
            } else if ("/api/activate".equals(path) && "POST".equals(method)) {
                handleActivate(out, body);
            } else if ("/api/unbind".equals(path) && "POST".equals(method)) {
                handleUnbind(out, body);
            } else if ("/api/config".equals(path) && "POST".equals(method)) {
                handleConfig(out, body);
            } else if ("/api/refresh".equals(path) && "POST".equals(method)) {
                handleRefresh(out);
            } else if ("/api/update/check".equals(path) && "GET".equals(method)) {
                handleUpdateCheck(out);
            } else if ("/api/update/apply".equals(path) && "POST".equals(method)) {
                handleUpdateApply(out);
            } else if ("/api/update/progress".equals(path) && "GET".equals(method)) {
                handleUpdateProgress(out);
            } else if ("/api/update/reboot".equals(path) && "POST".equals(method)) {
                handleReboot(out);
            } else if ("/api/sgs/status".equals(path) && "GET".equals(method)) {
                handleSgsStatus(out);
            } else if ("/api/sgs/progress".equals(path) && "GET".equals(method)) {
                handleSgsProgress(out);
            } else if ("/api/sgs/update".equals(path) && "POST".equals(method)) {
                handleSgsUpdate(out);
            } else if ("/api/log/export".equals(path) && "GET".equals(method)) {
                handleLogExport(out);
            } else if ("/api/log/clear".equals(path) && "POST".equals(method)) {
                handleLogClear(out);
            } else {
                send(out, 404, "application/json", "{\"ok\":false,\"message\":\"not found\"}", true);
            }
        } catch (Throwable t) {
            try {
                send(socket.getOutputStream(), 500, "application/json",
                    "{\"ok\":false,\"message\":" + JSONObject.quote(String.valueOf(t)) + "}", true);
            } catch (Throwable ignored) {}
        } finally {
            try {
                socket.close();
            } catch (Throwable ignored) {}
        }
    }

    private static boolean tokenOk(Map<String, String> headers) {
        String token = headers.get("x-sfhook-token");
        if (token == null || token.isEmpty()) {
            return false;
        }
        try {
            String expected = new String(readAll(new FileInputStream(tokenFile)), StandardCharsets.UTF_8).trim();
            return !expected.isEmpty() && expected.equals(token);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static byte[] readAll(InputStream in) throws IOException {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        } finally {
            in.close();
        }
    }

    private static void handleActivate(OutputStream out, String body) {
        try {
            JSONObject req = new JSONObject(body == null || body.isEmpty() ? "{}" : body);
            String card = req.optString("card", "").trim();
            if (card.isEmpty()) {
                send(out, 200, "application/json", "{\"ok\":false,\"message\":\"请输入卡密\"}", true);
                return;
            }
            String sw;
            try {
                sw = cardSwitch();
            } catch (Exception e) {
                send(out, 200, "application/json",
                    "{\"ok\":false,\"message\":" + JSONObject.quote("卡密通道检测失败: " + e.getMessage()) + "}", true);
                return;
            }
            if (sw == null || !sw.contains("CARD_ON")) {
                send(out, 200, "application/json", "{\"ok\":false,\"message\":\"卡密通道已关闭\"}", true);
                return;
            }
            String mac = deviceId();
            String resp = cardActivate(card, mac);
            if (isTooFrequent(resp)) {
                send(out, 200, "application/json", "{\"ok\":false,\"message\":\"请求过快，请稍后再试\"}", true);
                return;
            }
            if (isOk(resp)) {
                saveLicense(card, mac, resp);
                runRelayCtl();
                JSONObject result = statusJson();
                result.put("ok", true);
                send(out, 200, "application/json", result.toString(), true);
            } else {
                System.out.println("activate failed: " + resp);
                String message = errorMessage(resp);
                send(out, 200, "application/json",
                    "{\"ok\":false,\"message\":" + JSONObject.quote(message) + "}", true);
            }
        } catch (Exception e) {
            try {
                send(out, 200, "application/json",
                    "{\"ok\":false,\"message\":" + JSONObject.quote(String.valueOf(e.getMessage())) + "}", true);
            } catch (Throwable ignored) {}
        }
    }

    private static void handleUnbind(OutputStream out, String body) {
        try {
            JSONObject req = new JSONObject(body == null || body.isEmpty() ? "{}" : body);
            String card = req.optString("card", "").trim();
            String mac = req.optString("mac", "").trim();
            synchronized (LICENSE_LOCK) {
                if (card.isEmpty()) {
                    card = license.optString("card", "");
                }
                if (mac.isEmpty()) {
                    mac = license.optString("mac", "");
                }
            }
            if (mac.isEmpty()) {
                mac = deviceId();
            }
            if (card.isEmpty()) {
                send(out, 200, "application/json", "{\"ok\":false,\"message\":\"未找到卡密\"}", true);
                return;
            }
            String resp = cardUnbind(card, mac);
            if (isTooFrequent(resp)) {
                send(out, 200, "application/json", "{\"ok\":false,\"message\":\"请求过快，请稍后再试\"}", true);
            } else if (isUnbindOk(resp)) {
                clearLicense("解绑成功");
                send(out, 200, "application/json", "{\"ok\":true,\"message\":\"解绑成功\"}", true);
            } else {
                send(out, 200, "application/json",
                    "{\"ok\":false,\"message\":" + JSONObject.quote(errorMessage(resp)) + "}", true);
            }
        } catch (Exception e) {
            try {
                send(out, 200, "application/json",
                    "{\"ok\":false,\"message\":" + JSONObject.quote(String.valueOf(e.getMessage())) + "}", true);
            } catch (Throwable ignored) {}
        }
    }

    private static void runRelayCtl() {
        try {
            File ctl = new File(moduleDir, "relay_ctl.sh");
            if (!ctl.isFile()) return;
            new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        Process p = Runtime.getRuntime().exec(new String[]{"/system/bin/sh", ctl.getAbsolutePath()});
                        p.waitFor();
                    } catch (Throwable ignored) {}
                }
            }, "sfhook-relay-ctl").start();
        } catch (Throwable ignored) {}
    }

    private static void handleConfig(OutputStream out, String body) {
        try {
            JSONObject req = new JSONObject(body == null || body.isEmpty() ? "{}" : body);
            boolean enabled = req.optBoolean("enabled", isEnabled());
            if (enabled && !isLicensed()) {
                send(out, 200, "application/json",
                    "{\"ok\":false,\"message\":\"未激活，请先激活\"}", true);
                return;
            }
            boolean oldEnabled = isEnabled();
            String oldMode = getMode();
            String oldSources = getInjectSources();
            String newMode = req.optString("mode", getMode());
            if (!"hook".equals(newMode) && !"relay".equals(newMode)) newMode = "relay";
            String newSources = req.optString("inject_sources", getInjectSources());
            if (!validSources(newSources)) newSources = "4";
            synchronized (LICENSE_LOCK) {
                config.put("enabled", enabled);
                if (req.has("debug_log")) {
                    config.put("debug_log", req.optBoolean("debug_log", false));
                }
                if (req.has("mode")) {
                    config.put("mode", newMode);
                    config.put("mode_user_set", true);
                }
                if (req.has("inject_sources")) config.put("inject_sources", newSources);
                writeJson(configFile, config);
            }
            applyProps();
            syncLogCapture();
            runRelayCtl();
            if (oldEnabled != isEnabled() || !oldMode.equals(getMode()) || !oldSources.equals(getInjectSources())) {
                forceStopTarget();
            }
            send(out, 200, "application/json", statusJson().toString(), true);
        } catch (Exception e) {
            try {
                send(out, 200, "application/json",
                    "{\"ok\":false,\"message\":" + JSONObject.quote(String.valueOf(e.getMessage())) + "}", true);
            } catch (Throwable ignored) {}
        }
    }

    private static void handleRefresh(OutputStream out) {
        try {
            String card;
            String mac;
            synchronized (LICENSE_LOCK) {
                card = license.optString("card", "");
                mac = license.optString("mac", "");
            }
            if (card.isEmpty()) {
                send(out, 200, "application/json", "{\"ok\":false,\"message\":\"未激活\"}", true);
                return;
            }
            if (mac.isEmpty()) {
                mac = deviceId();
            }
            String resp = cardActivate(card, mac);
            if (isOk(resp)) {
                saveLicense(card, mac, resp);
                send(out, 200, "application/json", statusJson().toString(), true);
            } else {
                send(out, 200, "application/json",
                    "{\"ok\":false,\"message\":" + JSONObject.quote(errorMessage(resp)) + "}", true);
            }
        } catch (Exception e) {
            try {
                send(out, 200, "application/json",
                    "{\"ok\":false,\"message\":" + JSONObject.quote(String.valueOf(e.getMessage())) + "}", true);
            } catch (Throwable ignored) {}
        }
    }

    private static String propValue(String key) {
        try {
            File prop = new File(moduleDir, "module.prop");
            if (!prop.isFile()) return "";
            java.io.BufferedReader br = new java.io.BufferedReader(
                new java.io.InputStreamReader(new FileInputStream(prop), StandardCharsets.UTF_8));
            try {
                String line;
                while ((line = br.readLine()) != null) {
                    if (line.startsWith(key + "=")) {
                        return line.substring(key.length() + 1).trim();
                    }
                }
            } finally {
                br.close();
            }
        } catch (Throwable ignored) {}
        return "";
    }

    private static int moduleVersionCode() {
        try {
            String v = propValue("versionCode");
            return v.isEmpty() ? 0 : Integer.parseInt(v);
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private static boolean updateUrlAllowed(String url) {
        if (url == null) return false;
        if (url.startsWith("https://")) return true;
        if (url.startsWith("http://") || url.startsWith("file://")) {
            synchronized (LICENSE_LOCK) {
                return !config.optString("update_url", "").trim().isEmpty();
            }
        }
        return false;
    }

    private static byte[] httpGetBytes(String urlStr, long maxBytes) throws IOException {
        return httpGetBytes(urlStr, maxBytes, false);
    }

    private static byte[] httpGetBytes(String urlStr, long maxBytes, boolean track) throws IOException {
        String current = urlStr;
        for (int redirects = 0; redirects < 4; redirects++) {
            if (!updateUrlAllowed(current)) {
                throw new IOException("更新地址必须使用 https");
            }
            if (current.startsWith("file://")) {
                File f = new File(current.substring("file://".length()));
                if (!f.isFile() || f.length() > maxBytes) throw new IOException("本地更新文件无效");
                FileInputStream fis = new FileInputStream(f);
                try {
                    ByteArrayOutputStream bos = new ByteArrayOutputStream();
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = fis.read(buf)) > 0) {
                        if (bos.size() + n > maxBytes) throw new IOException("内容超过大小限制");
                        bos.write(buf, 0, n);
                    }
                    return bos.toByteArray();
                } finally {
                    fis.close();
                }
            }
            HttpURLConnection conn = (HttpURLConnection) new URL(current).openConnection();
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(30000);
            conn.setInstanceFollowRedirects(false);
            conn.setRequestProperty("User-Agent", "sfhook-updater/1.0");
            int code = conn.getResponseCode();
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                String loc = conn.getHeaderField("Location");
                conn.disconnect();
                if (loc == null || loc.isEmpty()) throw new IOException("重定向地址为空");
                if (loc.startsWith("/")) {
                    URL base = new URL(current);
                    loc = base.getProtocol() + "://" + base.getHost() + loc;
                }
                current = loc;
                continue;
            }
            if (code != 200) {
                conn.disconnect();
                throw new IOException("HTTP " + code);
            }
            if (track) {
                long cl = conn.getContentLengthLong();
                updateTotal = cl > 0 ? cl : 0;
                updateDone = 0;
                updateStage = "download";
            }
            InputStream in = conn.getInputStream();
            try {
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                long total = 0;
                while ((n = in.read(buf)) > 0) {
                    total += n;
                    if (total > maxBytes) throw new IOException("内容超过大小限制");
                    bos.write(buf, 0, n);
                    if (track) updateDone = total;
                }
                return bos.toByteArray();
            } finally {
                try { in.close(); } catch (Throwable ignored) {}
                conn.disconnect();
            }
        }
        throw new IOException("重定向次数过多");
    }

    private static JSONObject fetchUpdateManifest() throws Exception {
        List<String> urls = new ArrayList<String>();
        synchronized (LICENSE_LOCK) {
            String u = config.optString("update_url", "").trim();
            if (!u.isEmpty()) urls.add(u);
        }
        if (urls.isEmpty()) {
            urls.add(UPDATE_MANIFEST_URL);
            urls.add(UPDATE_MANIFEST_MIRROR_URL);
        }
        Exception last = null;
        for (String url : urls) {
            try {
                byte[] data = httpGetBytes(url, 256L * 1024L);
                return new JSONObject(new String(data, StandardCharsets.UTF_8));
            } catch (Exception e) {
                last = e;
            }
        }
        throw last != null ? last : new IOException("更新清单地址为空");
    }

    private static JSONObject updateCheckJson(JSONObject manifest) throws Exception {
        int current = moduleVersionCode();
        int latest = manifest.optInt("versionCode", 0);
        JSONObject out = new JSONObject();
        out.put("ok", true);
        out.put("current_version", moduleVersion());
        out.put("current_version_code", current);
        out.put("latest_version", manifest.optString("version", ""));
        out.put("latest_version_code", latest);
        out.put("has_update", latest > current);
        out.put("changelog", manifest.optString("changelog", ""));
        out.put("download_url", manifest.optString("zip", ""));
        out.put("sha256", manifest.optString("sha256", ""));
        return out;
    }

    private static final Object SGS_UPDATE_LOCK = new Object();
    private static boolean sgsUpdating = false;
    private static String sgsStage = "";
    private static String sgsMessage = "";
    private static long sgsDone = 0;
    private static long sgsTotal = 0;
    private static JSONObject sgsResult = null;
    private static File sgsCacheFile() { return new File(dataDir, "sgs-update.json"); }

    private static int parseIntSafe(String s, int def) {
        try { return Integer.parseInt(s.trim()); } catch (Throwable ignored) { return def; }
    }

    private static int packageVersionCode(String dump) {
        Matcher m = Pattern.compile("versionCode=(\\d+)").matcher(dump == null ? "" : dump);
        return m.find() ? parseIntSafe(m.group(1), 0) : 0;
    }

    private static String packageVersionName(String dump) {
        Matcher m = Pattern.compile("versionName=([^\\s]+)").matcher(dump == null ? "" : dump);
        return m.find() ? m.group(1) : "";
    }

    private static int activeSgsVersionCode() {
        String out = runCommandCapture(new String[]{"/system/bin/pm", "list", "packages", "--show-versioncode", "com.sgs.next"});
        Matcher m = Pattern.compile("versionCode:(\\d+)").matcher(out);
        if (m.find()) return parseIntSafe(m.group(1), 0);
        String dump = runCommandCapture(new String[]{"/system/bin/dumpsys", "package", "com.sgs.next"});
        return packageVersionCode(dump);
    }

    private static JSONObject parseLastSgsUpdate(String logs) {
        String marker = "version check response=";
        int idx = logs.lastIndexOf(marker);
        if (idx < 0) return null;
        int start = idx + marker.length();
        int end = logs.indexOf('\n', start);
        if (end < 0) end = logs.length();
        String line = logs.substring(start, end).trim();
        if (line.endsWith("\r")) line = line.substring(0, line.length() - 1);
        while (line.endsWith("]")) line = line.substring(0, line.length() - 1).trim();
        try {
            JSONObject root = new JSONObject(line);
            JSONObject obj = root.optJSONObject("object");
            return obj != null ? obj : root;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean isAllowedSgsUrl(String url) {
        try {
            java.net.URI u = new java.net.URI(url);
            if (!"https".equalsIgnoreCase(u.getScheme())) return false;
            if (u.getUserInfo() != null) return false;
            String host = u.getHost();
            if (host == null) return false;
            host = host.toLowerCase(Locale.US);
            return host.equals("gsp-prod-1252000277.file.myqcloud.com")
                || host.endsWith(".myqcloud.com")
                || host.endsWith(".sf-express.com");
        } catch (Throwable ignored) { return false; }
    }

    private static boolean validSgsInfo(JSONObject info) {
        if (info == null) return false;
        if (!"com.sgs.next".equals(info.optString("packageName", ""))) return false;
        int code = parseIntSafe(info.optString("versionCode", "0"), 0);
        if (code <= 0) return false;
        String url = info.optString("package64Url", info.optString("packageUrl", ""));
        if (!isAllowedSgsUrl(url)) return false;
        String md5 = info.optString("package64Md5", info.optString("md5", ""));
        if (!md5.matches("(?i)[0-9a-f]{32}")) return false;
        return true;
    }

    private static File sgsRebootPendingFile() {
        return new File(dataDir, "sgs-reboot-pending.json");
    }

    private static String currentBootId() {
        String id = readFileText(new File("/proc/sys/kernel/random/boot_id")).trim();
        return id;
    }

    private static JSONObject readSgsRebootPending() {
        File f = sgsRebootPendingFile();
        if (!f.isFile() || f.length() <= 0 || f.length() > 8192) return null;
        JSONObject o = readJson(f.getAbsolutePath());
        if (o == null) return null;
        String boot = o.optString("bootId", "");
        if (boot.isEmpty() || !boot.equals(currentBootId())) {
            try { f.delete(); } catch (Throwable ignored) {}
            return null;
        }
        return o;
    }

    private static void writeSgsRebootPending(int code, String name) {
        try {
            JSONObject o = new JSONObject();
            o.put("versionCode", code);
            o.put("versionName", name);
            o.put("bootId", currentBootId());
            writeJson(sgsRebootPendingFile().getAbsolutePath(), o);
        } catch (Throwable ignored) {}
    }

    private static JSONObject readSgsCachedInfo() {
        File appCache = new File("/data/user/0/com.sgs.next/files/sgs-update.json");
        if (appCache.isFile() && appCache.length() > 0 && appCache.length() <= 512 * 1024) {
            try {
                FileInputStream in = new FileInputStream(appCache);
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                try {
                    byte[] buf = new byte[4096];
                    int n;
                    while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
                } finally {
                    in.close();
                }
                JSONObject info = parseLastSgsUpdate(new String(bos.toByteArray(), StandardCharsets.UTF_8));
                if (validSgsInfo(info)) return info;
            } catch (Throwable ignored) {}
        }
        File f = sgsCacheFile();
        if (f.isFile() && f.length() > 0 && f.length() <= 512 * 1024) {
            try {
                FileInputStream in = new FileInputStream(f);
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                try {
                    byte[] buf = new byte[4096];
                    int n;
                    while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
                } finally {
                    in.close();
                }
                JSONObject info = parseLastSgsUpdate(new String(bos.toByteArray(), StandardCharsets.UTF_8));
                if (validSgsInfo(info)) return info;
            } catch (Throwable ignored) {}
        }
        try {
            String logs = runCommandCapture(new String[]{"/system/bin/logcat", "-d", "-s", "Tag.AppUpdater"});
            JSONObject info = parseLastSgsUpdate(logs);
            return validSgsInfo(info) ? info : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void downloadSgsFileWithMd5(String urlStr, File dest, long maxBytes, String[] outMd5) throws Exception {
        HttpURLConnection conn = null;
        InputStream in = null;
        FileOutputStream fos = null;
        try {
            String curUrl = urlStr;
            for (int redirects = 0; redirects <= 2; redirects++) {
                if (!isAllowedSgsUrl(curUrl)) throw new IOException("URL 不允许: " + curUrl);
                URL url = new URL(curUrl);
                conn = (HttpURLConnection) url.openConnection();
                conn.setConnectTimeout(20000);
                conn.setReadTimeout(120000);
                conn.setInstanceFollowRedirects(false);
                int code = conn.getResponseCode();
                if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                    String loc = conn.getHeaderField("Location");
                    try { if (conn != null) conn.disconnect(); } catch (Throwable ignored) {}
                    conn = null;
                    if (loc == null || loc.isEmpty()) throw new IOException("重定向缺少 Location");
                    if (loc.startsWith("/")) {
                        URL base = new URL(curUrl);
                        curUrl = base.getProtocol() + "://" + base.getHost() + loc;
                    } else {
                        curUrl = loc;
                    }
                    continue;
                }
                if (code < 200 || code >= 300) throw new IOException("HTTP " + code);
                break;
            }
            if (conn == null) throw new IOException("重定向过多");
            long len = conn.getContentLengthLong();
            synchronized (SGS_UPDATE_LOCK) { sgsTotal = len > 0 ? len : 0; sgsDone = 0; }
            in = conn.getInputStream();
            fos = new FileOutputStream(dest);
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] buf = new byte[65536];
            long total = 0;
            int n;
            while ((n = in.read(buf)) > 0) {
                total += n;
                if (total > maxBytes) throw new IOException("APK 超过大小限制");
                fos.write(buf, 0, n);
                md.update(buf, 0, n);
                synchronized (SGS_UPDATE_LOCK) { sgsDone = total; }
            }
            fos.flush();
            byte[] d = md.digest();
            StringBuilder sb = new StringBuilder();
            for (byte b : d) sb.append(String.format(Locale.US, "%02x", b & 0xff));
            outMd5[0] = sb.toString();
        } finally {
            try { if (fos != null) fos.close(); } catch (Throwable ignored) {}
            try { if (in != null) in.close(); } catch (Throwable ignored) {}
            try { if (conn != null) conn.disconnect(); } catch (Throwable ignored) {}
        }
    }

    private static JSONObject sgsStatusJson() throws Exception {
        String dump = runCommandCapture(new String[]{"/system/bin/dumpsys", "package", "com.sgs.next"});
        int curCode = packageVersionCode(dump);
        String curName = packageVersionName(dump);
        JSONObject info = readSgsCachedInfo();
        JSONObject o = new JSONObject();
        o.put("ok", true);
        o.put("current_version", curName);
        o.put("current_version_code", curCode);
        File cf = sgsCacheFile();
        o.put("has_cache", info != null);
        o.put("cached_at", cf.isFile() ? cf.lastModified() : 0L);
        JSONObject pending = readSgsRebootPending();
        o.put("reboot_required", pending != null);
        if (pending != null) {
            o.put("reboot_version", pending.optString("versionName", ""));
            o.put("reboot_version_code", pending.optInt("versionCode", 0));
        }
        if (info != null) {
            int latestCode = parseIntSafe(info.optString("versionCode", "0"), 0);
            o.put("latest_version", info.optString("versionName", ""));
            o.put("latest_version_code", latestCode);
            o.put("release_desc", info.optString("releaseDesc", ""));
            o.put("has_update", latestCode > curCode);
        } else {
            o.put("has_update", false);
        }
        return o;
    }

    private static void handleSgsStatus(OutputStream out) {
        try {
            send(out, 200, "application/json", sgsStatusJson().toString(), true);
        } catch (Throwable e) {
            try {
                send(out, 200, "application/json",
                    "{\"ok\":false,\"message\":" + JSONObject.quote("读取小哥更新信息失败: " + e.getMessage()) + "}", true);
            } catch (Throwable ignored) {}
        }
    }

    private static void handleSgsProgress(OutputStream out) {
        try {
            JSONObject o = new JSONObject();
            o.put("ok", true);
            String stage;
            String message;
            boolean active;
            long done;
            long total;
            JSONObject result;
            synchronized (SGS_UPDATE_LOCK) {
                stage = sgsStage;
                message = sgsMessage;
                active = sgsUpdating;
                done = sgsDone;
                total = sgsTotal;
                result = sgsResult;
            }
            long pct = 0;
            if ("download".equals(stage)) {
                if (total > 0) pct = Math.min(80L, done * 80L / total);
            } else if ("verify".equals(stage)) {
                pct = 85;
            } else if ("install".equals(stage)) {
                pct = 92;
            } else if ("priv".equals(stage)) {
                pct = 96;
            } else if ("done".equals(stage)) {
                pct = 100;
            }
            o.put("active", active);
            o.put("stage", stage == null ? "" : stage);
            o.put("message", message == null ? "" : message);
            o.put("percent", pct);
            o.put("downloaded", done);
            o.put("total", total);
            if (result != null) o.put("result", result);
            send(out, 200, "application/json", o.toString(), true);
        } catch (Throwable e) {
            try {
                send(out, 200, "application/json",
                    "{\"ok\":false,\"message\":" + JSONObject.quote(String.valueOf(e)) + "}", true);
            } catch (Throwable ignored) {}
        }
    }

    private static String readFileText(File f) {
        if (!f.isFile() || f.length() <= 0 || f.length() > 512 * 1024) return "";
        try {
            FileInputStream in = new FileInputStream(f);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            try {
                byte[] buf = new byte[4096];
                int n;
                while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            } finally { in.close(); }
            return new String(bos.toByteArray(), StandardCharsets.UTF_8);
        } catch (Throwable ignored) { return ""; }
    }

    private static void copyFileRaw(File src, File dst) throws Exception {
        FileInputStream in = new FileInputStream(src);
        FileOutputStream out = new FileOutputStream(dst);
        try {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            out.flush();
            try { out.getFD().sync(); } catch (Throwable ignored) {}
        } finally {
            try { in.close(); } catch (Throwable ignored) {}
            try { out.close(); } catch (Throwable ignored) {}
        }
    }

    private static File backupDir() {
        File d = new File("/data/adb/modules/sfhook_zygisk/backup");
        try { d.mkdirs(); } catch (Throwable ignored) {}
        return d;
    }

    private static File backupFileFor(File f) {
        return new File(backupDir(), f.getName() + ".bak");
    }

    private static void backupFile(File f) throws Exception {
        if (!f.isFile() || f.length() <= 0) return;
        File bak = backupFileFor(f);
        File tmp = new File(bak.getAbsolutePath() + ".tmp");
        copyFileRaw(f, tmp);
        if (tmp.length() != f.length() || tmp.length() <= 0) {
            try { tmp.delete(); } catch (Throwable ignored) {}
            throw new Exception("备份文件大小校验失败: " + f.getName());
        }
        runCommandCapture(new String[]{"/system/bin/chmod", "644", tmp.getAbsolutePath()});
        runCommandCapture(new String[]{"/system/bin/mv", "-f", tmp.getAbsolutePath(), bak.getAbsolutePath()});
        if (!bak.isFile() || bak.length() != f.length()) throw new Exception("备份原子替换失败: " + f.getName());
    }

    private static void restoreBackup(File f) throws Exception {
        File bak = backupFileFor(f);
        if (!bak.isFile() || bak.length() <= 0) return;
        if (f.getName().endsWith(".xml")) {
            validateXml(readFileText(bak), "permissions", null);
        }
        File tmp = new File(f.getAbsolutePath() + ".restore");
        copyFileRaw(bak, tmp);
        if (tmp.length() != bak.length() || tmp.length() <= 0) {
            try { tmp.delete(); } catch (Throwable ignored) {}
            throw new Exception("恢复文件大小校验失败: " + f.getName());
        }
        runCommandCapture(new String[]{"/system/bin/chmod", "644", tmp.getAbsolutePath()});
        runCommandCapture(new String[]{"/system/bin/mv", "-f", tmp.getAbsolutePath(), f.getAbsolutePath()});
    }

    private static void writeXmlAtomic(File target, String content) throws Exception {
        if (!content.contains("com.sgs.next") || !content.trim().endsWith(">")) {
            throw new Exception("XML 内容校验失败: " + target.getName());
        }
        File tmp = new File(target.getAbsolutePath() + ".new");
        FileOutputStream fos = new FileOutputStream(tmp);
        try {
            fos.write(content.getBytes(StandardCharsets.UTF_8));
            fos.flush();
            try { fos.getFD().sync(); } catch (Throwable ignored) {}
        } finally { fos.close(); }
        runCommandCapture(new String[]{"/system/bin/chmod", "644", tmp.getAbsolutePath()});
        runCommandCapture(new String[]{"/system/bin/mv", "-f", tmp.getAbsolutePath(), target.getAbsolutePath()});
    }

    private static final class SgsApkInfo {
        String packageName = "";
        int versionCode = 0;
        int versionCodeMajor = 0;
        ArrayList<String> permissions = new ArrayList<String>();
    }

    private static int axmU16(byte[] d, int o) {
        return (d[o] & 0xff) | ((d[o + 1] & 0xff) << 8);
    }

    private static int axmU32(byte[] d, int o) {
        return (d[o] & 0xff) | ((d[o + 1] & 0xff) << 8)
            | ((d[o + 2] & 0xff) << 16) | ((d[o + 3] & 0xff) << 24);
    }

    private static String[] axmParseStringPool(byte[] d, int off) {
        int count = axmU32(d, off + 8);
        if (count < 0 || count > 200000) return new String[0];
        if (off + 28 + count * 4 > d.length) return new String[0];
        int flags = axmU32(d, off + 16);
        int stringsStart = off + axmU32(d, off + 20);
        String[] out = new String[count];
        boolean utf8 = (flags & 0x100) != 0;
        for (int i = 0; i < count; i++) {
            int so = off + 28 + i * 4;
            if (so + 4 > d.length) break;
            int p = stringsStart + axmU32(d, so);
            try {
                int len;
                if (utf8) {
                    int b = d[p++] & 0xff;
                    if ((b & 0x80) != 0) {
                        len = ((b & 0x7f) << 8) | (d[p++] & 0xff);
                    }
                    int b2 = d[p++] & 0xff;
                    if ((b2 & 0x80) != 0) {
                        len = ((b2 & 0x7f) << 8) | (d[p++] & 0xff);
                    } else len = b2;
                    out[i] = new String(d, p, len, StandardCharsets.UTF_8);
                } else {
                    int u = axmU16(d, p); p += 2;
                    if ((u & 0x8000) != 0) {
                        len = ((u & 0x7fff) << 16) | axmU16(d, p); p += 2;
                    } else len = u;
                    out[i] = new String(d, p, len * 2, StandardCharsets.UTF_16LE);
                }
            } catch (Throwable ignored) { out[i] = ""; }
        }
        return out;
    }

    private static SgsApkInfo parseSgsApkManifest(File apk) throws Exception {
        ZipFile zf = new ZipFile(apk);
        byte[] d;
        try {
            ZipEntry e = zf.getEntry("AndroidManifest.xml");
            if (e == null) throw new Exception("APK 缺少 AndroidManifest.xml");
            InputStream in = zf.getInputStream(e);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            try {
                byte[] buf = new byte[8192];
                int n;
                long total = 0;
                while ((n = in.read(buf)) > 0) {
                    total += n;
                    if (total > 16L * 1024L * 1024L) throw new Exception("AndroidManifest 过大");
                    bos.write(buf, 0, n);
                }
            } finally { in.close(); }
            d = bos.toByteArray();
        } finally { zf.close(); }
        if (d.length < 8 || axmU16(d, 0) != 0x0003) throw new Exception("AndroidManifest 不是二进制 XML");
        SgsApkInfo info = new SgsApkInfo();
        String[] strings = new String[0];
        int off = 8;
        while (off + 8 <= d.length) {
            int type = axmU16(d, off);
            int hdr = axmU16(d, off + 2);
            int size = axmU32(d, off + 4);
            if (size < 8 || off + size > d.length) break;
            if (type == 0x0001) {
                strings = axmParseStringPool(d, off);
            } else if (type == 0x0102) {
                int nameIdx = axmU32(d, off + 20);
                String elem = nameIdx < strings.length ? strings[nameIdx] : "";
                int attrStart = axmU16(d, off + 24);
                int attrSize = axmU16(d, off + 26);
                int attrCount = axmU16(d, off + 28);
                if (attrCount > 4096 || attrSize < 20) { off += size; continue; }
                int base = off + 16 + attrStart;
                for (int i = 0; i < attrCount; i++) {
                    int a = base + i * attrSize;
                    if (a + 20 > off + size) break;
                    int nameString = axmU32(d, a + 4);
                    int raw = axmU32(d, a + 8);
                    int dataType = d[a + 15] & 0xff;
                    int data = axmU32(d, a + 16);
                    String aname = nameString < strings.length ? strings[nameString] : "";
                    String val = null;
                    if (raw >= 0 && raw < strings.length) val = strings[raw];
                    else if (dataType == 0x03 && data >= 0 && data < strings.length) val = strings[data];
                    if ("manifest".equals(elem)) {
                        if ("package".equals(aname) && val != null) info.packageName = val;
                        else if ("versionCode".equals(aname) && (dataType == 0x10 || dataType == 0x11)) info.versionCode = data;
                        else if ("versionCodeMajor".equals(aname) && (dataType == 0x10 || dataType == 0x11)) info.versionCodeMajor = data;
                    } else if ("uses-permission".equals(elem) || "uses-permission-sdk-23".equals(elem)) {
                        if ("name".equals(aname) && val != null && val.matches("[A-Za-z0-9_.]+")
                                && !info.permissions.contains(val)) {
                            info.permissions.add(val);
                        }
                    }
                }
            }
            off += size;
        }
        return info;
    }

    private static void validateXml(String xml, String expectedRoot, ArrayList<String> requiredPerms) throws Exception {
        XmlPullParser p = android.util.Xml.newPullParser();
        p.setInput(new StringReader(xml));
        int ev = p.getEventType();
        boolean sawRoot = false;
        boolean sawPriv = false;
        int permCount = 0;
        ArrayList<String> gotPerms = new ArrayList<String>();
        while (ev != XmlPullParser.END_DOCUMENT) {
            if (ev == XmlPullParser.START_TAG) {
                String name = p.getName();
                if (!sawRoot) {
                    if (!expectedRoot.equals(name)) throw new Exception("XML 根节点错误: " + name);
                    sawRoot = true;
                }
                if ("privapp-permissions".equals(name)) {
                    String pkg = p.getAttributeValue(null, "package");
                    if (!"com.sgs.next".equals(pkg)) throw new Exception("XML package 不匹配");
                    sawPriv = true;
                } else if ("permission".equals(name)) {
                    String pn = p.getAttributeValue(null, "name");
                    if (pn == null || !pn.matches("[A-Za-z0-9_.]+")) throw new Exception("XML 权限名非法");
                    permCount++;
                    if (!gotPerms.contains(pn)) gotPerms.add(pn);
                }
            }
            ev = p.next();
        }
        if (!sawRoot || !sawPriv || permCount == 0) throw new Exception("XML 结构校验失败");
        if (requiredPerms != null) {
            for (String rp : requiredPerms) {
                if (!gotPerms.contains(rp)) throw new Exception("XML 权限覆盖校验失败: " + rp);
            }
        }
    }

    private static void writeTextFile(File f, String text) throws Exception {
        FileOutputStream fos = new FileOutputStream(f);
        try {
            fos.write(text.getBytes(StandardCharsets.UTF_8));
            fos.flush();
            try { fos.getFD().sync(); } catch (Throwable ignored) {}
        } finally { fos.close(); }
    }

    private static void prepareSgsPrivFromApk(File apk, int expectedCode) throws Exception {
        SgsApkInfo apkInfo = parseSgsApkManifest(apk);
        if (apkInfo.versionCodeMajor != 0) throw new Exception("暂不支持 versionCodeMajor 非 0 的小哥 APK");
        if (!"com.sgs.next".equals(apkInfo.packageName) || apkInfo.versionCode != expectedCode
                || apkInfo.permissions.isEmpty()) {
            throw new Exception("APK 包名/版本/权限校验失败: " + apkInfo.packageName + "/" + apkInfo.versionCode);
        }
        File moduleDir = new File("/data/adb/modules/sfhook_zygisk");
        File dest = new File(moduleDir, "system/priv-app/SgsNext/SgsNext.apk");
        File base = new File(moduleDir, "system/etc/permissions/privapp-permissions-com.sgs.next.xml");
        File parent = dest.getParentFile();
        if (parent != null) parent.mkdirs();
        backupFile(dest);
        backupFile(base);
        File marker = new File(moduleDir, "update_in_progress");
        try {
            writeTextFile(marker, "preparing\n");
            String oldXml = readFileText(base);
            ArrayList<String> perms = new ArrayList<String>();
            Matcher m = Pattern.compile("<permission\\s+name=\"([^\"]+)\"").matcher(oldXml);
            while (m.find()) {
                String perm = m.group(1);
                if (perm.matches("[A-Za-z0-9_.]+") && !perms.contains(perm)) perms.add(perm);
            }
            for (String perm : apkInfo.permissions) {
                if (!perms.contains(perm)) perms.add(perm);
            }
            for (String perm : apkInfo.permissions) {
                if (!perms.contains(perm)) throw new Exception("权限覆盖校验失败: " + perm);
            }
            Collections.sort(perms);
            StringBuilder sb = new StringBuilder();
            sb.append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<permissions>\n    <privapp-permissions package=\"com.sgs.next\">\n");
            for (String perm : perms) sb.append("        <permission name=\"").append(perm).append("\" />\n");
            sb.append("    </privapp-permissions>\n</permissions>\n");
            validateXml(sb.toString(), "permissions", apkInfo.permissions);
            writeXmlAtomic(base, sb.toString());
            File tmpApk = new File(parent, "SgsNext.apk.new");
            copyFileRaw(apk, tmpApk);
            if (tmpApk.length() < 1024 * 1024 || tmpApk.length() != apk.length()) {
                throw new Exception("复制系统化 APK 大小校验失败");
            }
            runCommandCapture(new String[]{"/system/bin/chmod", "644", tmpApk.getAbsolutePath()});
            runCommandCapture(new String[]{"/system/bin/mv", "-f", tmpApk.getAbsolutePath(), dest.getAbsolutePath()});
            writeTextFile(marker, "prepared\n");
        } catch (Throwable e) {
            boolean restoreOk = true;
            try { restoreBackup(dest); } catch (Throwable ignored) { restoreOk = false; }
            try { restoreBackup(base); } catch (Throwable ignored) { restoreOk = false; }
            if (!restoreOk) {
                try { new File(moduleDir, "disable").createNewFile(); } catch (Throwable ignored) {}
            } else {
                try { marker.delete(); } catch (Throwable ignored) {}
            }
            throw new Exception("准备系统化失败，已恢复备份" + (restoreOk ? "" : "失败，已禁用模块") + ": " + e.getMessage());
        }
    }

    private static void runSgsUpdateAsync(final JSONObject info, final int latestCode, final String latestName,
                                          final String releaseDesc, final int oldCode) {
        final File dir = new File(dataDir, "sgs-update");
        final File apk = new File(dir, "sgs-next-" + latestCode + ".apk");
        final File moduleDir = new File("/data/adb/modules/sfhook_zygisk");
        final File marker = new File(moduleDir, "update_in_progress");
        boolean prepared = false;
        boolean installed = false;
        try {
            String url = info.optString("package64Url", "");
            if (url.isEmpty()) url = info.optString("packageUrl", "");
            String expectedMd5 = info.optString("package64Md5", "");
            if (expectedMd5.isEmpty()) expectedMd5 = info.optString("md5", "");
            dir.mkdirs();
            synchronized (SGS_UPDATE_LOCK) {
                sgsStage = "download"; sgsMessage = "正在下载小哥APP..."; sgsDone = 0; sgsTotal = 0; sgsResult = null;
            }
            String[] gotMd5 = new String[]{""};
            File part = new File(apk.getAbsolutePath() + ".part");
            try { part.delete(); } catch (Throwable ignored) {}
            downloadSgsFileWithMd5(url, part, 300L * 1024L * 1024L, gotMd5);
            synchronized (SGS_UPDATE_LOCK) {
                sgsStage = "verify"; sgsMessage = "正在校验安装包...";
                sgsDone = part.length(); sgsTotal = part.length();
            }
            if (!expectedMd5.equalsIgnoreCase(gotMd5[0])) {
                try { part.delete(); } catch (Throwable ignored) {}
                throw new Exception("小哥 APK MD5 校验失败");
            }
            if (apk.exists()) apk.delete();
            if (!part.renameTo(apk)) throw new Exception("APK 临时文件移动失败");
            synchronized (SGS_UPDATE_LOCK) {
                sgsStage = "priv"; sgsMessage = "正在准备系统化与权限白名单...";
            }
            prepareSgsPrivFromApk(apk, latestCode);
            prepared = true;
            synchronized (SGS_UPDATE_LOCK) {
                sgsStage = "install"; sgsMessage = "正在安装小哥APP...";
            }
            File installTmp = new File("/data/local/tmp", "sf-sgs-update-" + latestCode + ".apk");
            String installOut;
            try {
                try { installTmp.delete(); } catch (Throwable ignored) {}
                copyFileRaw(apk, installTmp);
                runCommandCapture(new String[]{"/system/bin/chmod", "644", installTmp.getAbsolutePath()});
                installOut = runCommandCapture(new String[]{"/system/bin/pm", "install", "-r", installTmp.getAbsolutePath()});
                installed = installOut.contains("Success") || installOut.startsWith("exit=0");
            } finally {
                try { installTmp.delete(); } catch (Throwable ignored) {}
            }
            String newName = "";
            int newCode = 0;
            if (installed) {
                runCommandCapture(new String[]{"/system/bin/am", "force-stop", "com.sgs.next"});
                newCode = activeSgsVersionCode();
                String newDump = runCommandCapture(new String[]{"/system/bin/dumpsys", "package", "com.sgs.next"});
                newName = packageVersionName(newDump);
                installed = newCode >= latestCode;
            }
            if (!installed) throw new Exception("小哥 APK 安装或版本校验失败");
            try { marker.delete(); } catch (Throwable ignored) {}
            writeSgsRebootPending(newCode, newName);
            JSONObject result = new JSONObject();
            result.put("ok", true);
            result.put("reboot_required", true);
            result.put("has_update", true);
            result.put("latest_version", latestName);
            result.put("latest_version_code", latestCode);
            result.put("release_desc", releaseDesc);
            result.put("installed_version", newName);
            result.put("installed_version_code", newCode);
            result.put("priv_refreshed", true);
            result.put("output", installOut);
            synchronized (SGS_UPDATE_LOCK) {
                sgsResult = result;
                sgsStage = "done";
                sgsMessage = "小哥APP已更新到 " + newName + "，系统化已重做";
                sgsCacheFile().delete();
                try { new File("/data/user/0/com.sgs.next/files/sgs-update.json").delete(); } catch (Throwable ignored) {}
                sgsUpdating = false;
            }
        } catch (Throwable e) {
            boolean markerExists = marker.isFile();
            boolean transactionStarted = prepared || markerExists;
            if (transactionStarted) {
                try { writeTextFile(marker, "rolling_back\n"); } catch (Throwable ignored) {}
            }
            boolean restoreOk = true;
            if (transactionStarted) {
                try { restoreBackup(new File(moduleDir, "system/priv-app/SgsNext/SgsNext.apk")); } catch (Throwable ignored) { restoreOk = false; }
                try { restoreBackup(new File(moduleDir, "system/etc/permissions/privapp-permissions-com.sgs.next.xml")); } catch (Throwable ignored) { restoreOk = false; }
            }
            boolean rollbackOk = true;
            String rollbackOut = "";
            int rollbackCode = 0;
            int activeCode = activeSgsVersionCode();
            if (activeCode != oldCode) {
                rollbackOut = runCommandCapture(new String[]{"/system/bin/pm", "uninstall-system-updates", "com.sgs.next"});
                rollbackCode = activeSgsVersionCode();
                rollbackOk = rollbackCode == oldCode && rollbackCode > 0
                    && (rollbackOut.contains("Success") || rollbackOut.startsWith("exit=0"));
            } else {
                rollbackCode = activeCode;
            }
            boolean disabled = false;
            boolean needDisable = !restoreOk || (activeCode != oldCode && !rollbackOk);
            if (needDisable) {
                try {
                    File df = new File(moduleDir, "disable");
                    df.createNewFile();
                    disabled = df.isFile();
                } catch (Throwable ignored) {
                    disabled = false;
                }
            }
            if (!needDisable || disabled) {
                try { marker.delete(); } catch (Throwable ignored) {}
            }
            JSONObject result = new JSONObject();
            try {
                result.put("ok", false);
                result.put("has_update", true);
                result.put("latest_version", latestName);
                result.put("latest_version_code", latestCode);
                result.put("release_desc", releaseDesc);
                result.put("priv_refreshed", restoreOk);
                result.put("rollback_version_code", rollbackCode);
                result.put("rollback_ok", rollbackOk);
                result.put("module_disabled_for_safety", disabled);
                result.put("rollback_output", rollbackOut);
                result.put("message", "更新失败: " + e.getMessage() + (disabled ? "，已禁用模块防止重启崩溃" : ""));
            } catch (Throwable ignored) {}
            synchronized (SGS_UPDATE_LOCK) {
                sgsResult = result;
                sgsStage = "error";
                sgsMessage = "更新失败: " + e.getMessage() + (disabled ? "，已禁用模块防止重启崩溃" : "");
                sgsUpdating = false;
            }
        } finally {
            try { apk.delete(); } catch (Throwable ignored) {}
        }
    }

    private static void handleSgsUpdate(OutputStream out) {
        synchronized (SGS_UPDATE_LOCK) {
            if (sgsUpdating) {
                try {
                    send(out, 200, "application/json",
                        "{\"ok\":false,\"message\":\"小哥更新正在进行中\"}", true);
                } catch (Throwable ignored) {}
                return;
            }
        }
        try {
            if (readSgsRebootPending() != null) {
                send(out, 200, "application/json",
                    "{\"ok\":false,\"message\":\"已有小哥更新待重启，请先重启设备\"}", true);
                return;
            }
            JSONObject info = readSgsCachedInfo();
            if (info == null) {
                send(out, 200, "application/json",
                    "{\"ok\":false,\"message\":\"暂无小哥更新缓存，请先打开一次小哥\"}", true);
                return;
            }
            String dump = runCommandCapture(new String[]{"/system/bin/dumpsys", "package", "com.sgs.next"});
            int curCode = packageVersionCode(dump);
            if (curCode <= 0) {
                send(out, 200, "application/json",
                    "{\"ok\":false,\"message\":\"未检测到已安装的小哥APP，无法在线更新\"}", true);
                return;
            }
            int latestCode = parseIntSafe(info.optString("versionCode", "0"), 0);
            String latestName = info.optString("versionName", "");
            String releaseDesc = info.optString("releaseDesc", "");
            if (latestCode <= curCode) {
                send(out, 200, "application/json",
                    "{\"ok\":false,\"message\":\"小哥APP已是最新版本\"}", true);
                return;
            }
            String url = info.optString("package64Url", "");
            if (url.isEmpty()) url = info.optString("packageUrl", "");
            String expectedMd5 = info.optString("package64Md5", "");
            if (expectedMd5.isEmpty()) expectedMd5 = info.optString("md5", "");
            if (url.isEmpty() || expectedMd5.isEmpty()) {
                send(out, 200, "application/json",
                    "{\"ok\":false,\"message\":\"小哥更新缓存缺少 APK 地址或 MD5\"}", true);
                return;
            }
            synchronized (SGS_UPDATE_LOCK) {
                if (sgsUpdating) {
                    send(out, 200, "application/json",
                        "{\"ok\":false,\"message\":\"小哥更新正在进行中\"}", true);
                    return;
                }
                sgsUpdating = true;
                sgsStage = "download";
                sgsMessage = "准备下载小哥APP...";
                sgsDone = 0;
                sgsTotal = 0;
                sgsResult = null;
            }
            final JSONObject finfo = info;
            final int flatest = latestCode;
            final String fname = latestName;
            final String fdesc = releaseDesc;
            final int fold = curCode;
            Thread t = new Thread(new Runnable() {
                public void run() {
                    runSgsUpdateAsync(finfo, flatest, fname, fdesc, fold);
                }
            }, "sf-sgs-update");
            t.setDaemon(true);
            t.start();
            JSONObject o = new JSONObject();
            o.put("ok", true);
            o.put("started", true);
            o.put("latest_version", latestName);
            o.put("latest_version_code", latestCode);
            send(out, 200, "application/json", o.toString(), true);
        } catch (Throwable e) {
            synchronized (SGS_UPDATE_LOCK) { sgsUpdating = false; }
            try {
                send(out, 200, "application/json",
                    "{\"ok\":false,\"message\":" + JSONObject.quote("小哥更新失败: " + e.getMessage()) + "}", true);
            } catch (Throwable ignored) {}
        }
    }

    private static void handleUpdateProgress(OutputStream out) {
        try {
            JSONObject o = new JSONObject();
            o.put("ok", true);
            o.put("active", updating);
            o.put("stage", updateStage == null ? "" : updateStage);
            long pct = 0;
            if ("download".equals(updateStage)) {
                if (updateTotal > 0) pct = Math.min(80L, updateDone * 80L / updateTotal);
            } else if ("verify".equals(updateStage)) {
                pct = 85;
            } else if ("install".equals(updateStage)) {
                pct = 92;
            } else if ("done".equals(updateStage)) {
                pct = 100;
            }
            o.put("percent", pct);
            o.put("downloaded", updateDone);
            o.put("total", updateTotal);
            send(out, 200, "application/json", o.toString(), true);
        } catch (Throwable e) {
            try {
                send(out, 200, "application/json",
                    "{\"ok\":false,\"message\":" + JSONObject.quote(String.valueOf(e)) + "}", true);
            } catch (Throwable ignored) {}
        }
    }

    private static void handleUpdateCheck(OutputStream out) {
        try {
            JSONObject manifest = fetchUpdateManifest();
            send(out, 200, "application/json", updateCheckJson(manifest).toString(), true);
        } catch (Throwable e) {
            try {
                send(out, 200, "application/json",
                    "{\"ok\":false,\"message\":" + JSONObject.quote("检查更新失败: " + e.getMessage()) + "}", true);
            } catch (Throwable ignored) {}
        }
    }

    private static String sha256Hex(byte[] data) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] d = md.digest(data);
        StringBuilder sb = new StringBuilder();
        for (byte b : d) sb.append(String.format(Locale.US, "%02x", b & 0xff));
        return sb.toString();
    }

    private static String[] validateZipManifest(File zip) throws Exception {
        ZipFile zf = new ZipFile(zip);
        try {
            ZipEntry entry = zf.getEntry("module.prop");
            if (entry == null) throw new Exception("更新包缺少 module.prop");
            InputStream in = zf.getInputStream(entry);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            try {
                byte[] buf = new byte[4096];
                int n;
                while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            } finally {
                in.close();
            }
            String id = "";
            String version = "";
            int code = 0;
            String text = new String(bos.toByteArray(), StandardCharsets.UTF_8);
            for (String line : text.split("\\r?\\n")) {
                if (line.startsWith("id=")) id = line.substring(3).trim();
                else if (line.startsWith("version=")) version = line.substring(8).trim();
                else if (line.startsWith("versionCode=")) {
                    try { code = Integer.parseInt(line.substring(12).trim()); } catch (Throwable ignored) {}
                }
            }
            return new String[]{id, version, String.valueOf(code)};
        } finally {
            zf.close();
        }
    }

    private static String[] rootEnvCandidates() {
        return new String[]{
            "/data/adb/ksu/bin/ksud", "/data/adb/ksud",
            "/data/adb/ap/bin/apd", "/data/adb/apd"
        };
    }

    private static String rootEnvName() {
        if (new File("/data/adb/ksu").exists() || new File("/data/adb/ksud").exists()) return "kernelsu";
        if (new File("/data/adb/ap").exists() || new File("/data/adb/apd").exists()) return "apatch";
        if (new File("/data/adb/magisk").exists()) return "magisk";
        return "unknown";
    }

    private static String findBinary(String[] candidates) {
        for (String c : candidates) {
            File f = new File(c);
            if (f.isFile() && f.canExecute()) return c;
        }
        return null;
    }

    private static String[] installCommand(String env, File zip) {
        String p = zip.getAbsolutePath();
        if ("kernelsu".equals(env)) {
            String bin = findBinary(new String[]{"/data/adb/ksu/bin/ksud", "/data/adb/ksud"});
            if (bin != null) return new String[]{bin, "module", "install", p};
        } else if ("apatch".equals(env)) {
            String bin = findBinary(new String[]{"/data/adb/ap/bin/apd", "/data/adb/apd"});
            if (bin != null) return new String[]{bin, "module", "install", p};
        } else if ("magisk".equals(env)) {
            String bin = findBinary(new String[]{
                "/data/adb/magisk/magisk64", "/data/adb/magisk/magisk", "/system/bin/magisk"
            });
            if (bin != null) return new String[]{bin, "--install-module", p};
        }
        return null;
    }

    private static String runCommandCapture(String[] cmd) {
        StringBuilder sb = new StringBuilder();
        Process proc = null;
        try {
            proc = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            InputStream in = proc.getInputStream();
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            final InputStream fin = in;
            final ByteArrayOutputStream fbos = bos;
            Thread reader = new Thread(new Runnable() {
                public void run() {
                    try {
                        byte[] buf = new byte[4096];
                        int n;
                        while ((n = fin.read(buf)) > 0) {
                            if (fbos.size() < 65536) fbos.write(buf, 0, n);
                        }
                    } catch (Throwable ignored) {}
                }
            });
            reader.setDaemon(true);
            reader.start();
            proc.waitFor();
            reader.join(2000L);
            int code = proc.exitValue();
            sb.append("exit=").append(code).append("\n");
            sb.append(new String(bos.toByteArray(), StandardCharsets.UTF_8));
        } catch (Throwable e) {
            sb.append("exec error: ").append(e);
        } finally {
            try { if (proc != null) proc.destroy(); } catch (Throwable ignored) {}
        }
        return sb.toString();
    }

    private static void handleUpdateApply(OutputStream out) {
        if (updating) {
            try {
                send(out, 200, "application/json", "{\"ok\":false,\"message\":\"更新进行中\"}", true);
            } catch (Throwable ignored) {}
            return;
        }
        synchronized (WebUiServer.class) {
            if (updating) {
                try {
                    send(out, 200, "application/json", "{\"ok\":false,\"message\":\"更新进行中\"}", true);
                } catch (Throwable ignored) {}
                return;
            }
            updating = true;
        }
        try {
            JSONObject manifest = fetchUpdateManifest();
            JSONObject check = updateCheckJson(manifest);
            if (!check.optBoolean("has_update", false)) {
                send(out, 200, "application/json", "{\"ok\":false,\"message\":\"已是最新版本\"}", true);
                return;
            }
            int latestCode = manifest.optInt("versionCode", 0);
            String downloadUrl = manifest.optString("zip", "");
            String downloadMirrorUrl = manifest.optString("zip_mirror", "");
            String expectSha = manifest.optString("sha256", "").toLowerCase(Locale.US);
            if (downloadUrl.isEmpty() || expectSha.isEmpty()) {
                send(out, 200, "application/json", "{\"ok\":false,\"message\":\"更新清单缺少 zip 或 sha256\"}", true);
                return;
            }
            updateStage = "download";
            updateDone = 0;
            updateTotal = 0;
            byte[] data = null;
            Throwable lastErr = null;
            String[] downloadUrls = downloadMirrorUrl.isEmpty()
                ? new String[]{downloadUrl}
                : new String[]{downloadUrl, downloadMirrorUrl};
            for (int i = 0; i < downloadUrls.length && data == null; i++) {
                try {
                    data = httpGetBytes(downloadUrls[i], UPDATE_MAX_BYTES, true);
                } catch (Throwable e) {
                    lastErr = e;
                }
            }
            if (data == null) {
                send(out, 200, "application/json",
                    "{\"ok\":false,\"message\":" + JSONObject.quote("下载失败: " + (lastErr != null ? lastErr.getMessage() : "")) + "}", true);
                return;
            }
            updateStage = "verify";
            updateDone = data.length;
            updateTotal = data.length;
            String gotSha = sha256Hex(data);
            if (!gotSha.equals(expectSha)) {
                send(out, 200, "application/json",
                    "{\"ok\":false,\"message\":\"更新包 SHA256 校验失败\"}", true);
                return;
            }
            File updateDir = new File(dataDir, "update");
            try { updateDir.mkdirs(); } catch (Throwable ignored) {}
            File zip = new File(updateDir, "sfhook_zygisk-update.zip");
            FileOutputStream fos = new FileOutputStream(zip);
            try {
                fos.write(data);
                fos.flush();
                fos.getFD().sync();
            } finally {
                fos.close();
            }
            String[] meta;
            try {
                meta = validateZipManifest(zip);
            } catch (Throwable e) {
                zip.delete();
                send(out, 200, "application/json",
                    "{\"ok\":false,\"message\":" + JSONObject.quote("更新包无效: " + e.getMessage()) + "}", true);
                return;
            }
            int pkgCode = 0;
            try { pkgCode = Integer.parseInt(meta[2]); } catch (Throwable ignored) {}
            if (!"sfhook_zygisk".equals(meta[0]) || pkgCode != latestCode || pkgCode <= moduleVersionCode()) {
                zip.delete();
                send(out, 200, "application/json",
                    "{\"ok\":false,\"message\":\"更新包与清单不一致或版本无效\"}", true);
                return;
            }
            String env = rootEnvName();
            String[] cmd = installCommand(env, zip);
            if (cmd == null) {
                zip.delete();
                send(out, 200, "application/json",
                    "{\"ok\":false,\"message\":" + JSONObject.quote("未找到可用的模块安装命令（环境: " + env + "）") + "}", true);
                return;
            }
            updateStage = "install";
            String output = runCommandCapture(cmd);
            boolean exitOk = output.startsWith("exit=0");
            if (exitOk) updateStage = "done";
            JSONObject result = new JSONObject();
            result.put("ok", exitOk);
            result.put("need_reboot", exitOk);
            result.put("env", env);
            result.put("latest_version", meta[1]);
            result.put("latest_version_code", pkgCode);
            result.put("output", output);
            if (!exitOk) result.put("message", "模块安装失败");
            zip.delete();
            send(out, 200, "application/json", result.toString(), true);
        } catch (Throwable e) {
            updateStage = "error";
            try {
                send(out, 200, "application/json",
                    "{\"ok\":false,\"message\":" + JSONObject.quote("更新失败: " + e.getMessage()) + "}", true);
            } catch (Throwable ignored) {}
        } finally {
            updating = false;
        }
    }

    private static void handleReboot(OutputStream out) {
        try {
            if (sgsUpdating || new File("/data/adb/modules/sfhook_zygisk/update_in_progress").isFile()) {
                send(out, 200, "application/json",
                    "{\"ok\":false,\"message\":\"更新尚未完成，暂不能重启\"}", true);
                return;
            }
            new ProcessBuilder("/system/bin/svc", "power", "reboot").start();
            send(out, 200, "application/json", "{\"ok\":true,\"message\":\"正在重启\"}", true);
        } catch (Throwable e) {
            try {
                new ProcessBuilder("/system/bin/reboot").start();
                send(out, 200, "application/json", "{\"ok\":true,\"message\":\"正在重启\"}", true);
            } catch (Throwable e2) {
                try {
                    send(out, 200, "application/json",
                        "{\"ok\":false,\"message\":" + JSONObject.quote("重启失败: " + e2.getMessage()) + "}", true);
                } catch (Throwable ignored) {}
            }
        }
    }

    private static long logSize() {
        try {
            File f = new File(logFile);
            return f.isFile() ? f.length() : 0L;
        } catch (Throwable ignored) {
            return 0L;
        }
    }

    private static void handleLogExport(OutputStream out) {
        try {
            File f = new File(logFile);
            if (!f.isFile() || f.length() == 0L) {
                send(out, 404, "application/json", "{\"ok\":false,\"message\":\"暂无日志\"}", true);
                return;
            }
            byte[] data;
            FileInputStream in = new FileInputStream(f);
            try {
                data = readAll(in);
            } finally {
                try { in.close(); } catch (Throwable ignored) {}
            }
            try {
                File serviceLog = new File("/data/adb/sf-mic-relay/service.log");
                if (serviceLog.isFile() && serviceLog.length() > 0) {
                    FileInputStream sin = new FileInputStream(serviceLog);
                    byte[] extra;
                    try { extra = readAll(sin); } finally { try { sin.close(); } catch (Throwable ignored) {} }
                    byte[] header = "\n===== /data/adb/sf-mic-relay/service.log =====\n".getBytes(StandardCharsets.UTF_8);
                    byte[] merged = new byte[data.length + header.length + extra.length];
                    System.arraycopy(data, 0, merged, 0, data.length);
                    System.arraycopy(header, 0, merged, data.length, header.length);
                    System.arraycopy(extra, 0, merged, data.length + header.length, extra.length);
                    data = merged;
                }
            } catch (Throwable ignored) {}
            String name = "sfhook-log.txt";
            File exported = null;
            String[] dirs = new String[]{"/storage/emulated/0/Download", "/sdcard/Download", "/data/local/tmp"};
            for (String dir : dirs) {
                try {
                    File d = new File(dir);
                    if (!d.isDirectory()) d.mkdirs();
                    if (!d.isDirectory()) continue;
                    File target = new File(d, name);
                    FileOutputStream fos = new FileOutputStream(target, false);
                    try {
                        fos.write(data);
                        fos.flush();
                        fos.getFD().sync();
                    } finally {
                        fos.close();
                    }
                    try { Runtime.getRuntime().exec(new String[]{"/system/bin/chmod", "644", target.getAbsolutePath()}).waitFor(); } catch (Throwable ignored) {}
                    exported = target;
                    break;
                } catch (Throwable ignored) {}
            }
            if (exported == null) {
                send(out, 200, "application/json", "{\"ok\":false,\"message\":\"保存日志文件失败\"}", true);
                return;
            }
            JSONObject obj = new JSONObject();
            obj.put("ok", true);
            obj.put("path", exported.getAbsolutePath());
            obj.put("name", name);
            obj.put("size", data.length);
            send(out, 200, "application/json", obj.toString(), true);
        } catch (Throwable e) {
            try {
                send(out, 200, "application/json",
                    "{\"ok\":false,\"message\":" + JSONObject.quote(String.valueOf(e)) + "}", true);
            } catch (Throwable ignored) {}
        }
    }

    private static void handleLogClear(OutputStream out) {
        try {
            synchronized (LOG_LOCK) {
                try {
                    FileOutputStream fos = new FileOutputStream(logFile, false);
                    try {
                        if (isDebugLog()) {
                            fos.write(logHeader());
                            fos.flush();
                        }
                    } finally {
                        fos.close();
                    }
                } catch (Throwable ignored) {}
                long now = System.currentTimeMillis();
                new File(logFile).setLastModified(now);
            }
            send(out, 200, "application/json", statusJson().toString(), true);
        } catch (Throwable e) {
            try {
                send(out, 200, "application/json",
                    "{\"ok\":false,\"message\":" + JSONObject.quote(String.valueOf(e)) + "}", true);
            } catch (Throwable ignored) {}
        }
    }

    private static byte[] logHeader() {
        StringBuilder sb = new StringBuilder();
        String now = new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
            .format(new java.util.Date());
        sb.append("===== sfhook log ").append(now).append(" =====\n");
        sb.append("module=").append(moduleVersion()).append("\n");
        try {
            sb.append("android=").append(Build.VERSION.RELEASE)
                .append(" sdk=").append(Build.VERSION.SDK_INT).append("\n");
            sb.append("brand=").append(Build.BRAND).append(" model=").append(Build.MODEL)
                .append(" device=").append(Build.DEVICE)
                .append(" manufacturer=").append(Build.MANUFACTURER).append("\n");
            sb.append("build=").append(Build.DISPLAY).append("\n");
            sb.append("abis=").append(android.text.TextUtils.join(",", Build.SUPPORTED_ABIS)).append("\n");
            sb.append("os=").append(System.getProperty("os.version")).append("\n");
        } catch (Throwable ignored) {}
        sb.append("miui=").append(getprop("ro.miui.ui.version.name")).append("\n");
        sb.append("hyperos=").append(getprop("ro.mi.os.version.name")).append("\n");
        sb.append("fingerprint=").append(getprop("ro.build.fingerprint")).append("\n");
        sb.append("selinux=").append(readSelinus()).append("\n");
        sb.append("root=").append(rootType()).append("\n");
        sb.append("logcat=").append(java.util.Arrays.toString(LOG_TAGS)).append("\n");
        sb.append("==========================================\n");
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static String moduleVersion() {
        try {
            File prop = new File(moduleDir, "module.prop");
            if (prop.isFile()) {
                java.io.BufferedReader br = new java.io.BufferedReader(
                    new java.io.InputStreamReader(new FileInputStream(prop), StandardCharsets.UTF_8));
                try {
                    String line;
                    while ((line = br.readLine()) != null) {
                        if (line.startsWith("version=")) {
                            return line.substring("version=".length()).trim();
                        }
                    }
                } finally {
                    br.close();
                }
            }
        } catch (Throwable ignored) {}
        return "unknown";
    }

    private static String getprop(String key) {
        try {
            Process p = Runtime.getRuntime().exec(new String[]{"/system/bin/getprop", key});
            java.io.BufferedReader br = new java.io.BufferedReader(
                new java.io.InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8));
            try {
                String line = br.readLine();
                p.waitFor();
                return line == null ? "" : line.trim();
            } finally {
                br.close();
            }
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static String readSelinus() {
        try {
            String v = new String(readAll(new FileInputStream("/sys/fs/selinux/enforce")),
                StandardCharsets.UTF_8).trim();
            return "1".equals(v) ? "enforcing" : ("0".equals(v) ? "permissive" : v);
        } catch (Throwable ignored) {
            return "unknown";
        }
    }

    private static String rootType() {
        StringBuilder sb = new StringBuilder();
        if (new File("/data/adb/magisk").exists()) sb.append("magisk ");
        if (new File("/data/adb/ksu").exists()) sb.append("kernelsu ");
        if (new File("/data/adb/ap").exists()) sb.append("apatch ");
        if (new File(moduleDir + "/zygisk").exists()) sb.append("zygisk ");
        if (new File("/data/adb/modules/zygisksu").exists()) sb.append("zygisknext ");
        try {
            File meta = new File("/data/adb/metamodule");
            if (meta.exists()) {
                String id = new File(meta.getCanonicalPath()).getName();
                if (id != null && !id.isEmpty()) sb.append("metamodule:").append(id).append(" ");
            }
        } catch (Throwable ignored) {}
        String r = sb.toString().trim();
        return r.isEmpty() ? "unknown" : r;
    }

    private static void syncLogCapture() {
        boolean want = isDebugLog();
        synchronized (LOG_LOCK) {
            boolean running = logThread != null && logThread.isAlive();
            if (want && !running) {
                startLogcatLocked();
            } else if (!want && running) {
                stopLogcatLocked();
            }
        }
    }

    private static void stopLogcatLocked() {
        try {
            if (logcatProc != null) {
                logcatProc.destroy();
                logcatProc = null;
            }
        } catch (Throwable ignored) {}
        try {
            if (logThread != null) {
                logThread.interrupt();
                logThread = null;
            }
        } catch (Throwable ignored) {}
    }

    private static void startLogcatLocked() {
        try {
            try {
                File old = new File(logFile);
                if (old.isFile() && old.length() > LOG_MAX_BYTES) {
                    File bak = new File(logFile + ".1");
                    try { bak.delete(); } catch (Throwable ignored) {}
                    old.renameTo(bak);
                }
            } catch (Throwable ignored) {}
            final FileOutputStream[] fosRef = new FileOutputStream[1];
            FileOutputStream fos = new FileOutputStream(logFile, true);
            fos.write(logHeader());
            fos.flush();
            fosRef[0] = fos;
            final ProcessBuilder pb = new ProcessBuilder();
            ArrayList<String> cmd = new ArrayList<String>();
            cmd.add("/system/bin/logcat");
            cmd.add("-v");
            cmd.add("threadtime");
            cmd.add("-s");
            for (String tag : LOG_TAGS) {
                cmd.add(tag + ":V");
            }
            pb.command(cmd);
            pb.redirectErrorStream(true);
            final Process p = pb.start();
            logcatProc = p;
            Thread t = new Thread(new Runnable() {
                public void run() {
                    InputStream in = p.getInputStream();
                    try {
                        byte[] buf = new byte[8192];
                        int n;
                        while ((n = in.read(buf)) > 0) {
                            if (Thread.currentThread().isInterrupted()) {
                                break;
                            }
                            synchronized (LOG_LOCK) {
                                FileOutputStream cur = fosRef[0];
                                if (cur == null) {
                                    break;
                                }
                                if (cur.getChannel().size() + n > LOG_MAX_BYTES) {
                                    try { cur.close(); } catch (Throwable ignored) {}
                                    File bak = new File(logFile + ".1");
                                    try { bak.delete(); } catch (Throwable ignored) {}
                                    new File(logFile).renameTo(bak);
                                    cur = new FileOutputStream(logFile, false);
                                    fosRef[0] = cur;
                                    try {
                                        byte[] marker = ("===== log rotated =====\n").getBytes(StandardCharsets.UTF_8);
                                        cur.write(marker);
                                    } catch (Throwable ignored) {}
                                }
                                cur.write(buf, 0, n);
                                cur.flush();
                            }
                        }
                    } catch (Throwable ignored) {
                    } finally {
                        try { in.close(); } catch (Throwable ignored) {}
                        try { p.destroy(); } catch (Throwable ignored) {}
                    }
                }
            }, "sfhook-logcat");
            t.setDaemon(true);
            logThread = t;
            t.start();
        } catch (Throwable ignored) {
            stopLogcatLocked();
        }
    }

    private static void serveStatic(OutputStream out, String path) throws IOException {
        if ("/".equals(path) || path.isEmpty()) {
            path = "/index.html";
        }
        if (path.contains("..")) {
            send(out, 404, "application/json", "{\"ok\":false,\"message\":\"not found\"}", false);
            return;
        }
        File file = new File(webroot, path.substring(1));
        if (!file.isFile()) {
            send(out, 404, "application/json", "{\"ok\":false,\"message\":\"not found\"}", false);
            return;
        }
        String name = file.getName().toLowerCase(Locale.US);
        String type = "application/octet-stream";
        if (name.endsWith(".html")) type = "text/html; charset=utf-8";
        else if (name.endsWith(".js")) type = "application/javascript; charset=utf-8";
        else if (name.endsWith(".css")) type = "text/css; charset=utf-8";
        else if (name.endsWith(".json")) type = "application/json; charset=utf-8";
        byte[] data = readAll(new FileInputStream(file));
        sendBytes(out, 200, type, data, false);
    }

    private static void send(OutputStream out, int code, String type, String body, boolean cors) throws IOException {
        sendBytes(out, code, type, body == null ? new byte[0] : body.getBytes(StandardCharsets.UTF_8), cors);
    }

    private static void sendBytes(OutputStream out, int code, String type, byte[] body, boolean cors) throws IOException {
        StringBuilder head = new StringBuilder();
        head.append("HTTP/1.1 ").append(code).append(' ').append(reason(code)).append("\r\n");
        head.append("Content-Type: ").append(type).append("\r\n");
        head.append("Content-Length: ").append(body.length).append("\r\n");
        head.append("Cache-Control: no-store\r\n");
        head.append("Connection: close\r\n");
        if (cors) {
            head.append("Access-Control-Allow-Origin: *\r\n");
            head.append("Access-Control-Allow-Headers: X-SFHOOK-Token, Content-Type\r\n");
            head.append("Access-Control-Allow-Methods: GET, POST, OPTIONS\r\n");
        }
        head.append("\r\n");
        out.write(head.toString().getBytes(StandardCharsets.ISO_8859_1));
        out.write(body);
        out.flush();
    }

    private static String reason(int code) {
        switch (code) {
            case 200: return "OK";
            case 204: return "No Content";
            case 400: return "Bad Request";
            case 403: return "Forbidden";
            case 404: return "Not Found";
            default: return "Internal Server Error";
        }
    }
}
