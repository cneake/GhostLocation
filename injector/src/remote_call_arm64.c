// ARM64 Remote Call Implementation - Complete
// Executes function in target process and captures return value

#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <errno.h>
#include <unistd.h>
#include <sys/ptrace.h>
#include <sys/mman.h>
#include <sys/wait.h>
#include <sys/uio.h>
#include <android/log.h>
#include <elf.h>
#include <asm/ptrace.h>
#include <dlfcn.h>

#define LOG_TAG "GhostLocRemote64"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

#include "injector.h"

#ifdef ARCH_ARM64

// ARM64 register indices
#define REG_X0  0
#define REG_X1  1
#define REG_X2  2
#define REG_X3  3
#define REG_X4  4
#define REG_X5  5
#define REG_X6  6
#define REG_X7  7
#define REG_X8  8
#define REG_LR  30
#define REG_SP  31
#define REG_PC  32

// ARM64 syscall instruction: svc #0
#define ARM64_SVC 0xd4000001

// Remote mmap using injected syscall
// Allocates memory in target process
void* remote_mmap_syscall(pid_t pid, size_t size, int prot) {
    reg_context_t regs, saved_regs;
    
    // Save registers
    if (get_regs(pid, &saved_regs) < 0) {
        return NULL;
    }
    memcpy(&regs, &saved_regs, sizeof(regs));
    
    // Find executable region for syscall code
    char maps_path[256];
    snprintf(maps_path, sizeof(maps_path), "/proc/%d/maps", pid);
    
    FILE* fp = fopen(maps_path, "r");
    if (!fp) return NULL;
    
    unsigned long exe_base = 0;
    char line[512];
    while (fgets(line, sizeof(line), fp)) {
        if (strstr(line, "r-xp") && strstr(line, "/system/lib64/libc.so")) {
            sscanf(line, "%lx-", &exe_base);
            break;
        }
    }
    fclose(fp);
    
    if (!exe_base) {
        LOGE("Cannot find libc for code injection");
        return NULL;
    }
    
    // Build syscall code at end of page
    // mmap2 syscall: x8=222, x0=addr, x1=len, x2=prot, x3=flags, x4=fd, x5=offset
    unsigned long code_addr = exe_base + 0x1000 - 0x100; // Near end of first page
    
    uint32_t syscall_code[] = {
        0xd2800bc8,  // mov x8, #222 (mmap2 syscall)
        0xd2800000,  // mov x0, #0 (addr = NULL, let kernel choose)
        0xd2800001,  // mov x1, #0 (len, will be patched)
        0xd2800002,  // mov x2, #0 (prot, will be patched)
        0xd2800443,  // mov x3, #0x22 (flags = MAP_PRIVATE|MAP_ANONYMOUS)
        0x92800004,  // mov x4, #-1 (fd)
        0xd2800005,  // mov x5, #0 (offset)
        0xd4000001,  // svc #0
        0xd65f03c0,  // ret
    };
    
    // Patch len and prot
    // mov immediate encoding: 16-bit value shifted by 0/16/32/48
    // For simplicity, assume size and prot fit in 16 bits
    syscall_code[2] = 0xd2800000 | ((size & 0xffff) << 5);   // mov x1, #size
    syscall_code[3] = 0xd2800000 | ((prot & 0xffff) << 5);   // mov x2, #prot
    
    // Save original code
    uint32_t saved_code[9];
    if (remote_read(pid, saved_code, (void*)code_addr, sizeof(saved_code)) < 0) {
        return NULL;
    }
    
    // Write syscall code
    if (remote_write(pid, (void*)code_addr, syscall_code, sizeof(syscall_code)) < 0) {
        return NULL;
    }
    
    // Set PC to syscall code
    regs.pc = code_addr;
    regs.x[30] = code_addr + sizeof(syscall_code) - 4; // Return to ret instruction
    
    if (set_regs(pid, &regs) < 0) {
        remote_write(pid, (void*)code_addr, saved_code, sizeof(saved_code));
        return NULL;
    }
    
    // Execute syscall
    if (ptrace(PTRACE_CONT, pid, NULL, NULL) < 0) {
        LOGE("PTRACE_CONT failed: %s", strerror(errno));
        set_regs(pid, &saved_regs);
        remote_write(pid, (void*)code_addr, saved_code, sizeof(saved_code));
        return NULL;
    }
    
    // Wait for completion
    int status;
    if (waitpid(pid, &status, 0) < 0) {
        LOGE("waitpid failed");
        set_regs(pid, &saved_regs);
        remote_write(pid, (void*)code_addr, saved_code, sizeof(saved_code));
        return NULL;
    }
    
    // Read result (mmap returns address in x0)
    if (get_regs(pid, &regs) < 0) {
        set_regs(pid, &saved_regs);
        remote_write(pid, (void*)code_addr, saved_code, sizeof(saved_code));
        return NULL;
    }
    
    void* result = (void*)regs.x[REG_X0];
    
    // Restore
    set_regs(pid, &saved_regs);
    remote_write(pid, (void*)code_addr, saved_code, sizeof(saved_code));
    
    if ((unsigned long)result >= (unsigned long)-4096) {
        LOGE("mmap failed: %p", result);
        return NULL;
    }
    
    LOGI("remote_mmap: allocated %zu bytes at %p", size, result);
    return result;
}

// Execute function in target with proper return value capture
int remote_call_execute(pid_t pid, void* func_addr, uint64_t* args, int arg_count, 
                        uint64_t* result, int timeout_ms) {
    reg_context_t regs, saved_regs;
    
    // Save registers
    if (get_regs(pid, &saved_regs) < 0) {
        return -1;
    }
    memcpy(&regs, &saved_regs, sizeof(regs));
    
    // Set up arguments (x0-x7)
    for (int i = 0; i < arg_count && i < 8; i++) {
        regs.x[i] = args[i];
    }
    
    // Set PC to function
    regs.pc = (uint64_t)func_addr;
    
    // Find a trap address (invalid) for return
    // We'll single-step and watch for PC change
    // Simpler: set LR to a known invalid address and catch SIGSEGV
    
    // For now, use single-step approach
    // Set LR to current PC (will cause loop, we detect it)
    regs.x[30] = (uint64_t)func_addr;
    
    if (set_regs(pid, &regs) < 0) {
        return -1;
    }
    
    // Single step through function
    int steps = 0;
    const int max_steps = 10000;
    
    while (steps < max_steps) {
        if (ptrace(PTRACE_SINGLESTEP, pid, NULL, NULL) < 0) {
            LOGE("PTRACE_SINGLESTEP failed: %s", strerror(errno));
            set_regs(pid, &saved_regs);
            return -1;
        }
        
        int status;
        if (waitpid(pid, &status, 0) < 0) {
            LOGE("waitpid failed");
            set_regs(pid, &saved_regs);
            return -1;
        }
        
        if (WIFEXITED(status)) {
            LOGE("Process exited during call");
            return -1;
        }
        
        if (WIFSIGNALED(status)) {
            LOGE("Process killed by signal %d", WTERMSIG(status));
            set_regs(pid, &saved_regs);
            return -1;
        }
        
        if (WIFSTOPPED(status)) {
            int sig = WSTOPSIG(status);
            
            // Read current PC
            if (get_regs(pid, &regs) < 0) {
                set_regs(pid, &saved_regs);
                return -1;
            }
            
            // Check if we've returned (PC outside function)
            // Heuristic: if we're at the original LR or far from function
            if (regs.pc == saved_regs.x[30] || 
                (regs.pc < (uint64_t)func_addr - 0x10000 || 
                 regs.pc > (uint64_t)func_addr + 0x10000)) {
                // Function has returned
                if (result) {
                    *result = regs.x[REG_X0];  // Return value in x0
                }
                break;
            }
            
            if (sig != SIGTRAP) {
                LOGE("Unexpected signal %d at step %d", sig, steps);
                // Continue anyway
            }
        }
        
        steps++;
    }
    
    if (steps >= max_steps) {
        LOGE("Function call exceeded max steps");
        set_regs(pid, &saved_regs);
        return -1;
    }
    
    LOGI("remote_call executed %d steps, result=%lx", steps, result ? *result : 0);
    
    // Restore original registers
    set_regs(pid, &saved_regs);
    
    return 0;
}

// High-level: inject SO using dlopen
int inject_so_dlopen_complete(pid_t pid, const char* so_path) {
    LOGI("Injecting %s via dlopen...", so_path);
    
    // Find dlopen
    void* dlopen_addr = find_remote_func(pid, "libdl.so", "dlopen");
    if (!dlopen_addr) {
        // Try linker
        dlopen_addr = find_remote_func(pid, "/system/bin/linker64", "__dl_dlopen");
    }
    if (!dlopen_addr) {
        LOGE("Cannot find dlopen");
        return -1;
    }
    
    // Allocate memory for path
    size_t path_len = strlen(so_path) + 1;
    void* path_addr = remote_mmap_syscall(pid, path_len, PROT_READ | PROT_WRITE);
    if (!path_addr) {
        LOGE("Failed to allocate memory for path");
        return -1;
    }
    
    // Write path
    if (remote_write(pid, path_addr, so_path, path_len) < 0) {
        LOGE("Failed to write path");
        return -1;
    }
    
    // Call dlopen(path, RTLD_NOW)
    uint64_t args[2];
    args[0] = (uint64_t)path_addr;
    args[1] = RTLD_NOW;
    
    uint64_t handle;
    int ret = remote_call_execute(pid, dlopen_addr, args, 2, &handle, 5000);
    
    if (ret < 0) {
        LOGE("dlopen call failed");
        return -1;
    }
    
    if (handle == 0) {
        LOGE("dlopen returned NULL (SO load failed)");
        return -1;
    }
    
    LOGI("SO loaded at handle %lx", handle);
    
    // Note: We don't munmap the path buffer - it's needed by the SO
    // The SO will remain loaded until target exits
    
    return 0;
}

#else // Not ARM64

void* remote_mmap_syscall(pid_t pid, size_t size, int prot) {
    LOGE("remote_mmap_syscall not implemented for this architecture");
    return NULL;
}

int remote_call_execute(pid_t pid, void* func_addr, uint64_t* args, int arg_count,
                        uint64_t* result, int timeout_ms) {
    LOGE("remote_call_execute not implemented for this architecture");
    return -1;
}

int inject_so_dlopen_complete(pid_t pid, const char* so_path) {
    LOGE("inject_so_dlopen_complete not implemented for this architecture");
    return -1;
}

#endif
