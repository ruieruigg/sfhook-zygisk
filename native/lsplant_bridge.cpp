#include <jni.h>
#include <android/log.h>
#include <dlfcn.h>
#include <elf.h>
#include <link.h>
#include <fcntl.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>
#include <pthread.h>

#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <span>
#include <string>
#include <string_view>
#include <vector>

#include "lsplant.hpp"
#include "dobby.h"
#include "xz.h"

extern "C" void xz_crc64_init(void);

#define LOG_TAG "SfHookLsplant"
#include "sf_log.h"
#define LOGI(...) SFL_LOGI(LOG_TAG, __VA_ARGS__)
#define LOGE(...) SFL_LOGE(LOG_TAG, __VA_ARGS__)

#if defined(__LP64__)
using ElfEhdr = Elf64_Ehdr;
using ElfShdr = Elf64_Shdr;
using ElfSym = Elf64_Sym;
#else
using ElfEhdr = Elf32_Ehdr;
using ElfShdr = Elf32_Shdr;
using ElfSym = Elf32_Sym;
#endif

namespace {

struct SymEntry {
    std::string name;
    uintptr_t value;
};

std::vector<SymEntry> g_syms;
uintptr_t g_art_base = 0;
bool g_syms_loaded = false;

bool is_elf(const void *buf, size_t len) {
    if (buf == nullptr || len < sizeof(ElfEhdr)) return false;
    const auto *e = static_cast<const unsigned char *>(buf);
    if (e[0] != 0x7f || e[1] != 'E' || e[2] != 'L' || e[3] != 'F') return false;
    return e[4] == ((sizeof(void *) == 8) ? ELFCLASS64 : ELFCLASS32);
}

void collect_elf_syms(const unsigned char *data, size_t size) {
    if (!is_elf(data, size)) return;
    const auto *eh = reinterpret_cast<const ElfEhdr *>(data);
    if (eh->e_shoff == 0 || eh->e_shnum == 0 || eh->e_shstrndx >= eh->e_shnum) return;
    if (eh->e_shoff + (size_t) eh->e_shnum * sizeof(ElfShdr) > size) return;
    const auto *sh = reinterpret_cast<const ElfShdr *>(data + eh->e_shoff);
    const ElfShdr &shstr = sh[eh->e_shstrndx];
    if ((size_t) shstr.sh_offset + shstr.sh_size > size) return;
    const char *str = reinterpret_cast<const char *>(data + shstr.sh_offset);
    const size_t str_size = shstr.sh_size;

    for (int i = 0; i < eh->e_shnum; i++) {
        uint32_t name_off = sh[i].sh_name;
        if (name_off >= str_size) continue;
        const char *sec = str + name_off;
        if (strcmp(sec, ".symtab") != 0 && strcmp(sec, ".dynsym") != 0) continue;
        if (sh[i].sh_link >= eh->e_shnum) continue;
        const ElfShdr &strsec = sh[sh[i].sh_link];
        if ((size_t) sh[i].sh_offset + sh[i].sh_size > size) continue;
        if ((size_t) strsec.sh_offset + strsec.sh_size > size) continue;
        const auto *syms = reinterpret_cast<const ElfSym *>(data + sh[i].sh_offset);
        const size_t count = sh[i].sh_size / sizeof(ElfSym);
        const char *names = reinterpret_cast<const char *>(data + strsec.sh_offset);
        const size_t names_size = strsec.sh_size;
        size_t added = 0;
        for (size_t j = 0; j < count; j++) {
            const ElfSym &s = syms[j];
            if (s.st_value == 0) continue;
            int type = ELF32_ST_TYPE(s.st_info);
            if (type != STT_FUNC && type != STT_OBJECT && type != STT_NOTYPE &&
                type != STT_GNU_IFUNC) continue;
            if (s.st_name == 0 || s.st_name >= names_size) continue;
            const char *nm = names + s.st_name;
            size_t max_len = names_size - s.st_name;
            size_t len = strnlen(nm, max_len);
            if (len == 0 || len == max_len) continue;
            SymEntry e;
            e.name.assign(nm, len);
            e.value = (uintptr_t) s.st_value;
            g_syms.push_back(std::move(e));
            added++;
        }
        LOGI("collected %zu symbols from %s", added, sec);
    }
}

bool xz_decompress(const unsigned char *in, size_t in_len, std::vector<unsigned char> &out) {
    struct xz_dec *dec = xz_dec_init(XZ_DYNALLOC, 64U << 20);
    if (dec == nullptr) return false;
    out.clear();
    out.reserve(4 * 1024 * 1024);
    struct xz_buf b;
    b.in = in;
    b.in_pos = 0;
    b.in_size = in_len;
    bool ok = false;
    for (int loops = 0; loops < 1024; loops++) {
        size_t old = out.size();
        out.resize(old + 1024 * 1024);
        b.out = out.data();
        b.out_pos = old;
        b.out_size = out.size();
        enum xz_ret ret = xz_dec_run(dec, &b);
        out.resize(b.out_pos);
        if (ret == XZ_STREAM_END) { ok = true; break; }
        if (ret == XZ_OK) {
            if (b.in_pos >= b.in_size && b.out_pos < old + 1024 * 1024) {
                ok = true;
                break;
            }
            continue;
        }
        ok = false;
        break;
    }
    xz_dec_end(dec);
    return ok;
}

bool parse_art_file(const char *path) {
    static bool crc_inited = false;
    if (!crc_inited) {
        crc_inited = true;
        xz_crc32_init();
        xz_crc64_init();
    }
    int fd = open(path, O_RDONLY);
    if (fd < 0) return false;
    struct stat st;
    if (fstat(fd, &st) != 0 || st.st_size <= 0 || st.st_size > 128 * 1024 * 1024) {
        close(fd);
        return false;
    }
    void *map = mmap(nullptr, (size_t) st.st_size, PROT_READ, MAP_PRIVATE, fd, 0);
    close(fd);
    if (map == MAP_FAILED) return false;
    const auto *data = static_cast<const unsigned char *>(map);
    const size_t size = (size_t) st.st_size;

    size_t before = g_syms.size();
    collect_elf_syms(data, size);

    if (is_elf(data, size)) {
        // .gnu_debugdata carries the stripped .symtab; parse it in addition to .dynsym.
        const auto *eh = reinterpret_cast<const ElfEhdr *>(data);
        if (eh->e_shoff != 0 && eh->e_shnum != 0 && eh->e_shstrndx < eh->e_shnum &&
            eh->e_shoff + (size_t) eh->e_shnum * sizeof(ElfShdr) <= size) {
            const auto *sh = reinterpret_cast<const ElfShdr *>(data + eh->e_shoff);
            const ElfShdr &shstr = sh[eh->e_shstrndx];
            if ((size_t) shstr.sh_offset + shstr.sh_size <= size) {
                const char *str = reinterpret_cast<const char *>(data + shstr.sh_offset);
                for (int i = 0; i < eh->e_shnum; i++) {
                    if (sh[i].sh_name >= shstr.sh_size) continue;
                    if (strcmp(str + sh[i].sh_name, ".gnu_debugdata") != 0) continue;
                    if ((size_t) sh[i].sh_offset + sh[i].sh_size > size) continue;
                    LOGI("found .gnu_debugdata size=%u", (unsigned) sh[i].sh_size);
                    std::vector<unsigned char> dec;
                    if (xz_decompress(data + sh[i].sh_offset, sh[i].sh_size, dec)) {
                        LOGI("decompressed .gnu_debugdata size=%zu", dec.size());
                        collect_elf_syms(dec.data(), dec.size());
                    } else {
                        LOGE("xz decompress failed");
                    }
                }
            }
        }
    }
    munmap(map, size);
    return g_syms.size() > before;
}

void *find_art_handle() {
    void *handle = dlopen("libart.so", RTLD_NOW | RTLD_NOLOAD);
    if (handle == nullptr) handle = dlopen("/apex/com.android.art/lib64/libart.so", RTLD_NOW | RTLD_NOLOAD);
    if (handle == nullptr) handle = dlopen("/apex/com.android.art/lib/libart.so", RTLD_NOW | RTLD_NOLOAD);
    if (handle == nullptr) handle = dlopen("/system/lib64/libart.so", RTLD_NOW | RTLD_NOLOAD);
    if (handle == nullptr) handle = dlopen("/system/lib/libart.so", RTLD_NOW | RTLD_NOLOAD);
    return handle;
}

uintptr_t find_art_base() {
    struct Ctx {
        uintptr_t base = 0;
    } ctx;
    struct Cb {
        static int run(struct dl_phdr_info *info, size_t, void *data) {
            if (info == nullptr || info->dlpi_name == nullptr) return 0;
            const char *n = info->dlpi_name;
            size_t len = strlen(n);
            static const char kSuffix[] = "libart.so";
            const size_t slen = sizeof(kSuffix) - 1;
            if (len >= slen && strcmp(n + len - slen, kSuffix) == 0) {
                auto *c = static_cast<Ctx *>(data);
                c->base = (uintptr_t) info->dlpi_addr;
                return 1;
            }
            return 0;
        }
    };
    dl_iterate_phdr(Cb::run, &ctx);
    if (ctx.base != 0) return ctx.base;
    return 0;
}

void ensure_symbols() {
    if (g_syms_loaded) return;
    g_syms_loaded = true;
    g_art_base = find_art_base();
    LOGI("libart base=%p", (void *) g_art_base);
    const char *paths64[] = {
        "/apex/com.android.art/lib64/libart.so",
        "/system/lib64/libart.so",
    };
    const char *paths32[] = {
        "/apex/com.android.art/lib/libart.so",
        "/system/lib/libart.so",
    };
    const char **paths = (sizeof(void *) == 8) ? paths64 : paths32;
    int n = 2;
    for (int i = 0; i < n; i++) {
        if (parse_art_file(paths[i])) {
            LOGI("parsed symbols from %s total=%zu", paths[i], g_syms.size());
            break;
        }
    }
    if (g_syms.empty()) {
        LOGE("no art symbols resolved");
    }
}

bool starts_with_suffix(const std::string &name, const std::string &key) {
    if (name.size() <= key.size()) return false;
    if (name.compare(0, key.size(), key) != 0) return false;
    char c = name[key.size()];
    return c == '.' || c == '$';
}

void *ResolveArtSymbol(std::string_view symbol_name) {
    ensure_symbols();
    std::string key(symbol_name);
    // exact match
    for (const auto &e : g_syms) {
        if (e.name == key) return (void *) (g_art_base + e.value);
    }
    // ThinLTO / suffix match
    for (const auto &e : g_syms) {
        if (starts_with_suffix(e.name, key)) return (void *) (g_art_base + e.value);
    }
    // dynamic symbol fallback
    void *h = find_art_handle();
    if (h != nullptr) {
        void *p = dlsym(h, key.c_str());
        if (p != nullptr) return p;
    }
    LOGI("art symbol miss: %s", key.c_str());
    return nullptr;
}

void *ResolveArtSymbolPrefix(std::string_view prefix) {
    ensure_symbols();
    std::string key(prefix);
    for (const auto &e : g_syms) {
        if (e.name.size() >= key.size() && e.name.compare(0, key.size(), key) == 0) {
            return (void *) (g_art_base + e.value);
        }
    }
    return nullptr;
}

void *DobbyInlineHook(void *target, void *hooker) {
    void *backup = nullptr;
    int ret = DobbyHook(target, hooker, &backup);
    LOGI("dobby hook target=%p ret=%d backup=%p", target, ret, backup);
    return ret == 0 ? backup : nullptr;
}

bool DobbyInlineUnhook(void *func) {
    return DobbyDestroy(func) == 0;
}

}  // namespace

extern "C" JNIEXPORT jboolean JNICALL
Java_com_xhr_sfhook_pine_SfHookEntry_nativeLsplantInit(JNIEnv *env, jclass) {
    ensure_symbols();
    lsplant::InitInfo info{};
    info.inline_hooker = DobbyInlineHook;
    info.inline_unhooker = DobbyInlineUnhook;
    info.art_symbol_resolver = ResolveArtSymbol;
    info.art_symbol_prefix_resolver = ResolveArtSymbolPrefix;
    bool ok = lsplant::Init(env, info);
    LOGI("lsplant init=%d", ok ? 1 : 0);
    return ok ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jobject JNICALL
Java_com_xhr_sfhook_pine_SfHookEntry_nativeLsplantHook(JNIEnv *env, jclass,
        jobject targetMethod, jobject hookerObject, jobject callbackMethod) {
    if (targetMethod == nullptr || hookerObject == nullptr || callbackMethod == nullptr) return nullptr;
    jobject backup = lsplant::Hook(env, targetMethod, hookerObject, callbackMethod);
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        LOGE("lsplant hook exception");
        return nullptr;
    }
    LOGI("lsplant hook=%p", backup);
    return backup;
}
