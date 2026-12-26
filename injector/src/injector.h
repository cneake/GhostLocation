// GhostLocation Injector - Header

#ifndef GHOSTLOC_INJECTOR_H
#define GHOSTLOC_INJECTOR_H

#include <sys/types.h>
#include <stdint.h>

// Architecture detection (only if not already defined via command line)
#if !defined(ARCH_ARM64) && defined(__aarch64__)
    #define ARCH_ARM64
#elif !defined(ARCH_ARM) && defined(__arm__)
    #define ARCH_ARM
#elif !defined(ARCH_X86_64) && defined(__x86_64__)
    #define ARCH_X86_64
#elif !defined(ARCH_X86) && defined(__i386__)
    #define ARCH_X86
#endif

// ptrace utilities
int attach_process(pid_t pid);
int detach_process(pid_t pid);
int wait_for_stop(pid_t pid);

// Remote memory operations
void* remote_mmap(pid_t pid, size_t size, int prot);
int remote_munmap(pid_t pid, void* addr, size_t size);
int remote_write(pid_t pid, void* remote_addr, const void* local_data, size_t size);
int remote_read(pid_t pid, void* local_buf, void* remote_addr, size_t size);

// Find function symbol in target process
void* find_remote_func(pid_t pid, const char* module, const char* func);

// Remote function call
// Architecture-specific implementations in remote_call.c
#ifdef ARCH_ARM64
    typedef struct {
        uint64_t x[31];  // x0-x30
        uint64_t sp;
        uint64_t pc;
    } reg_context_t;
#elif defined(ARCH_ARM)
    typedef struct {
        uint32_t r[13];  // r0-r12
        uint32_t sp;
        uint32_t lr;
        uint32_t pc;
    } reg_context_t;
#else
    // x86/x64 - simplified
    typedef struct {
        unsigned long regs[16];
    } reg_context_t;
#endif

int get_regs(pid_t pid, reg_context_t* regs);
int set_regs(pid_t pid, const reg_context_t* regs);
int remote_call(pid_t pid, void* func_addr, uint64_t* args, int arg_count, uint64_t* result);

// SO loading
int inject_so_dlopen(pid_t pid, const char* so_path);
int inject_so_direct(pid_t pid, const char* so_path, void* load_addr);

#endif // GHOSTLOC_INJECTOR_H
