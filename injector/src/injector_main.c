// GhostLocation Injector - ptrace-based process injection
// Runs within GhostLocation app, injects payload into target app

#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>
#include <errno.h>
#include <sys/ptrace.h>
#include <sys/wait.h>
#include <sys/mman.h>
#include <dirent.h>
#include <jni.h>
#include <android/log.h>

#define LOG_TAG "GhostLocInjector"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

#include "injector.h"

// Path to payload SO (must be accessible from target process)
#define PAYLOAD_SO_PATH "/data/local/tmp/libghostloc_payload.so"

// External functions from remote_call_arm64.c
extern void* remote_mmap_syscall(pid_t pid, size_t size, int prot);
extern int remote_call_execute(pid_t pid, void* func_addr, uint64_t* args, int arg_count,
                               uint64_t* result, int timeout_ms);
extern int inject_so_dlopen_complete(pid_t pid, const char* so_path);

// Find PID by package name using /proc
pid_t find_pid_by_package(const char* package_name) {
    // Try pidof first (fastest)
    char cmd[512];
    snprintf(cmd, sizeof(cmd), "pidof %s 2>/dev/null", package_name);
    
    FILE* fp = popen(cmd, "r");
    if (fp) {
        char line[64];
        if (fgets(line, sizeof(line), fp)) {
            pid_t pid = atoi(line);
            pclose(fp);
            if (pid > 0) {
                return pid;
            }
        }
        pclose(fp);
    }
    
    // Fallback: scan /proc
    DIR* proc_dir = opendir("/proc");
    if (!proc_dir) {
        LOGE("Cannot open /proc");
        return -1;
    }
    
    struct dirent* entry;
    while ((entry = readdir(proc_dir)) != NULL) {
        // Check if directory name is numeric (PID)
        char* endptr;
        pid_t pid = strtol(entry->d_name, &endptr, 10);
        if (*endptr != '\0') continue; // Not a number
        
        // Read cmdline
        char cmdline_path[256];
        snprintf(cmdline_path, sizeof(cmdline_path), "/proc/%d/cmdline", pid);
        
        FILE* fp = fopen(cmdline_path, "r");
        if (!fp) continue;
        
        char cmdline[256];
        size_t n = fread(cmdline, 1, sizeof(cmdline)-1, fp);
        fclose(fp);
        
        if (n > 0) {
            cmdline[n] = '\0';
            // cmdline may contain null bytes, compare first part
            if (strncmp(cmdline, package_name, strlen(package_name)) == 0) {
                closedir(proc_dir);
                return pid;
            }
        }
    }
    
    closedir(proc_dir);
    return -1;
}

// Check if target is a Zygote process (can't inject)
int is_zygote(pid_t pid) {
    char cmdline_path[256];
    snprintf(cmdline_path, sizeof(cmdline_path), "/proc/%d/cmdline", pid);
    
    FILE* fp = fopen(cmdline_path, "r");
    if (!fp) return 0;
    
    char cmdline[256];
    size_t n = fread(cmdline, 1, sizeof(cmdline)-1, fp);
    fclose(fp);
    
    if (n > 0) {
        cmdline[n] = '\0';
        return (strcmp(cmdline, "zygote") == 0 || 
                strcmp(cmdline, "zygote64") == 0);
    }
    
    return 0;
}



// Main injection flow
int inject_target(const char* package_name) {
    LOGI("========================================");
    LOGI("Starting injection for: %s", package_name);
    LOGI("========================================");
    
    // Find target PID
    pid_t pid = find_pid_by_package(package_name);
    if (pid < 0) {
        LOGE("Could not find PID for %s (is the app running?)", package_name);
        return -1;
    }
    LOGI("Target PID: %d", pid);
    
    // Safety check
    if (is_zygote(pid)) {
        LOGE("Refusing to inject zygote");
        return -1;
    }
    
    // Check if payload exists
    if (access(PAYLOAD_SO_PATH, F_OK) != 0) {
        LOGE("Payload not found at %s", PAYLOAD_SO_PATH);
        return -1;
    }
    
    // Attach
    if (attach_process(pid) < 0) {
        return -1;
    }
    
    // Inject payload using dlopen
    int ret = inject_so_dlopen_complete(pid, PAYLOAD_SO_PATH);
    
    // Detach
    detach_process(pid);
    
    if (ret == 0) {
        LOGI("Injection completed successfully!");
    } else {
        LOGE("Injection failed");
    }
    
    return ret;
}

// Entry point for command-line usage
int main(int argc, char** argv) {
    if (argc < 2) {
        printf("Usage: %s <package_name>\n", argv[0]);
        printf("Example: %s com.tencent.mm\n", argv[0]);
        return 1;
    }
    
    const char* target_package = argv[1];
    return inject_target(target_package);
}

// JNI entry point
JNIEXPORT jint JNICALL
Java_com_ghostlocation_injector_NativeInjector_nativeInject(
    JNIEnv* env,
    jclass clazz,
    jstring packageName
) {
    const char* pkg = (*env)->GetStringUTFChars(env, packageName, NULL);
    if (!pkg) {
        return -1;
    }
    
    int result = inject_target(pkg);
    
    (*env)->ReleaseStringUTFChars(env, packageName, pkg);
    return result;
}
