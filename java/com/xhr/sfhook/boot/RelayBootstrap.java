package com.xhr.sfhook.boot;

import android.os.Process;

import dalvik.system.InMemoryDexClassLoader;

import java.lang.reflect.Method;
import java.nio.ByteBuffer;

public final class RelayBootstrap {
    private static native byte[] nativeDecryptRelay(String path);
    private static native int nativeRelayGuard();

    private RelayBootstrap() {}

    public static void main(String[] args) {
        try {
            String moduleDir = (args != null && args.length > 0 && args[0] != null && !args[0].isEmpty())
                ? args[0] : "/data/adb/modules/sfhook_zygisk";
            String abi = Process.is64Bit() ? "arm64-v8a" : "armeabi-v7a";
            System.load(moduleDir + "/lib/" + abi + "/libsfhook_core.so");
            if (nativeRelayGuard() != 0x5A3C) {
                System.err.println("RelayBootstrap: guard failed");
                return;
            }
            byte[] dex = nativeDecryptRelay(moduleDir + "/RelayMain.dex.enc");
            if (dex == null || dex.length == 0) {
                System.err.println("RelayBootstrap: decrypt failed");
                return;
            }
            ByteBuffer buf = ByteBuffer.wrap(dex);
            InMemoryDexClassLoader loader = new InMemoryDexClassLoader(buf, RelayBootstrap.class.getClassLoader());
            Class<?> cls = Class.forName("com.xhr.micrelay.RelayMain", true, loader);
            Method main = cls.getMethod("main", String[].class);
            main.invoke(null, (Object) new String[]{moduleDir});
        } catch (Throwable t) {
            t.printStackTrace();
        }
    }
}
