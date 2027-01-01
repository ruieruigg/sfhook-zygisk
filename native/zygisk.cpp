#include <android/log.h>
#include <dlfcn.h>
#include <fcntl.h>
#include <glob.h>
#include <limits.h>
#include <sys/stat.h>
#include <sys/types.h>
#include <fcntl.h>
#include <unistd.h>
#include <sys/system_properties.h>
#include <cstdio>
#include <cstring>

#include "zygisk.hpp"

#define LOG_TAG "SfHookZygisk"
#include "sf_log.h"
#define LOGI(...) SFL_LOGI(LOG_TAG, __VA_ARGS__)
#define LOGE(...) SFL_LOGE(LOG_TAG, __VA_ARGS__)

using zygisk::Api;
using zygisk::AppSpecializeArgs;
using zygisk::ModuleBase;

#define MODULE_DIR "/data/adb/modules/sfhook_zygisk"

static jstring (*orig_get2)(JNIEnv *, jclass, jstring, jstring) = nullptr;
static jstring (*orig_get1)(JNIEnv *, jclass, jstring) = nullptr;
static jint (*orig_log_println)(JNIEnv *, jclass, jint, jint, jstring, jstring) = nullptr;
static bool g_log_hook_installed = false;
static char g_proc_name[256] = {0};
static thread_local bool g_in_log_hook = false;

static void save_sgs_update_msg(const char *msg) {
    if (msg == nullptr) return;
    const size_t max_len = 256 * 1024;
    size_t len = 0;
    while (len <= max_len && msg[len] != '\0') len++;
    if (len == 0 || len > max_len) return;
    const char *dir = "/data/user/0/com.sgs.next/files";
    mkdir(dir, 0700);
    char tmp[256], path[256];
    std::snprintf(path, sizeof(path), "%s/sgs-update.json", dir);
    std::snprintf(tmp, sizeof(tmp), "%s/sgs-update.json.tmp.%d", dir, (int) getpid());
    int fd = open(tmp, O_WRONLY | O_CREAT | O_TRUNC | O_CLOEXEC, 0600);
    if (fd < 0) return;
    bool ok = true;
    size_t off = 0;
    while (off < len) {
        ssize_t w = write(fd, msg + off, len - off);
        if (w <= 0) { ok = false; break; }
        off += (size_t) w;
    }
    if (ok && msg[len - 1] != '\n') {
        if (write(fd, "\n", 1) != 1) ok = false;
    }
    if (ok) fsync(fd);
    close(fd);
    if (ok) rename(tmp, path);
    else unlink(tmp);
}

static jint relay_log_println(JNIEnv *env, jclass cls, jint bufID, jint priority, jstring tag, jstring msg) {
    if (!g_in_log_hook && tag != nullptr && msg != nullptr && !env->ExceptionCheck()) {
        g_in_log_hook = true;
        bool ownException = false;
        const char *t = env->GetStringUTFChars(tag, nullptr);
        if (t == nullptr) ownException = true;
        if (t != nullptr) {
            if (std::strcmp(t, "Tag.AppUpdater") == 0
                    && std::strcmp(g_proc_name, "com.sgs.next") == 0) {
                if (!env->ExceptionCheck()) {
                    const char *m = env->GetStringUTFChars(msg, nullptr);
                    if (m == nullptr) ownException = true;
                    if (m != nullptr) {
                        if (std::strstr(m, "version check response=") != nullptr) {
                            save_sgs_update_msg(m);
                        }
                        env->ReleaseStringUTFChars(msg, m);
                    }
                }
            }
            env->ReleaseStringUTFChars(tag, t);
        }
        if (ownException && env->ExceptionCheck()) env->ExceptionClear();
        g_in_log_hook = false;
    }
    if (orig_log_println != nullptr && orig_log_println != relay_log_println) {
        return orig_log_println(env, cls, bufID, priority, tag, msg);
    }
    return 0;
}

static void install_log_hook(JNIEnv *env, Api *api) {
    if (g_log_hook_installed) return;
    JNINativeMethod m[] = {
        {"println_native", "(IILjava/lang/String;Ljava/lang/String;)I", (void *) relay_log_println},
    };
    api->hookJniNativeMethods(env, "android/util/Log", m, 1);
    orig_log_println = (jint (*)(JNIEnv *, jclass, jint, jint, jstring, jstring)) m[0].fnPtr;
    g_log_hook_installed = (orig_log_println != nullptr && orig_log_println != relay_log_println);
    LOGI("log hook orig=%p installed=%d", (void *) orig_log_println, g_log_hook_installed ? 1 : 0);
}

static bool is_record_key(JNIEnv *env, jstring key) {
    if (key == nullptr) return false;
    const char *k = env->GetStringUTFChars(key, nullptr);
    if (k == nullptr) return false;
    bool match = (std::strcmp(k, "ro.sf.record.id") == 0);
    env->ReleaseStringUTFChars(key, k);
    return match;
}

static jstring relay_get2(JNIEnv *env, jclass cls, jstring key, jstring def) {
    if (is_record_key(env, key)) return env->NewStringUTF("3173");
    if (orig_get2 != nullptr) return orig_get2(env, cls, key, def);
    return def;
}

static jstring relay_get1(JNIEnv *env, jclass cls, jstring key) {
    if (is_record_key(env, key)) return env->NewStringUTF("3173");
    if (orig_get1 != nullptr) return orig_get1(env, cls, key);
    return env->NewStringUTF("");
}

static bool copy_if_needed(const char *src, const char *dst) {
    struct stat s;
    struct stat d;
    if (stat(src, &s) != 0) return false;
    if (stat(dst, &d) == 0 && d.st_size == s.st_size && d.st_mtime == s.st_mtime) {
        chmod(dst, 0644);
        return true;
    }
    int in = open(src, O_RDONLY);
    if (in < 0) return false;
    int out = open(dst, O_WRONLY | O_CREAT | O_TRUNC, 0644);
    if (out < 0) { close(in); return false; }
    char buf[65536];
    ssize_t n;
    bool ok = true;
    while ((n = read(in, buf, sizeof(buf))) > 0) {
        ssize_t off = 0;
        while (off < n) {
            ssize_t w = write(out, buf + off, (size_t) (n - off));
            if (w <= 0) { ok = false; break; }
            off += w;
        }
        if (!ok) break;
    }
    if (n < 0) ok = false;
    close(in);
    close(out);
    chmod(dst, 0644);
    if (ok) {
        struct timespec ts[2];
        ts[0].tv_sec = s.st_atime; ts[0].tv_nsec = 0;
        ts[1].tv_sec = s.st_mtime; ts[1].tv_nsec = 0;
        utimensat(AT_FDCWD, dst, ts, 0);
    }
    return ok;
}

static bool find_app_lib_dir(char *out, size_t out_size) {
#if defined(__LP64__)
    const char *pattern = "/data/app/*/com.sgs.next-*/lib/arm64";
#else
    const char *pattern = "/data/app/*/com.sgs.next-*/lib/arm";
#endif
    glob_t g;
    std::memset(&g, 0, sizeof(g));
    int rc = glob(pattern, 0, nullptr, &g);
    if (rc != 0 || g.gl_pathc == 0) { globfree(&g); return false; }
    std::snprintf(out, out_size, "%s", g.gl_pathv[0]);
    globfree(&g);
    return true;
}

static char g_libdir[PATH_MAX] = {0};
static jobject g_loader_ref = nullptr;

static bool relay_guard_module(void) {
#if defined(__LP64__)
    const char *core_path = MODULE_DIR "/lib/arm64-v8a/libsfhook_core.so";
#else
    const char *core_path = MODULE_DIR "/lib/armeabi-v7a/libsfhook_core.so";
#endif
    void *core = dlopen(core_path, RTLD_NOW);
    if (core == nullptr) {
        LOGE("companion relay dlopen failed: %s", dlerror());
        return false;
    }
    typedef int (*GuardFn)();
    GuardFn guard = (GuardFn) dlsym(core, "sfhook_relay_guard");
    int ok = guard != nullptr ? guard() : 0;
    if (ok != 0x5A3C) {
        LOGE("companion relay guard failed: %d", ok);
        return false;
    }
    return true;
}

static void companion_handler(int fd) {
    char libdir[PATH_MAX];
    if (!find_app_lib_dir(libdir, sizeof(libdir))) {
        LOGE("companion: app lib dir not found");
        return;
    }
    char mode[32];
    std::memset(mode, 0, sizeof(mode));
    __system_property_get("persist.sfmicrelay.mode", mode);
    if (std::strcmp(mode, "hook") != 0) {
        char enabled[PROP_VALUE_MAX];
        std::memset(enabled, 0, sizeof(enabled));
        __system_property_get("persist.sfhook.enabled", enabled);
        if (enabled[0] == '0' || enabled[0] == '\0') {
            LOGE("companion: relay disabled");
            return;
        }
    }
#if defined(__LP64__)
    const char *src_lib = MODULE_DIR "/lib/arm64-v8a";
#else
    const char *src_lib = MODULE_DIR "/lib/armeabi-v7a";
#endif
    const char *names[] = {
        "libsfhook_core.so",
        "liblsplant.so",
        "libsfhook_lsplant.so",
    };
    char src[PATH_MAX], dst[PATH_MAX];
    for (const char *name : names) {
        std::snprintf(src, sizeof(src), "%s/%s", src_lib, name);
        std::snprintf(dst, sizeof(dst), "%s/%s", libdir, name);
        if (!copy_if_needed(src, dst)) {
            LOGE("companion: copy failed %s", src);
            return;
        }
        chmod(dst, 0644);
    }
    char dex[PATH_MAX], receipt[PATH_MAX];
    std::snprintf(dex, sizeof(dex), "%s/libsfhook.dex.enc", libdir);
    std::snprintf(receipt, sizeof(receipt), "%s/libsfhook.receipt", libdir);
    if (!copy_if_needed(MODULE_DIR "/SfHook.dex.enc", dex)) {
        LOGE("companion: copy dex failed");
        return;
    }
    chmod(dex, 0644);
    const char *src_receipt = "/data/adb/sfhook/license.receipt";
    if (access(src_receipt, R_OK) != 0) {
        src_receipt = MODULE_DIR "/license.receipt";
    }
    if (access(src_receipt, R_OK) == 0) {
        copy_if_needed(src_receipt, receipt);
        chmod(receipt, 0644);
    } else {
        unlink(receipt);
    }
    ssize_t n = write(fd, libdir, std::strlen(libdir) + 1);
    LOGI("companion: staged %s (%zd)", libdir, n);
}

static void exempt_hidden_api(JNIEnv *env) {
    jclass vm = env->FindClass("dalvik/system/VMRuntime");
    if (vm == nullptr) { env->ExceptionClear(); return; }
    jmethodID getRuntime = env->GetStaticMethodID(vm, "getRuntime", "()Ldalvik/system/VMRuntime;");
    if (getRuntime == nullptr) { env->ExceptionClear(); return; }
    jobject rt = env->CallStaticObjectMethod(vm, getRuntime);
    if (rt == nullptr) { env->ExceptionClear(); return; }
    jmethodID setExemptions = env->GetMethodID(vm, "setHiddenApiExemptions", "([Ljava/lang/String;)V");
    if (setExemptions == nullptr) { env->ExceptionClear(); return; }
    jclass strCls = env->FindClass("java/lang/String");
    if (strCls == nullptr) { env->ExceptionClear(); return; }
    jobjectArray arr = env->NewObjectArray(1, strCls, env->NewStringUTF("L"));
    if (arr != nullptr) {
        env->CallVoidMethod(rt, setExemptions, arr);
    }
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        LOGE("hidden api exemption failed");
    } else {
        LOGI("hidden api exempted");
    }
}

static void invoke_hook(JNIEnv *env, const char *libdir) {
    if (env == nullptr) return;
    exempt_hidden_api(env);

    char core_path[PATH_MAX], dex_enc[PATH_MAX];
    std::snprintf(core_path, sizeof(core_path), "%s/libsfhook_core.so", libdir);
    std::snprintf(dex_enc, sizeof(dex_enc), "%s/libsfhook.dex.enc", libdir);

    void *core = dlopen(core_path, RTLD_NOW);
    if (core == nullptr) {
        LOGE("dlopen core failed: %s", dlerror());
        return;
    }
    typedef bool (*DecryptFn)(const char *, unsigned char **, size_t *);
    DecryptFn decrypt = (DecryptFn) dlsym(core, "sfhook_decrypt_dex");
    if (decrypt == nullptr) { LOGE("sfhook_decrypt_dex missing"); return; }
    unsigned char *dex_buf = nullptr;
    size_t dex_len = 0;
    if (!decrypt(dex_enc, &dex_buf, &dex_len) || !dex_buf || dex_len == 0) {
        LOGE("dex decrypt failed");
        return;
    }

    jclass sys = env->FindClass("java/lang/System");
    if (sys != nullptr) {
        jmethodID setProp = env->GetStaticMethodID(sys, "setProperty",
            "(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;");
        if (setProp != nullptr) {
            env->CallStaticObjectMethod(sys, setProp,
                env->NewStringUTF("sfhook.libdir"), env->NewStringUTF(libdir));
            if (g_proc_name[0] != '\0') {
                env->CallStaticObjectMethod(sys, setProp,
                    env->NewStringUTF("sfhook.process"), env->NewStringUTF(g_proc_name));
            }
        }
    }
    if (env->ExceptionCheck()) env->ExceptionClear();

    jclass clsLoader = env->FindClass("java/lang/ClassLoader");
    if (clsLoader == nullptr) return;
    jobject parent = nullptr;
    jclass threadCls = env->FindClass("java/lang/Thread");
    if (threadCls != nullptr) {
        jmethodID cur = env->GetStaticMethodID(threadCls, "currentThread", "()Ljava/lang/Thread;");
        jmethodID getCcl = env->GetMethodID(threadCls, "getContextClassLoader", "()Ljava/lang/ClassLoader;");
        if (cur != nullptr && getCcl != nullptr) {
            jobject t = env->CallStaticObjectMethod(threadCls, cur);
            if (t != nullptr) parent = env->CallObjectMethod(t, getCcl);
        }
    }
    if (parent == nullptr) {
        jmethodID getSys = env->GetStaticMethodID(clsLoader, "getSystemClassLoader", "()Ljava/lang/ClassLoader;");
        parent = env->CallStaticObjectMethod(clsLoader, getSys);
    }
    jclass dexCls = env->FindClass("dalvik/system/InMemoryDexClassLoader");
    if (dexCls == nullptr) { LOGE("InMemoryDexClassLoader missing"); return; }
    jmethodID ctor = env->GetMethodID(dexCls, "<init>",
        "(Ljava/nio/ByteBuffer;Ljava/lang/ClassLoader;)V");
    jobject buf = env->NewDirectByteBuffer(dex_buf, (jlong) dex_len);
    if (buf == nullptr) { LOGE("ByteBuffer create failed"); return; }
    jobject loader = env->NewObject(dexCls, ctor, buf, parent);
    if (loader == nullptr) { LOGE("InMemoryDexClassLoader create failed"); return; }
    if (g_loader_ref == nullptr) {
        g_loader_ref = env->NewGlobalRef(loader);
    }

    jmethodID loadClass = env->GetMethodID(clsLoader, "loadClass", "(Ljava/lang/String;)Ljava/lang/Class;");
    jstring jname = env->NewStringUTF("com.xhr.sfhook.pine.SfHookEntry");
    jclass entry = (jclass) env->CallObjectMethod(loader, loadClass, jname);
    if (entry == nullptr) { env->ExceptionClear(); LOGE("SfHookEntry load failed"); return; }
    jmethodID install = env->GetStaticMethodID(entry, "install", "()V");
    if (install == nullptr) { env->ExceptionClear(); LOGE("install method not found"); return; }
    env->CallStaticVoidMethod(entry, install);
    if (env->ExceptionCheck()) { env->ExceptionClear(); LOGE("SfHookEntry.install threw"); return; }
    LOGI("SfHookEntry.install called");

    jmethodID isActive = env->GetStaticMethodID(entry, "isActive", "()Z");
    if (isActive != nullptr && env->CallStaticBooleanMethod(entry, isActive)) {
        jclass build = env->FindClass("android/os/Build");
        if (build != nullptr) {
            jfieldID model = env->GetStaticFieldID(build, "MODEL", "Ljava/lang/String;");
            if (model != nullptr) {
                env->SetStaticObjectField(build, model, env->NewStringUTF("HHT8C"));
                if (env->ExceptionCheck()) { env->ExceptionClear(); LOGE("Build.MODEL JNI set failed"); }
                else LOGI("Build.MODEL set via JNI");
            }
        }
        if (env->ExceptionCheck()) env->ExceptionClear();
    }
}

class SfHookModule : public ModuleBase {
public:
    void onLoad(Api *api, JNIEnv *env) override {
        this->api = api;
        this->env = env;
    }
    void preAppSpecialize(AppSpecializeArgs *args) override {
        target = false;
        relayMode = false;
        if (args == nullptr || args->nice_name == nullptr) {
            api->setOption(zygisk::DLCLOSE_MODULE_LIBRARY);
            return;
        }
        const char *name = env->GetStringUTFChars(args->nice_name, nullptr);
        if (name == nullptr) {
            api->setOption(zygisk::DLCLOSE_MODULE_LIBRARY);
            return;
        }
        target = (std::strncmp(name, "com.sgs.next", 12) == 0 &&
                  (name[12] == '\0' || name[12] == ':'));
        LOGI("pre nice_name=%s target=%d", name, target ? 1 : 0);
        if (target) {
            std::snprintf(g_proc_name, sizeof(g_proc_name), "%s", name);
        }
        env->ReleaseStringUTFChars(args->nice_name, name);
        if (!target) {
            api->setOption(zygisk::DLCLOSE_MODULE_LIBRARY);
            return;
        }
        char mode[32];
        std::memset(mode, 0, sizeof(mode));
        __system_property_get("persist.sfmicrelay.mode", mode);
        relayMode = (std::strcmp(mode, "hook") != 0);
        if (relayMode) {
            install_log_hook(env, api);
            int cfd = api->connectCompanion();
            if (cfd >= 0) {
                ssize_t n = read(cfd, g_libdir, sizeof(g_libdir) - 1);
                if (n > 0) { g_libdir[n] = '\0'; LOGI("relay libdir=%s", g_libdir); }
                close(cfd);
            }
            if (g_libdir[0] == '\0') {
                LOGE("relay guard companion rejected");
                return;
            }
            JNINativeMethod methods2[] = {
                {"native_get", "(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;", (void *) relay_get2},
            };
            api->hookJniNativeMethods(env, "android/os/SystemProperties", methods2, 1);
            orig_get2 = (jstring (*)(JNIEnv *, jclass, jstring, jstring)) methods2[0].fnPtr;
            JNINativeMethod methods1[] = {
                {"native_get", "(Ljava/lang/String;)Ljava/lang/String;", (void *) relay_get1},
            };
            api->hookJniNativeMethods(env, "android/os/SystemProperties", methods1, 1);
            orig_get1 = (jstring (*)(JNIEnv *, jclass, jstring)) methods1[0].fnPtr;
            LOGI("relay mode jni hook orig_get2=%p orig_get1=%p", (void *) orig_get2, (void *) orig_get1);
            return;
        }
        api->setOption(zygisk::DLCLOSE_MODULE_LIBRARY);
        int cfd = api->connectCompanion();
        if (cfd >= 0) {
            ssize_t n = read(cfd, g_libdir, sizeof(g_libdir) - 1);
            if (n > 0) { g_libdir[n] = '\0'; LOGI("pre libdir=%s", g_libdir); }
            close(cfd);
        }
    }
    void postAppSpecialize(const AppSpecializeArgs *args) override {
        if (!target || relayMode || g_libdir[0] == '\0' || args == nullptr) return;
        invoke_hook(env, g_libdir);
    }
private:
    Api *api = nullptr;
    JNIEnv *env = nullptr;
    bool target = false;
    bool relayMode = false;
};

REGISTER_ZYGISK_MODULE(SfHookModule)
REGISTER_ZYGISK_COMPANION(companion_handler)
