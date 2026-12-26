// ptrace utility functions

#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <errno.h>
#include <unistd.h>
#include <sys/ptrace.h>
#include <sys/wait.h>
#include <sys/mman.h>
#if defined(ARCH_ARM64)
#include <sys/uio.h>
#include <asm/ptrace.h>
#include <linux/elf.h>
#else
#include <sys/user.h>
#endif
#include <android/log.h>

#define LOG_TAG "GhostLocPtrace"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

#include "injector.h"

// Attach to target process
int attach_process(pid_t pid) {
    if (ptrace(PTRACE_ATTACH, pid, NULL, NULL) < 0) {
        LOGE("PTRACE_ATTACH failed: %s", strerror(errno));
        return -1;
    }
    return wait_for_stop(pid);
}

// Detach from target
int detach_process(pid_t pid) {
    if (ptrace(PTRACE_DETACH, pid, NULL, NULL) < 0) {
        LOGE("PTRACE_DETACH failed: %s", strerror(errno));
        return -1;
    }
    return 0;
}

// Wait for process to stop
int wait_for_stop(pid_t pid) {
    int status;
    pid_t result = waitpid(pid, &status, 0);
    if (result < 0) {
        LOGE("waitpid failed: %s", strerror(errno));
        return -1;
    }
    
    if (WIFSTOPPED(status)) {
        LOGI("Process stopped by signal %d", WSTOPSIG(status));
        return 0;
    }
    
    if (WIFEXITED(status)) {
        LOGE("Process exited with code %d", WEXITSTATUS(status));
        return -1;
    }
    
    if (WIFSIGNALED(status)) {
        LOGE("Process killed by signal %d", WTERMSIG(status));
        return -1;
    }
    
    return -1;
}

// Continue execution
int continue_process(pid_t pid) {
    if (ptrace(PTRACE_CONT, pid, NULL, NULL) < 0) {
        LOGE("PTRACE_CONT failed: %s", strerror(errno));
        return -1;
    }
    return 0;
}

// Single step
int single_step(pid_t pid) {
    if (ptrace(PTRACE_SINGLESTEP, pid, NULL, NULL) < 0) {
        LOGE("PTRACE_SINGLESTEP failed: %s", strerror(errno));
        return -1;
    }
    return wait_for_stop(pid);
}

// Get registers
int get_regs(pid_t pid, reg_context_t* regs) {
#ifdef ARCH_ARM64
    struct user_pt_regs pt_regs;
    struct iovec io = {
        .iov_base = &pt_regs,
        .iov_len = sizeof(pt_regs)
    };
    if (ptrace(PTRACE_GETREGSET, pid, NT_PRSTATUS, &io) < 0) {
        LOGE("PTRACE_GETREGSET failed: %s", strerror(errno));
        return -1;
    }
    memcpy(regs->x, pt_regs.regs, sizeof(regs->x));
    regs->sp = pt_regs.sp;
    regs->pc = pt_regs.pc;
    return 0;
#elif defined(ARCH_ARM)
    struct user_regs regs32;
    if (ptrace(PTRACE_GETREGS, pid, NULL, &regs32) < 0) {
        LOGE("PTRACE_GETREGS failed: %s", strerror(errno));
        return -1;
    }
    // Convert to our format
    memcpy(regs->r, &regs32.uregs[0], sizeof(regs->r));
    regs->sp = regs32.uregs[13];
    regs->lr = regs32.uregs[14];
    regs->pc = regs32.uregs[15];
    return 0;
#else
    LOGE("get_regs not implemented for this architecture");
    return -1;
#endif
}

// Set registers
int set_regs(pid_t pid, const reg_context_t* regs) {
#ifdef ARCH_ARM64
    struct user_pt_regs pt_regs;
    struct iovec io = {
        .iov_base = &pt_regs,
        .iov_len = sizeof(pt_regs)
    };
    memcpy(pt_regs.regs, regs->x, sizeof(pt_regs.regs));
    pt_regs.sp = regs->sp;
    pt_regs.pc = regs->pc;
    if (ptrace(PTRACE_SETREGSET, pid, NT_PRSTATUS, &io) < 0) {
        LOGE("PTRACE_SETREGSET failed: %s", strerror(errno));
        return -1;
    }
    return 0;
#elif defined(ARCH_ARM)
    struct user_regs regs32;
    memcpy(&regs32.uregs[0], regs->r, sizeof(regs->r));
    regs32.uregs[13] = regs->sp;
    regs32.uregs[14] = regs->lr;
    regs32.uregs[15] = regs->pc;
    if (ptrace(PTRACE_SETREGS, pid, NULL, &regs32) < 0) {
        LOGE("PTRACE_SETREGS failed: %s", strerror(errno));
        return -1;
    }
    return 0;
#else
    LOGE("set_regs not implemented for this architecture");
    return -1;
#endif
}

// Read memory from target
int remote_read(pid_t pid, void* local_buf, void* remote_addr, size_t size) {
    long word;
    size_t i;
    
    for (i = 0; i < size; i += sizeof(long)) {
        word = ptrace(PTRACE_PEEKDATA, pid, (char*)remote_addr + i, NULL);
        if (word < 0 && errno) {
            LOGE("PTRACE_PEEKDATA failed at %p: %s", (char*)remote_addr + i, strerror(errno));
            return -1;
        }
        memcpy((char*)local_buf + i, &word, sizeof(long));
    }
    return 0;
}

// Write memory to target
int remote_write(pid_t pid, void* remote_addr, const void* local_data, size_t size) {
    long word;
    size_t i;
    
    for (i = 0; i < size; i += sizeof(long)) {
        memcpy(&word, (char*)local_data + i, sizeof(long));
        if (ptrace(PTRACE_POKEDATA, pid, (char*)remote_addr + i, word) < 0) {
            LOGE("PTRACE_POKEDATA failed at %p: %s", (char*)remote_addr + i, strerror(errno));
            return -1;
        }
    }
    return 0;
}

// Allocate memory in target (via remote mmap)
void* remote_mmap(pid_t pid, size_t size, int prot) {
    // This requires calling mmap in the target process
    // Implemented in remote_call.c
    LOGI("remote_mmap not yet implemented");
    return NULL;
}

// Free remote memory
int remote_munmap(pid_t pid, void* addr, size_t size) {
    LOGI("remote_munmap not yet implemented");
    return -1;
}
