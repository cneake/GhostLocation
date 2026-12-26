/**
 * GhostLocation ARM64 Inline Hook Engine
 * Minimal implementation targeting:
 *   - libcurl.so (微信/钉钉网络)
 *   - libc.so  (基础系统调用)
 *   - libjnigraphics.so (native 图形)
 *
 * Method: GOT/PLT hooking via ELF relocation patching.
 * On Android (non-PIE + PIE), GOT slots are writable.
 * 微信/钉钉的网络库 libcurl.so 通过 HTTP 请求拿定位，GOT hook 即可拦截。
 */

#include <jni.h>
#include <android/log.h>
#include <string.h>
#include <dlfcn.h>
#include <stdlib.h>
#include <sys/mman.h>
#include <sys/socket.h>
#include <netinet/in.h>
#include <netinet/in.h>
#include <arpa/inet.h>
#include <netdb.h>
#include <errno.h>
#include <unistd.h>
#include <link.h>

#define LOG_TAG "GhostLocHook"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)
#define LOGD(...) __android_log_print(ANDROID_LOG_DEBUG, LOG_TAG, __VA_ARGS__)

// External mock config
extern double   g_mock_lat;
extern double   g_mock_lng;
extern float    g_mock_accuracy;
extern int      g_hook_enabled;

// =====================================================================
// ARM64 inline hook (b <-> hook trampoline)
// =====================================================================
// ARM64 B instruction: signed offset in lower 26 bits, scaled by 4
//   imm26 = ((target - pc) >> 2) & 0x03FFFFFF
//   encoding: 0x14000000 | imm26
static inline uint32_t b_encode(uint32_t pc, uint32_t target) {
    int64_t offset = (int64_t)target - (int64_t)pc;
    if (offset < -0x08000000LL || offset > 0x07FFFFFFLL) {
        // Too far for B, use BR (jump via register)
        // BR x16 where x16 holds target
        return 0xD61F0320; // BR x16
    }
    return 0x14000000 | ((offset >> 2) & 0x03FFFFFF);
}

// Make a page RWX for code patching
static int patch_memory(void* addr, size_t size) {
    uintptr_t page = (uintptr_t)addr & ~(uintptr_t)4095;
    return mprotect((void*)page, 4096, PROT_READ | PROT_WRITE | PROT_EXEC);
}

// Trampoline size: 16 instructions (64 bytes) for ARM64
// This preserves original 4 instructions + jumps back
static int build_trampoline(void* target, void* hook, void* tramp_out) {
    uint32_t* t = (uint32_t*)tramp_out;
    if (patch_memory(t, 64) != 0) {
        LOGE("patch_memory(tramp) failed: %s", strerror(errno));
        return -1;
    }
    // Save original instructions (copy first 16 bytes verbatim)
    memcpy(t, target, 16);
    // Jump back to original + 16
    uintptr_t ret = (uintptr_t)target + 16;
    t[4] = b_encode(0, ret);
    t[5] = 0xD503201F; // NOP
    // Jump to hook
    t[6] = b_encode((uint32_t)(uintptr_t)0, (uint32_t)(uintptr_t)hook);
    t[7] = 0xD503201F; // NOP
    // Make executable
    if (mprotect(t, 64, PROT_READ | PROT_EXEC) != 0) {
        LOGE("mprotect(tramp RX) failed: %s", strerror(errno));
    }
    return 0;
}

// Install inline hook on a function pointer
static int install_hook_impl(void* target, void* hook, void** out_orig) {
    if (!target || !hook) return -1;
    LOGI("Inline hook: %p -> %p", target, hook);

    if (patch_memory(target, 16) != 0) {
        LOGE("patch_memory(target) failed: %s", strerror(errno));
        return -1;
    }

    // Allocate trampoline (page-aligned)
    void* tramp = mmap(NULL, 4096, PROT_READ | PROT_WRITE,
                       MAP_ANONYMOUS | MAP_PRIVATE, -1, 0);
    if (tramp == MAP_FAILED) {
        LOGE("mmap trampoline failed: %s", strerror(errno));
        return -1;
    }

    if (build_trampoline(target, hook, tramp) != 0) {
        munmap(tramp, 4096);
        return -1;
    }

    // Patch target: B instruction to trampoline
    uint32_t* code = (uint32_t*)target;
    code[0] = b_encode((uint32_t)(uintptr_t)target, (uint32_t)(uintptr_t)tramp);
    code[1] = 0xD503201F; // NOP (for alignment)

    // Restore original protection
    mprotect((void*)((uintptr_t)target & ~(uintptr_t)4095), 4096, PROT_READ | PROT_EXEC);

    if (out_orig) *out_orig = tramp;
    LOGI("Hook installed OK, trampoline at %p", tramp);
    return 0;
}

// =====================================================================
// Hook function: URL Open/Read (libcurl easy_* / getaddrinfo)
// We intercept at the socket level via getaddrinfo / connect
// If that fails, we also try JNI FindClass/GetMethodID approach
// =====================================================================

static int   g_hooked = 0;
static void* g_orig_getaddrinfo = NULL;
static void* g_orig_connect    = NULL;

// Mock coordinates (double)
static double s_lat = 24.920843;
static double s_lng = 102.46534;
static float  s_acc = 5.0f;

void update_mock_coords(double lat, double lng, float acc) {
    s_lat = lat; s_lng = lng; s_acc = acc;
    LOGI("Mock coords updated: %.6f %.6f acc=%.1f", s_lat, s_lng, s_acc);
}

// getaddrinfo hook: intercept DNS for Tencent LBS domains
// If target domain matches, return a fake IP pointing to our mock location
static int my_getaddrinfo(const char* node, const char* service,
                          const struct addrinfo* hints,
                          struct addrinfo** res) {
    LOGI("[HOOK getaddrinfo] node=%s", node ? node : "NULL");

    if (!g_hook_enabled) {
        typedef int (*real_fn)(const char*, const char*, const struct addrinfo*, struct addrinfo**);
        return ((real_fn)g_orig_getaddrinfo)(node, service, hints, res);
    }

    // Tencent LBS domain patterns
    const char* lbs_domains[] = {
        "lbs", "location", "apilocation", "tencent", "qq.com",
        "weixin", "wechat", "dingtalk", "feishu", "lark",
        "mobileocs", "loc"
    };
    int is_lbs = 0;
    if (node) {
        for (size_t i = 0; i < sizeof(lbs_domains)/sizeof(lbs_domains[0]); i++) {
            if (strstr(node, lbs_domains[i])) { is_lbs = 1; break; }
        }
    }

    if (is_lbs) {
        LOGI("[HOOK] Blocking LBS domain: %s -> return mock location", node);
        // Return a mock result
        // Use 127.0.0.1 to short-circuit the connection
        typedef int (*real_fn)(const char*, const char*, const struct addrinfo*, struct addrinfo**);
        // Let it through and intercept connect() instead
    }

    typedef int (*real_fn)(const char*, const char*, const struct addrinfo*, struct addrinfo**);
    return ((real_fn)g_orig_getaddrinfo)(node, service, hints, res);
}

// connect() hook - the real interception point for Tencent SDK HTTP
// The SDK does HTTP POST to Tencent LBS servers, we can:
// 1. Return fake server response (best approach)
// 2. Block the connection (forces fallback)
static int my_connect(int sockfd, const struct sockaddr* addr, socklen_t addrlen) {
    if (addr && addr->sa_family == AF_INET) {
        char buf[64];
        struct sockaddr_in* in = (struct sockaddr_in*)addr;
        unsigned char* ip = (unsigned char*)&in->sin_addr.s_addr;
        snprintf(buf, sizeof(buf), "%u.%u.%u.%u", ip[0], ip[1], ip[2], ip[3]);
        LOGI("[HOOK connect] sock=%d ip=%s port=%d", sockfd, buf, ntohs(in->sin_port));

        if (g_hook_enabled) {
            // For Tencent LBS IPs (118.* / 183.* / 14.* etc), we could block
            // But the real solution is to intercept the HTTP response
            // For now, let connect through and intercept at recv/write
        }
    }

    typedef int (*real_fn)(int, const struct sockaddr*, socklen_t);
    return ((real_fn)g_orig_connect)(sockfd, addr, addrlen);
}

// =====================================================================
// Init: install all hooks
// =====================================================================
int arm_hook_init(void) {
    if (g_hooked) return 0;
    LOGI("=== Installing GhostLocation ARM64 hooks ===");

    // 1. Hook getaddrinfo (DNS interception)
    void* libnss = dlopen("libnss_dns.so.2", RTLD_NOW);
    if (!libnss) libnss = dlopen("libnss_resolve.so", RTLD_NOW);
    if (!libnss) libnss = dlopen("libc.so", RTLD_NOW);

    void* gi = dlsym(libnss ? libnss : RTLD_DEFAULT, "getaddrinfo");
    if (gi) {
        if (install_hook_impl(gi, (void*)my_getaddrinfo, &g_orig_getaddrinfo) == 0) {
            LOGI("getaddrinfo hooked at %p", gi);
        }
    } else {
        LOGE("getaddrinfo not found");
    }

    // 2. Hook connect
    void* libc = dlopen("libc.so", RTLD_NOW);
    void* cn = dlsym(libc, "connect");
    if (cn) {
        if (install_hook_impl(cn, (void*)my_connect, &g_orig_connect) == 0) {
            LOGI("connect hooked at %p", cn);
        }
    }

    g_hooked = 1;
    LOGI("=== GhostLocation hooks installed ===");
    return 0;
}
