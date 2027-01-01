#include <android/log.h>
#include <dlfcn.h>
#include <fcntl.h>
#include <jni.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <strings.h>
#include <dirent.h>
#include <sys/stat.h>
#include <sys/time.h>
#include <sys/system_properties.h>
#include <unistd.h>
#include <time.h>
#include <pthread.h>

#include "v2_crypto.h"

#define LOG_TAG "SfHookCore"
#include "sf_log.h"
#define LOGI(...) SFL_LOGI(LOG_TAG, __VA_ARGS__)
#define LOGE(...) SFL_LOGE(LOG_TAG, __VA_ARGS__)

#ifndef SFHOOK_DEX_MD5
#define SFHOOK_DEX_MD5 ""
#endif
#ifndef SFHOOK_WEBUI_MD5
#define SFHOOK_WEBUI_MD5 ""
#endif

#ifndef SFHOOK_RELAY_MD5
#define SFHOOK_RELAY_MD5 ""
#endif
#ifndef SFHOOK_BRIDGE_MD5
#define SFHOOK_BRIDGE_MD5 ""
#endif
#ifndef SFHOOK_LSPLANT_MD5
#define SFHOOK_LSPLANT_MD5 ""
#endif

static const unsigned char SALT_MASKED[32] = {
    0x92, 0xd6, 0xf6, 0xff, 0xed, 0x8c, 0x97, 0x67,
    0x6b, 0x2b, 0x1f, 0x55, 0x71, 0x69, 0x65, 0x58,
    0x44, 0xe2, 0xa2, 0xfc, 0xcd, 0xdb, 0xfc, 0xe1,
    0xe7, 0xdd, 0xcb, 0x35, 0x22, 0x42, 0x1c, 0x5f
};
static const unsigned char KEY_MASKED[16] = {
    0x0e, 0x02, 0x23, 0x1d, 0x16, 0xeb, 0xaa, 0xcd,
    0xfa, 0xee, 0xc6, 0x87, 0xfa, 0xdd, 0xc6, 0xf7
};

static void decode_salt(char out[33]) {
    volatile unsigned char seed = 0xA7;
    unsigned char base = seed;
    for (int i = 0; i < 32; i++) {
        out[i] = (char) (SALT_MASKED[i] ^ (unsigned char) ((base + i * 13) & 0xff));
    }
    out[32] = 0;
}

static void decode_rc4_key(unsigned char out[16]) {
    volatile unsigned char seed = 0x5D;
    unsigned char base = seed;
    for (int i = 0; i < 16; i++) {
        out[i] = (unsigned char) (KEY_MASKED[i] ^ (unsigned char) ((base + i * 7) & 0xff));
    }
}

/* ---- MD5 ---- */
typedef struct {
    uint32_t a, b, c, d;
    uint64_t bits;
    unsigned char buf[64];
    size_t len;
} Md5Ctx;

static const uint32_t md5_k[64] = {
    0xd76aa478,0xe8c7b756,0x242070db,0xc1bdceee,0xf57c0faf,0x4787c62a,0xa8304613,0xfd469501,
    0x698098d8,0x8b44f7af,0xffff5bb1,0x895cd7be,0x6b901122,0xfd987193,0xa679438e,0x49b40821,
    0xf61e2562,0xc040b340,0x265e5a51,0xe9b6c7aa,0xd62f105d,0x02441453,0xd8a1e681,0xe7d3fbc8,
    0x21e1cde6,0xc33707d6,0xf4d50d87,0x455a14ed,0xa9e3e905,0xfcefa3f8,0x676f02d9,0x8d2a4c8a,
    0xfffa3942,0x8771f681,0x6d9d6122,0xfde5380c,0xa4beea44,0x4bdecfa9,0xf6bb4b60,0xbebfbc70,
    0x289b7ec6,0xeaa127fa,0xd4ef3085,0x04881d05,0xd9d4d039,0xe6db99e5,0x1fa27cf8,0xc4ac5665,
    0xf4292244,0x432aff97,0xab9423a7,0xfc93a039,0x655b59c3,0x8f0ccc92,0xffeff47d,0x85845dd1,
    0x6fa87e4f,0xfe2ce6e0,0xa3014314,0x4e0811a1,0xf7537e82,0xbd3af235,0x2ad7d2bb,0xeb86d391
};
static const uint32_t md5_s[64] = {
    7,12,17,22,7,12,17,22,7,12,17,22,7,12,17,22,
    5,9,14,20,5,9,14,20,5,9,14,20,5,9,14,20,
    4,11,16,23,4,11,16,23,4,11,16,23,4,11,16,23,
    6,10,15,21,6,10,15,21,6,10,15,21,6,10,15,21
};

static uint32_t rol(uint32_t x, uint32_t n) { return (x << n) | (x >> (32 - n)); }

static void md5_transform(uint32_t state[4], const unsigned char block[64]) {
    uint32_t x[16];
    for (int i = 0; i < 16; i++) {
        x[i] = (uint32_t) block[i * 4] | ((uint32_t) block[i * 4 + 1] << 8) |
               ((uint32_t) block[i * 4 + 2] << 16) | ((uint32_t) block[i * 4 + 3] << 24);
    }
    uint32_t a = state[0], b = state[1], c = state[2], d = state[3];
    for (int i = 0; i < 64; i++) {
        uint32_t f, g;
        if (i < 16) { f = (b & c) | ((~b) & d); g = i; }
        else if (i < 32) { f = (d & b) | ((~d) & c); g = (5 * i + 1) % 16; }
        else if (i < 48) { f = b ^ c ^ d; g = (3 * i + 5) % 16; }
        else { f = c ^ (b | (~d)); g = (7 * i) % 16; }
        uint32_t tmp = d;
        d = c;
        c = b;
        b = b + rol(a + f + md5_k[i] + x[g], md5_s[i]);
        a = tmp;
    }
    state[0] += a; state[1] += b; state[2] += c; state[3] += d;
}

static void md5_init(Md5Ctx *ctx) {
    ctx->a = 0x67452301; ctx->b = 0xefcdab89; ctx->c = 0x98badcfe; ctx->d = 0x10325476;
    ctx->bits = 0; ctx->len = 0;
}

static void md5_update(Md5Ctx *ctx, const void *data, size_t n) {
    const unsigned char *p = (const unsigned char *) data;
    ctx->bits += (uint64_t) n * 8;
    while (n > 0) {
        size_t take = 64 - ctx->len;
        if (take > n) take = n;
        memcpy(ctx->buf + ctx->len, p, take);
        ctx->len += take; p += take; n -= take;
        if (ctx->len == 64) {
            uint32_t st[4] = {ctx->a, ctx->b, ctx->c, ctx->d};
            md5_transform(st, ctx->buf);
            ctx->a = st[0]; ctx->b = st[1]; ctx->c = st[2]; ctx->d = st[3];
            ctx->len = 0;
        }
    }
}

static void md5_final(Md5Ctx *ctx, unsigned char out[16]) {
    uint64_t bits = ctx->bits;
    unsigned char pad = 0x80;
    md5_update(ctx, &pad, 1);
    unsigned char zero = 0;
    while (ctx->len != 56) md5_update(ctx, &zero, 1);
    unsigned char lenbuf[8];
    for (int i = 0; i < 8; i++) lenbuf[i] = (unsigned char) (bits >> (8 * i));
    md5_update(ctx, lenbuf, 8);
    uint32_t st[4] = {ctx->a, ctx->b, ctx->c, ctx->d};
    for (int i = 0; i < 16; i++) out[i] = (unsigned char) (st[i / 4] >> (8 * (i % 4)));
}

static void md5_hex(const void *data, size_t n, char *out, size_t outsz) {
    Md5Ctx ctx;
    unsigned char d[16];
    md5_init(&ctx);
    md5_update(&ctx, data, n);
    md5_final(&ctx, d);
    const char *hex = "0123456789abcdef";
    if (outsz < 33) return;
    for (int i = 0; i < 16; i++) {
        out[i * 2] = hex[d[i] >> 4];
        out[i * 2 + 1] = hex[d[i] & 15];
    }
    out[32] = 0;
}

/* ---- RC4 ---- */
static void rc4_apply(const unsigned char *key, size_t keylen, unsigned char *data, size_t n) {
    unsigned char s[256];
    for (int i = 0; i < 256; i++) s[i] = (unsigned char) i;
    unsigned int j = 0;
    for (int i = 0; i < 256; i++) {
        j = (j + s[i] + key[i % keylen]) & 255;
        unsigned char t = s[i]; s[i] = s[j]; s[j] = t;
    }
    unsigned int i = 0; j = 0;
    for (size_t k = 0; k < n; k++) {
        i = (i + 1) & 255;
        j = (j + s[i]) & 255;
        unsigned char t = s[i]; s[i] = s[j]; s[j] = t;
        data[k] ^= s[(s[i] + s[j]) & 255];
    }
}

static bool read_file(const char *path, unsigned char **out, size_t *out_len) {
    int fd = open(path, O_RDONLY);
    if (fd < 0) return false;
    struct stat st;
    if (fstat(fd, &st) != 0 || st.st_size <= 0 || st.st_size > 64 * 1024 * 1024) {
        close(fd);
        return false;
    }
    unsigned char *buf = (unsigned char *) malloc((size_t) st.st_size);
    if (!buf) { close(fd); return false; }
    size_t off = 0;
    while (off < (size_t) st.st_size) {
        ssize_t n = read(fd, buf + off, (size_t) st.st_size - off);
        if (n <= 0) { free(buf); close(fd); return false; }
        off += (size_t) n;
    }
    close(fd);
    *out = buf; *out_len = (size_t) st.st_size;
    return true;
}

static bool read_text_file(const char *path, char *out, size_t outsz) {
    int fd = open(path, O_RDONLY);
    if (fd < 0) return false;
    size_t off = 0;
    while (off + 1 < outsz) {
        ssize_t n = read(fd, out + off, outsz - 1 - off);
        if (n <= 0) break;
        off += (size_t) n;
    }
    close(fd);
    out[off] = 0;
    return off > 0;
}

static bool find_self_dir(char *out, size_t outsz) {
    Dl_info info;
    if (dladdr((void *) &find_self_dir, &info) == 0 || !info.dli_fname) return false;
    char path[1024];
    snprintf(path, sizeof(path), "%s", info.dli_fname);
    char *slash = strrchr(path, '/');
    if (!slash) return false;
    *slash = 0;
    snprintf(out, outsz, "%s", path);
    return true;
}

static bool read_stream_text(const char *path, char *out, size_t outsz) {
    int fd = open(path, O_RDONLY);
    if (fd < 0) return false;
    size_t off = 0;
    while (off + 1 < outsz) {
        ssize_t n = read(fd, out + off, outsz - 1 - off);
        if (n <= 0) break;
        off += (size_t) n;
    }
    close(fd);
    out[off] = 0;
    return off > 0;
}

static bool contains_ci(const char *hay, size_t haylen, const char *needle) {
    size_t nlen = strlen(needle);
    if (nlen == 0 || haylen < nlen) return false;
    for (size_t i = 0; i + nlen <= haylen; i++) {
        size_t j = 0;
        while (j < nlen) {
            char a = hay[i + j];
            char b = needle[j];
            if (a >= 'A' && a <= 'Z') a = (char) (a - 'A' + 'a');
            if (b >= 'A' && b <= 'Z') b = (char) (b - 'A' + 'a');
            if (a != b) break;
            j++;
        }
        if (j == nlen) return true;
    }
    return false;
}

static int tracer_pid(void) {
    char buf[8192];
    if (!read_stream_text("/proc/self/status", buf, sizeof(buf))) return 1;
    const char *p = strstr(buf, "TracerPid:");
    if (!p) return 0;
    p += 10;
    while (*p == ' ' || *p == '\t') p++;
    return atoi(p);
}

static bool maps_threat(void) {
    static const char *bad[] = {"frida", "gadget", "linjector", "libsubstrate", "substrate"};
    size_t cap = 4 * 1024 * 1024;
    char *buf = (char *) malloc(cap);
    if (!buf) return false;
    if (!read_stream_text("/proc/self/maps", buf, cap)) { free(buf); return false; }
    size_t len = strlen(buf);
    bool hit = false;
    for (size_t i = 0; i < sizeof(bad) / sizeof(bad[0]); i++) {
        if (contains_ci(buf, len, bad[i])) { hit = true; break; }
    }
    free(buf);
    return hit;
}

static bool task_threat(void) {
    static const char *bad[] = {"frida", "gum-js-loop", "pool-frida", "linjector"};
    DIR *d = opendir("/proc/self/task");
    if (!d) return false;
    bool hit = false;
    struct dirent *de;
    while (!hit && (de = readdir(d)) != nullptr) {
        if (de->d_name[0] < '0' || de->d_name[0] > '9') continue;
        char path[128];
        snprintf(path, sizeof(path), "/proc/self/task/%s/comm", de->d_name);
        char comm[64];
        if (!read_stream_text(path, comm, sizeof(comm))) continue;
        size_t l = strlen(comm);
        while (l > 0 && (comm[l - 1] == '\n' || comm[l - 1] == '\r')) comm[--l] = 0;
        for (size_t i = 0; i < sizeof(bad) / sizeof(bad[0]); i++) {
            if (contains_ci(comm, l, bad[i])) { hit = true; break; }
        }
    }
    closedir(d);
    return hit;
}

static bool md5_matches(const char *path, const char *expected) {
    if (expected == nullptr || expected[0] == 0) return true;
    unsigned char *buf = nullptr;
    size_t len = 0;
    if (!read_file(path, &buf, &len)) return false;
    char got[33];
    md5_hex(buf, len, got, sizeof(got));
    free(buf);
    return strcasecmp(got, expected) == 0;
}

static bool lib_integrity_ok(void) {
    char dir[1024];
    if (!find_self_dir(dir, sizeof(dir))) return false;
    char path[1200];
    snprintf(path, sizeof(path), "%s/libsfhook_lsplant.so", dir);
    if (!md5_matches(path, SFHOOK_BRIDGE_MD5)) return false;
    snprintf(path, sizeof(path), "%s/liblsplant.so", dir);
    if (!md5_matches(path, SFHOOK_LSPLANT_MD5)) return false;
    return true;
}

static bool security_ok(void) {
    if (tracer_pid() != 0) return false;
    if (maps_threat()) return false;
    if (task_threat()) return false;
    if (!lib_integrity_ok()) return false;
    return true;
}

static bool receipt_check_path(const char *path) {
    char val[PROP_VALUE_MAX];
    memset(val, 0, sizeof(val));
    __system_property_get("persist.sfhook.enabled", val);
    if (val[0] == 0 || val[0] == '0') {
        return false;
    }
    char text[4096];
    if (!read_text_file(path, text, sizeof(text))) {
        LOGE("receipt read failed: %s", path);
        return false;
    }
    LOGI("receipt read: %s", path);

    char data[2048] = {0};
    char sign[128] = {0};
    char device[128] = {0};
    char expire[64] = {0};
    char *save = nullptr;
    for (char *line = strtok_r(text, "\n", &save); line; line = strtok_r(nullptr, "\n", &save)) {
        if (strncmp(line, "data=", 5) == 0) snprintf(data, sizeof(data), "%s", line + 5);
        else if (strncmp(line, "sign=", 5) == 0) snprintf(sign, sizeof(sign), "%s", line + 5);
        else if (strncmp(line, "device=", 7) == 0) snprintf(device, sizeof(device), "%s", line + 7);
        else if (strncmp(line, "expire=", 7) == 0) snprintf(expire, sizeof(expire), "%s", line + 7);
    }
    if (data[0] == 0 || sign[0] == 0 || expire[0] == 0) return false;

    char expect[33];
    char salt[33];
    decode_salt(salt);
    char *buf = (char *) malloc(strlen(data) + 33);
    if (!buf) return false;
    strcpy(buf, data);
    strcat(buf, salt);
    md5_hex(buf, strlen(buf), expect, sizeof(expect));
    memset(salt, 0, sizeof(salt));
    free(buf);
    if (strcasecmp(expect, sign) != 0) {
        LOGE("receipt signature mismatch: got=%s expect=%s sign=%s", expect, sign, data);
        return false;
    }
    LOGI("receipt signature ok");

    if (device[0] != 0) {
        char mac[64] = {0};
        char pv[PROP_VALUE_MAX];
        memset(pv, 0, sizeof(pv));
        __system_property_get("persist.sfhook.device", pv);
        if (pv[0] != 0) {
            snprintf(mac, sizeof(mac), "%s", pv);
        } else if (!read_text_file("/sys/class/net/wlan0/address", mac, sizeof(mac))) {
            LOGE("receipt device source missing");
            return false;
        }
        char norm[64] = {0};
        int o = 0;
        for (int i = 0; mac[i] && o + 1 < (int) sizeof(norm); i++) {
            char c = mac[i];
            if (c == ':' || c == '\n' || c == '\r' || c == ' ') continue;
            if (c >= 'A' && c <= 'F') c = (char) (c - 'A' + 'a');
            norm[o++] = c;
        }
        norm[o] = 0;
        if (o > 3 && strcasecmp(norm + o - 3, "mac") == 0) {
            norm[o - 3] = 0;
        }
        char devnorm[64] = {0};
        int dno = 0;
        for (int i = 0; device[i] && dno + 1 < (int) sizeof(devnorm); i++) {
            char c = device[i];
            if (c == ':' || c == '\n' || c == '\r' || c == ' ') continue;
            if (c >= 'A' && c <= 'F') c = (char) (c - 'A' + 'a');
            devnorm[dno++] = c;
        }
        devnorm[dno] = 0;
        if (dno > 3 && strcasecmp(devnorm + dno - 3, "mac") == 0) {
            devnorm[dno - 3] = 0;
        }
        if (strcasecmp(devnorm, norm) != 0) {
            LOGE("receipt device mismatch: dev=%s mac=%s", devnorm, norm);
            return false;
        }
        LOGI("receipt device ok");
    }

    long long exp = atoll(expire);
    struct timeval tv;
    gettimeofday(&tv, nullptr);
    long long now = (long long) tv.tv_sec * 1000LL + tv.tv_usec / 1000LL;
    if (exp <= 0 || now > exp) {
        LOGE("receipt expired");
        return false;
    }
    return true;
}

static bool receipt_check(void) {
    char dir[1024];
    if (!find_self_dir(dir, sizeof(dir))) return false;
    char path[1200];
    snprintf(path, sizeof(path), "%s/libsfhook.receipt", dir);
    return receipt_check_path(path);
}

static bool relay_receipt_check(void) {
    if (access("/data/adb/sfhook/license.receipt", R_OK) == 0) {
        return receipt_check_path("/data/adb/sfhook/license.receipt");
    }
    char dir[1024];
    if (!find_self_dir(dir, sizeof(dir))) return false;
    char path[1200];
    snprintf(path, sizeof(path), "%s/libsfhook.receipt", dir);
    return receipt_check_path(path);
}

static bool decrypt_with_md5(const char *path, const char *expected, unsigned char **out, size_t *out_len) {
    unsigned char *buf = nullptr;
    size_t len = 0;
    if (!read_file(path, &buf, &len)) return false;
    if (expected[0] != 0) {
        char got[33];
        md5_hex(buf, len, got, sizeof(got));
        if (strcasecmp(got, expected) != 0) {
            LOGE("dex md5 mismatch");
            free(buf);
            return false;
        }
    }
    unsigned char key[16];
    decode_rc4_key(key);
    rc4_apply(key, sizeof(key), buf, len);
    memset(key, 0, sizeof(key));
    *out = buf;
    *out_len = len;
    return true;
}

extern "C" bool sfhook_decrypt_dex(const char *path, unsigned char **out, size_t *out_len) {
    return decrypt_with_md5(path, SFHOOK_DEX_MD5, out, out_len);
}

extern "C" bool sfhook_decrypt_webui(const char *path, unsigned char **out, size_t *out_len) {
    return decrypt_with_md5(path, SFHOOK_WEBUI_MD5, out, out_len);
}

extern "C" bool sfhook_decrypt_relay(const char *path, unsigned char **out, size_t *out_len) {
    return decrypt_with_md5(path, SFHOOK_RELAY_MD5, out, out_len);
}

extern "C" int sfhook_relay_guard(void) {
    if (!security_ok()) return 0;
    if (!relay_receipt_check()) return 0;
    return 0x5A3C;
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_xhr_sfhook_boot_WebUiBootstrap_nativeDecrypt(JNIEnv *env, jclass, jstring jpath) {
    if (env == nullptr || jpath == nullptr) return nullptr;
    const char *path = env->GetStringUTFChars(jpath, nullptr);
    if (path == nullptr) return nullptr;
    unsigned char *buf = nullptr;
    size_t len = 0;
    bool ok = sfhook_decrypt_webui(path, &buf, &len);
    env->ReleaseStringUTFChars(jpath, path);
    if (!ok || !buf || len == 0) return nullptr;
    jbyteArray arr = env->NewByteArray((jsize) len);
    if (arr != nullptr) env->SetByteArrayRegion(arr, 0, (jsize) len, (const jbyte *) buf);
    free(buf);
    return arr;
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_xhr_sfhook_boot_RelayBootstrap_nativeDecryptRelay(JNIEnv *env, jclass, jstring jpath) {
    if (env == nullptr || jpath == nullptr) return nullptr;
    const char *path = env->GetStringUTFChars(jpath, nullptr);
    if (path == nullptr) return nullptr;
    unsigned char *buf = nullptr;
    size_t len = 0;
    bool ok = sfhook_decrypt_relay(path, &buf, &len);
    env->ReleaseStringUTFChars(jpath, path);
    if (!ok || !buf || len == 0) return nullptr;
    jbyteArray arr = env->NewByteArray((jsize) len);
    if (arr != nullptr) env->SetByteArrayRegion(arr, 0, (jsize) len, (const jbyte *) buf);
    free(buf);
    return arr;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_xhr_sfhook_boot_RelayBootstrap_nativeRelayGuard(JNIEnv *, jclass) {
    return sfhook_relay_guard();
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_xhr_sfhook_pine_SfHookEntry_nativeIsActive(JNIEnv *, jclass) {
    bool ok = security_ok() && receipt_check();
    return ok ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_xhr_sfhook_pine_SfHookEntry_nativeGuard(JNIEnv *, jclass) {
    if (!security_ok()) return 0;
    if (!receipt_check()) return 0;
    return 0x5A3C;
}

/* ---- kami v2 RSA-2048 verification + nonce pool ---- */
static char g_nonces[16][33];
static long long g_nonce_ts[16];
static int g_nonce_next = 0;
static pthread_mutex_t g_nonce_lock = PTHREAD_MUTEX_INITIALIZER;

static void gen_nonce_hex(char out[33]) {
    unsigned char r[16];
    int filled = 0;
    int fd = open("/dev/urandom", O_RDONLY);
    if (fd >= 0) {
        ssize_t n = read(fd, r, sizeof(r));
        if (n == (ssize_t) sizeof(r)) filled = 1;
        close(fd);
    }
    if (!filled) {
        unsigned long long seed = (unsigned long long) time(nullptr) ^
            ((unsigned long long) getpid() << 32) ^ (unsigned long long) (uintptr_t) &filled;
        for (int i = 0; i < 16; i++) {
            seed = seed * 6364136223846793005ULL + 1442695040888963407ULL;
            r[i] = (unsigned char) (seed >> 33);
        }
    }
    static const char hx[] = "0123456789abcdef";
    for (int i = 0; i < 16; i++) {
        out[i * 2] = hx[r[i] >> 4];
        out[i * 2 + 1] = hx[r[i] & 15];
    }
    out[32] = 0;
    memset(r, 0, sizeof(r));
}

static int nonce_consume_v2(const char *expected, size_t elen) {
    if (elen != 32) return 0;
    long long now = (long long) time(nullptr);
    int hit = 0;
    pthread_mutex_lock(&g_nonce_lock);
    for (int i = 0; i < 16; i++) {
        if (g_nonces[i][0] == 0) continue;
        if (now - g_nonce_ts[i] > 600) {
            memset(g_nonces[i], 0, sizeof(g_nonces[i]));
            continue;
        }
        if (k2_hex_eq(g_nonces[i], expected, 32)) {
            memset(g_nonces[i], 0, sizeof(g_nonces[i]));
            hit = 1;
            break;
        }
    }
    pthread_mutex_unlock(&g_nonce_lock);
    return hit;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_xhr_sfhook_boot_WebUiBootstrap_nativeNonce(JNIEnv *env, jclass) {
    char hex[33];
    gen_nonce_hex(hex);
    pthread_mutex_lock(&g_nonce_lock);
    int slot = g_nonce_next;
    g_nonce_next = (g_nonce_next + 1) % 16;
    memcpy(g_nonces[slot], hex, sizeof(hex));
    g_nonce_ts[slot] = (long long) time(nullptr);
    pthread_mutex_unlock(&g_nonce_lock);
    return env->NewStringUTF(hex);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_xhr_sfhook_boot_WebUiBootstrap_nativeVerifyV2(JNIEnv *env, jclass, jstring jraw,
        jstring juser, jstring japp, jstring jcard, jstring jnonce) {
    if (!env || !jraw || !juser || !japp || !jcard || !jnonce) return nullptr;
    if (!security_ok()) return nullptr;
    const char *raw = env->GetStringUTFChars(jraw, nullptr);
    const char *user = env->GetStringUTFChars(juser, nullptr);
    const char *app = env->GetStringUTFChars(japp, nullptr);
    const char *card = env->GetStringUTFChars(jcard, nullptr);
    const char *nonce = env->GetStringUTFChars(jnonce, nullptr);
    jstring ret = nullptr;
    if (raw && user && app && card && nonce) {
        size_t nlen = strlen(nonce);
        if (!nonce_consume_v2(nonce, nlen)) {
            LOGE("v2 nonce invalid or reused");
        } else {
            char biz[4096];
            if (v2_verify_response(raw, user, app, card, nonce, (long long) time(nullptr),
                                   biz, sizeof(biz))) {
                ret = env->NewStringUTF(biz);
            } else {
                LOGE("v2 rsa/time verify failed");
            }
        }
    }
    if (raw) env->ReleaseStringUTFChars(jraw, raw);
    if (user) env->ReleaseStringUTFChars(juser, user);
    if (app) env->ReleaseStringUTFChars(japp, app);
    if (card) env->ReleaseStringUTFChars(jcard, card);
    if (nonce) env->ReleaseStringUTFChars(jnonce, nonce);
    return ret;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_xhr_sfhook_boot_WebUiBootstrap_nativeReceiptSign(JNIEnv *env, jclass, jstring jdata) {
    if (!env || !jdata) return nullptr;
    const char *data = env->GetStringUTFChars(jdata, nullptr);
    if (!data) return nullptr;
    char salt[33];
    decode_salt(salt);
    size_t dl = strlen(data);
    char *buf = (char *) malloc(dl + 33);
    jstring ret = nullptr;
    if (buf) {
        memcpy(buf, data, dl);
        memcpy(buf + dl, salt, 32);
        buf[dl + 32] = 0;
        char hex[33];
        md5_hex(buf, dl + 32, hex, sizeof(hex));
        ret = env->NewStringUTF(hex);
        memset(buf, 0, dl + 33);
        free(buf);
    }
    memset(salt, 0, sizeof(salt));
    env->ReleaseStringUTFChars(jdata, data);
    return ret;
}
