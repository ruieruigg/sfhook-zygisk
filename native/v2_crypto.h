#pragma once
#include <stdint.h>
#include <stddef.h>
#include <string.h>
#include <stdlib.h>

/* ---- RSA-2048 public key (XOR 0xA5 masked, vendor key from kami v2) ---- */
static const unsigned char K2_N_OBF[256] = {
    0x3c, 0x30, 0xb2, 0xd7, 0x25, 0x0e, 0xcc, 0x3a, 0xbf, 0xec, 0xf4, 0x7a, 0x4e, 0x2b, 0xac, 0x23,
    0x34, 0x9a, 0x0f, 0x26, 0x18, 0x7d, 0x1b, 0x46, 0x13, 0xea, 0x53, 0xbb, 0x1a, 0x3e, 0xf2, 0x9d,
    0x23, 0xf1, 0xe7, 0x85, 0x0f, 0x7c, 0x82, 0xc4, 0x45, 0x57, 0xff, 0x09, 0x47, 0xfa, 0x1a, 0x2b,
    0x00, 0xd7, 0x3f, 0xc2, 0x66, 0x07, 0x7e, 0xc0, 0x81, 0xb6, 0x1e, 0x4b, 0x10, 0xb9, 0x64, 0x48,
    0x44, 0x18, 0x9a, 0x52, 0xa7, 0xb4, 0x6e, 0x37, 0xcb, 0x9e, 0x5e, 0x34, 0x70, 0xd0, 0x24, 0xd3,
    0xa4, 0xd6, 0x65, 0xb3, 0xa0, 0x6e, 0x69, 0x64, 0xc8, 0xf0, 0xfc, 0xa2, 0x71, 0xd4, 0xb5, 0xbc,
    0x7a, 0x70, 0x22, 0x9f, 0x69, 0xf5, 0x73, 0x67, 0xa8, 0xb0, 0x2e, 0xe2, 0x04, 0x8c, 0x01, 0x7f,
    0x1f, 0xd9, 0xa6, 0x58, 0xc1, 0x3f, 0x93, 0x24, 0xad, 0x7f, 0x43, 0xbc, 0xa2, 0x7d, 0x71, 0x28,
    0x0f, 0x0d, 0x3a, 0x13, 0xc2, 0xd4, 0xc8, 0xb1, 0x0e, 0xaf, 0x56, 0x3c, 0xe2, 0x12, 0x3a, 0xcc,
    0x7c, 0x7c, 0xfe, 0xff, 0x3d, 0x6a, 0x34, 0x69, 0xe3, 0x6e, 0xf9, 0x71, 0xec, 0x77, 0xd0, 0xcf,
    0x62, 0xce, 0xfd, 0x1a, 0xc1, 0x34, 0x4e, 0x78, 0x18, 0x09, 0x69, 0x81, 0x66, 0xba, 0x33, 0x3e,
    0x7c, 0xd8, 0xe4, 0xc8, 0x44, 0xf6, 0x77, 0x5c, 0xbb, 0x95, 0x61, 0xc2, 0x2a, 0xd4, 0xda, 0x1e,
    0x08, 0x2a, 0x5d, 0x73, 0x14, 0xb7, 0x35, 0x08, 0x47, 0x0c, 0x47, 0xeb, 0x35, 0x7a, 0xff, 0xca,
    0x59, 0x75, 0x68, 0x12, 0xa0, 0xb3, 0x48, 0xbf, 0x0d, 0x89, 0x9d, 0x53, 0x4a, 0x35, 0x2a, 0x36,
    0xb0, 0xd2, 0xef, 0xb8, 0x32, 0xf8, 0x24, 0x0a, 0x8a, 0xe4, 0x42, 0x1c, 0x09, 0xc9, 0xe8, 0x15,
    0xe6, 0xbb, 0x22, 0x18, 0xa6, 0xb8, 0x40, 0x3b, 0x9e, 0xb4, 0x11, 0xa4, 0x0c, 0x94, 0xe9, 0xea,
};
static const unsigned char K2_E_OBF[3] = {0xa4, 0xa5, 0xa4};

/* ---- SHA-256 ---- */
typedef struct {
    uint32_t h[8];
    uint64_t bits;
    unsigned char buf[64];
    size_t len;
} K2Sha;

static uint32_t k2_ror(uint32_t x, int n) { return (x >> n) | (x << (32 - n)); }

static void k2_sha_block(K2Sha *c, const unsigned char *p) {
    static const uint32_t K[64] = {
        0x428a2f98,0x71374491,0xb5c0fbcf,0xe9b5dba5,0x3956c25b,0x59f111f1,0x923f82a4,0xab1c5ed5,
        0xd807aa98,0x12835b01,0x243185be,0x550c7dc3,0x72be5d74,0x80deb1fe,0x9bdc06a7,0xc19bf174,
        0xe49b69c1,0xefbe4786,0x0fc19dc6,0x240ca1cc,0x2de92c6f,0x4a7484aa,0x5cb0a9dc,0x76f988da,
        0x983e5152,0xa831c66d,0xb00327c8,0xbf597fc7,0xc6e00bf3,0xd5a79147,0x06ca6351,0x14292967,
        0x27b70a85,0x2e1b2138,0x4d2c6dfc,0x53380d13,0x650a7354,0x766a0abb,0x81c2c92e,0x92722c85,
        0xa2bfe8a1,0xa81a664b,0xc24b8b70,0xc76c51a3,0xd192e819,0xd6990624,0xf40e3585,0x106aa070,
        0x19a4c116,0x1e376c08,0x2748774c,0x34b0bcb5,0x391c0cb3,0x4ed8aa4a,0x5b9cca4f,0x682e6ff3,
        0x748f82ee,0x78a5636f,0x84c87814,0x8cc70208,0x90befffa,0xa4506ceb,0xbef9a3f7,0xc67178f2
    };
    uint32_t w[64];
    for (int i = 0; i < 16; i++) {
        w[i] = ((uint32_t) p[i*4] << 24) | ((uint32_t) p[i*4+1] << 16) |
               ((uint32_t) p[i*4+2] << 8) | (uint32_t) p[i*4+3];
    }
    for (int i = 16; i < 64; i++) {
        uint32_t s0 = k2_ror(w[i-15],7) ^ k2_ror(w[i-15],18) ^ (w[i-15] >> 3);
        uint32_t s1 = k2_ror(w[i-2],17) ^ k2_ror(w[i-2],19) ^ (w[i-2] >> 10);
        w[i] = w[i-16] + s0 + w[i-7] + s1;
    }
    uint32_t a=c->h[0],b=c->h[1],cc=c->h[2],d=c->h[3],e=c->h[4],f=c->h[5],g=c->h[6],h=c->h[7];
    for (int i = 0; i < 64; i++) {
        uint32_t S1 = k2_ror(e,6) ^ k2_ror(e,11) ^ k2_ror(e,25);
        uint32_t ch = (e & f) ^ ((~e) & g);
        uint32_t t1 = h + S1 + ch + K[i] + w[i];
        uint32_t S0 = k2_ror(a,2) ^ k2_ror(a,13) ^ k2_ror(a,22);
        uint32_t maj = (a & b) ^ (a & cc) ^ (b & cc);
        uint32_t t2 = S0 + maj;
        h = g; g = f; f = e; e = d + t1; d = cc; cc = b; b = a; a = t1 + t2;
    }
    c->h[0]+=a; c->h[1]+=b; c->h[2]+=cc; c->h[3]+=d; c->h[4]+=e; c->h[5]+=f; c->h[6]+=g; c->h[7]+=h;
}

static void k2_sha256(const unsigned char *data, size_t n, unsigned char out[32]) {
    K2Sha c;
    c.h[0]=0x6a09e667; c.h[1]=0xbb67ae85; c.h[2]=0x3c6ef372; c.h[3]=0xa54ff53a;
    c.h[4]=0x510e527f; c.h[5]=0x9b05688c; c.h[6]=0x1f83d9ab; c.h[7]=0x5be0cd19;
    c.bits = 0; c.len = 0;
    while (n > 0) {
        size_t take = 64 - c.len;
        if (take > n) take = n;
        memcpy(c.buf + c.len, data, take);
        c.len += take; data += take; n -= take; c.bits += (uint64_t) take * 8;
        if (c.len == 64) { k2_sha_block(&c, c.buf); c.len = 0; }
    }
    unsigned char pad = 0x80;
    c.buf[c.len++] = pad;
    if (c.len > 56) {
        while (c.len < 64) c.buf[c.len++] = 0;
        k2_sha_block(&c, c.buf); c.len = 0;
    }
    while (c.len < 56) c.buf[c.len++] = 0;
    for (int i = 0; i < 8; i++) c.buf[56 + i] = (unsigned char) (c.bits >> (56 - i * 8));
    k2_sha_block(&c, c.buf);
    for (int i = 0; i < 8; i++) {
        out[i*4] = (unsigned char) (c.h[i] >> 24);
        out[i*4+1] = (unsigned char) (c.h[i] >> 16);
        out[i*4+2] = (unsigned char) (c.h[i] >> 8);
        out[i*4+3] = (unsigned char) c.h[i];
    }
}

/* ---- base64 ---- */
static int k2_b64_val(unsigned char c) {
    if (c >= 'A' && c <= 'Z') return c - 'A';
    if (c >= 'a' && c <= 'z') return c - 'a' + 26;
    if (c >= '0' && c <= '9') return c - '0' + 52;
    if (c == '+') return 62;
    if (c == '/') return 63;
    return -1;
}

static int k2_b64_decode(const char *in, size_t inlen, unsigned char *out, size_t outcap) {
    size_t o = 0;
    int acc = 0, bits = 0;
    for (size_t i = 0; i < inlen; i++) {
        unsigned char c = (unsigned char) in[i];
        if (c == '=') break;
        int v = k2_b64_val(c);
        if (v < 0) {
            if (c == '\r' || c == '\n' || c == ' ' || c == '\t') continue;
            return -1;
        }
        acc = (acc << 6) | v;
        bits += 6;
        if (bits >= 8) {
            bits -= 8;
            if (o >= outcap) return -1;
            out[o++] = (unsigned char) ((acc >> bits) & 0xff);
        }
    }
    return (int) o;
}

/* ---- 2048-bit modular exponentiation ---- */
#define K2_LIMBS 64

typedef struct { uint32_t w[K2_LIMBS]; } K2Big;

static void k2_from_be(K2Big *x, const unsigned char b[256]) {
    for (int i = 0; i < K2_LIMBS; i++) {
        int off = 256 - 4 * (i + 1);
        x->w[i] = ((uint32_t) b[off] << 24) | ((uint32_t) b[off+1] << 16) |
                  ((uint32_t) b[off+2] << 8) | (uint32_t) b[off+3];
    }
}

static void k2_to_be(const K2Big *x, unsigned char b[256]) {
    for (int i = 0; i < K2_LIMBS; i++) {
        int off = 256 - 4 * (i + 1);
        b[off] = (unsigned char) (x->w[i] >> 24);
        b[off+1] = (unsigned char) (x->w[i] >> 16);
        b[off+2] = (unsigned char) (x->w[i] >> 8);
        b[off+3] = (unsigned char) x->w[i];
    }
}

static int k2_cmp(const uint32_t *a, const uint32_t *b, int n) {
    for (int i = n - 1; i >= 0; i--) {
        if (a[i] != b[i]) return a[i] > b[i] ? 1 : -1;
    }
    return 0;
}

static void k2_sub_inplace(uint32_t *a, const uint32_t *b, int n) {
    uint64_t borrow = 0;
    for (int i = 0; i < n; i++) {
        uint64_t av = a[i];
        uint64_t bv = (uint64_t) b[i] + borrow;
        if (av >= bv) { a[i] = (uint32_t) (av - bv); borrow = 0; }
        else { a[i] = (uint32_t) ((1ULL << 32) + av - bv); borrow = 1; }
    }
}

static void k2_mul(const K2Big *a, const K2Big *b, uint32_t out[2 * K2_LIMBS]) {
    memset(out, 0, sizeof(uint32_t) * 2 * K2_LIMBS);
    for (int i = 0; i < K2_LIMBS; i++) {
        uint64_t carry = 0;
        uint64_t ai = a->w[i];
        if (ai == 0) continue;
        for (int j = 0; j < K2_LIMBS; j++) {
            uint64_t cur = (uint64_t) out[i + j] + ai * (uint64_t) b->w[j] + carry;
            out[i + j] = (uint32_t) cur;
            carry = cur >> 32;
        }
        int k = i + K2_LIMBS;
        while (carry != 0 && k < 2 * K2_LIMBS) {
            uint64_t cur = (uint64_t) out[k] + carry;
            out[k] = (uint32_t) cur;
            carry = cur >> 32;
            k++;
        }
    }
}

static void k2_mod(uint32_t x[2 * K2_LIMBS], const K2Big *mod, K2Big *out) {
    uint32_t rem[K2_LIMBS + 1];
    memset(rem, 0, sizeof(rem));
    for (int bit = 4095; bit >= 0; bit--) {
        uint32_t carry = (x[bit >> 5] >> (bit & 31)) & 1u;
        for (int i = 0; i <= K2_LIMBS; i++) {
            uint32_t v = rem[i];
            rem[i] = (v << 1) | carry;
            carry = v >> 31;
        }
        if (rem[K2_LIMBS] != 0 || k2_cmp(rem, mod->w, K2_LIMBS) >= 0) {
            k2_sub_inplace(rem, mod->w, K2_LIMBS);
            rem[K2_LIMBS] = 0;
        }
    }
    memcpy(out->w, rem, sizeof(uint32_t) * K2_LIMBS);
}

static void k2_modmul(const K2Big *a, const K2Big *b, const K2Big *mod, K2Big *out) {
    uint32_t prod[2 * K2_LIMBS];
    k2_mul(a, b, prod);
    k2_mod(prod, mod, out);
}

static int k2_rsa_verify(const unsigned char *msg, size_t mlen, const unsigned char *sig) {
    unsigned char mod_bytes[256], exp_bytes[3];
    for (int i = 0; i < 256; i++) mod_bytes[i] = (unsigned char) (K2_N_OBF[i] ^ 0xA5);
    for (int i = 0; i < 3; i++) exp_bytes[i] = (unsigned char) (K2_E_OBF[i] ^ 0xA5);
    K2Big mod, base, res;
    k2_from_be(&mod, mod_bytes);
    k2_from_be(&base, sig);
    memset(&res, 0, sizeof(res));
    res.w[0] = 1;
    uint32_t e = ((uint32_t) exp_bytes[0] << 16) | ((uint32_t) exp_bytes[1] << 8) | exp_bytes[2];
    int top = 31;
    while (top > 0 && ((e >> top) & 1u) == 0) top--;
    for (int bit = top; bit >= 0; bit--) {
        K2Big sq;
        k2_modmul(&res, &res, &mod, &sq);
        res = sq;
        if ((e >> bit) & 1u) {
            K2Big mul;
            k2_modmul(&res, &base, &mod, &mul);
            res = mul;
        }
    }
    unsigned char out[256];
    k2_to_be(&res, out);
    unsigned char hash[32];
    k2_sha256(msg, mlen, hash);
    static const unsigned char DI[19] = {
        0x30,0x31,0x30,0x0d,0x06,0x09,0x60,0x86,0x48,0x01,
        0x65,0x03,0x04,0x02,0x01,0x05,0x00,0x04,0x20
    };
    unsigned char expect[256];
    memset(expect, 0, sizeof(expect));
    expect[0] = 0x00; expect[1] = 0x01;
    int ps = 256 - 3 - (int) sizeof(DI) - 32;
    memset(expect + 2, 0xff, (size_t) ps);
    expect[2 + ps] = 0x00;
    memcpy(expect + 3 + ps, DI, sizeof(DI));
    memcpy(expect + 3 + ps + sizeof(DI), hash, 32);
    unsigned char diff = 0;
    for (int i = 0; i < 256; i++) diff |= (unsigned char) (out[i] ^ expect[i]);
    memset(mod_bytes, 0, sizeof(mod_bytes));
    memset(exp_bytes, 0, sizeof(exp_bytes));
    return diff == 0;
}

static int k2_parse_ll(const char *p, size_t len, long long *out) {
    if (len == 0 || len > 18) return 0;
    long long v = 0;
    for (size_t i = 0; i < len; i++) {
        if (p[i] < '0' || p[i] > '9') return 0;
        v = v * 10 + (p[i] - '0');
    }
    *out = v;
    return 1;
}

static int k2_hex_eq(const char *a, const char *b, size_t n) {
    unsigned char r = 0;
    for (size_t i = 0; i < n; i++) r |= (unsigned char) (a[i] ^ b[i]);
    return r == 0;
}

/* Parse vendor V2 response, verify nonce/time/RSA; writes biz (excluding n/core/ts/sign) to out. */
static int v2_verify_response(const char *raw, const char *user, const char *app, const char *card,
                              const char *nonce, long long now_sec, char *out, size_t outcap) {
    if (!raw || !user || !app || !card || !nonce) return 0;
    size_t nlen = strlen(nonce);
    if (nlen != 32) return 0;
    const char *sigpos = strstr(raw, "|sign=");
    if (!sigpos) return 0;
    size_t body_len = (size_t) (sigpos - raw);
    long long last = -1;
    for (size_t i = 0; i < body_len; i++) if (raw[i] == '|') last = (long long) i;
    if (last < 0) return 0;
    const char *ts_ptr = raw + last + 1;
    size_t ts_len = body_len - (size_t) last - 1;
    long long server_ts = 0;
    if (!k2_parse_ll(ts_ptr, ts_len, &server_ts)) return 0;
    size_t data_end = (size_t) last;
    const char *n_ptr = NULL;
    size_t nl = 0;
    while (data_end > 0) {
        long long p = (long long) data_end - 1;
        while (p >= 0 && raw[p] != '|') p--;
        if (p < 0) break;
        size_t seg_start = (size_t) p + 1;
        size_t seg_len = data_end - seg_start;
        if (seg_len >= 5 && memcmp(raw + seg_start, "core=", 5) == 0) {
            data_end = (size_t) p;
            continue;
        }
        if (!n_ptr && seg_len >= 2 && memcmp(raw + seg_start, "n=", 2) == 0) {
            n_ptr = raw + seg_start + 2;
            nl = seg_len - 2;
            data_end = (size_t) p;
            continue;
        }
        break;
    }
    if (!n_ptr || nl != nlen || !k2_hex_eq(n_ptr, nonce, nlen)) return 0;
    long long diff = now_sec - server_ts;
    if (diff < 0) diff = -diff;
    if (diff > 600) return 0;
    const char *rsamark = strstr(sigpos, "|rsa=");
    if (!rsamark) return 0;
    const char *sp = rsamark + 5;
    size_t sl = strlen(sp);
    while (sl > 0 && (sp[sl-1] == '\r' || sp[sl-1] == '\n' || sp[sl-1] == ' ' || sp[sl-1] == '\t')) sl--;
    unsigned char sigbuf[256];
    int dl = k2_b64_decode(sp, sl, sigbuf, sizeof(sigbuf));
    if (dl != 256) return 0;
    size_t ul = strlen(user), al = strlen(app), cl = strlen(card);
    size_t data_len = (size_t) last;
    size_t msglen = ul + al + cl + data_len + ts_len + 4;
    char *msg = (char *) malloc(msglen + 1);
    if (!msg) return 0;
    size_t off = 0;
    memcpy(msg + off, user, ul); off += ul; msg[off++] = '|';
    memcpy(msg + off, app, al); off += al; msg[off++] = '|';
    memcpy(msg + off, card, cl); off += cl; msg[off++] = '|';
    memcpy(msg + off, raw, data_len); off += data_len; msg[off++] = '|';
    memcpy(msg + off, ts_ptr, ts_len); off += ts_len;
    int ok = k2_rsa_verify((const unsigned char *) msg, off, sigbuf);
    free(msg);
    memset(sigbuf, 0, sizeof(sigbuf));
    if (!ok) return 0;
    size_t biz_len = data_end;
    if (biz_len >= outcap) biz_len = outcap - 1;
    memcpy(out, raw, biz_len);
    out[biz_len] = 0;
    return 1;
}
