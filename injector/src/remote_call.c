// Remote function call implementation - common (architecture-independent)
// Architecture-specific implementations live in remote_call_arm64.c

#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <errno.h>
#include <unistd.h>
#include <sys/ptrace.h>
#include <sys/mman.h>
#include <sys/wait.h>
#include <android/log.h>
#include <elf.h>
#include <link.h>
#include <dlfcn.h>

#define LOG_TAG "GhostLocRemote"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

#include "injector.h"

// Find function in target process by name
// Parses /proc/pid/maps and calculates offset from local symbol
void* find_remote_func(pid_t pid, const char* module, const char* func) {
    // Get local function address
    void* local_addr = dlsym(RTLD_DEFAULT, func);
    if (!local_addr) {
        // Try from specific module
        void* handle = dlopen(module, RTLD_NOW);
        if (handle) {
            local_addr = dlsym(handle, func);
            dlclose(handle);
        }
    }

    if (!local_addr) {
        LOGE("Cannot find %s locally", func);
        return NULL;
    }

    // Get local module base
    char local_maps[256];
    snprintf(local_maps, sizeof(local_maps), "/proc/%d/maps", getpid());

    FILE* fp = fopen(local_maps, "r");
    if (!fp) return NULL;

    unsigned long local_base = 0;
    char line[512];
    while (fgets(line, sizeof(line), fp)) {
        if (strstr(line, module) && strstr(line, "r-xp")) {
            sscanf(line, "%lx-", &local_base);
            break;
        }
    }
    fclose(fp);

    if (!local_base) {
        LOGE("Cannot find local base for %s", module);
        return NULL;
    }

    unsigned long offset = (unsigned long)local_addr - local_base;

    // Get remote module base
    char remote_maps[256];
    snprintf(remote_maps, sizeof(remote_maps), "/proc/%d/maps", pid);

    fp = fopen(remote_maps, "r");
    if (!fp) return NULL;

    unsigned long remote_base = 0;
    while (fgets(line, sizeof(line), fp)) {
        if (strstr(line, module) && strstr(line, "r-xp")) {
            sscanf(line, "%lx-", &remote_base);
            break;
        }
    }
    fclose(fp);

    if (!remote_base) {
        LOGE("Cannot find remote base for %s", module);
        return NULL;
    }

    void* remote_addr = (void*)(remote_base + offset);
    LOGI("%s @ local:%p remote:%p (base:%lx->%lx, off:%lx)",
         func, local_addr, remote_addr, local_base, remote_base, offset);

    return remote_addr;
}

// High-level: inject SO and call dlopen (deprecated on ARM64)
// ARM64 uses inject_so_dlopen_complete() from remote_call_arm64.c instead.
int inject_so_and_call_dlopen(pid_t pid, const char* so_path) {
    LOGI("inject_so_and_call_dlopen: deprecated, use inject_so_dlopen_complete");
    (void)pid; (void)so_path;
    return -1;
}
