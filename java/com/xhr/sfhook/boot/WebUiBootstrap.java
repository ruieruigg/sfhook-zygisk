package com.xhr.sfhook.boot;

import android.os.Process;

import dalvik.system.InMemoryDexClassLoader;

import java.lang.reflect.Method;
import java.nio.ByteBuffer;

public final class WebUiBootstrap {
    private static native byte[] nativeDecrypt(String path);
    private static native String nativeNonce();
    private static native String nativeVerifyV2(String raw, String user, String app, String card, String nonce);
    private static native String nativeReceiptSign(String data);

    public static String v2Nonce() {
        return nativeNonce();
    }

    public static String v2Verify(String raw, String user, String app, String card, String nonce) {
        return nativeVerifyV2(raw, user, app, card, nonce);
    }

    public static String receiptSign(String data) {
        return nativeReceiptSign(data);
    }

    private WebUiBootstrap() {}

    public static void main(String[] args) {
        try {
            String moduleDir = (args != null && args.length > 0 && args[0] != null && !args[0].isEmpty())
                ? args[0] : "/data/adb/modules/sfhook_zygisk";
            String abi = Process.is64Bit() ? "arm64-v8a" : "armeabi-v7a";
            System.load(moduleDir + "/lib/" + abi + "/libsfhook_core.so");
            byte[] dex = nativeDecrypt(moduleDir + "/WebUiServer.dex.enc");
            if (dex == null || dex.length == 0) {
                System.err.println("WebUiBootstrap: decrypt failed");
                return;
            }
            ByteBuffer buf = ByteBuffer.wrap(dex);
            InMemoryDexClassLoader loader = new InMemoryDexClassLoader(buf, WebUiBootstrap.class.getClassLoader());
            Class<?> cls = Class.forName("com.xhr.sfhook.webui.WebUiServer", true, loader);
            Method main = cls.getMethod("main", String[].class);
            main.invoke(null, (Object) new String[]{moduleDir});
        } catch (Throwable t) {
            t.printStackTrace();
        }
    }
}
