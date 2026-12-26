LOCAL_PATH := $(call my-dir)

# Shared library for JNI integration (used by app)
include $(CLEAR_VARS)
LOCAL_MODULE := ghostloc_injector_lib
LOCAL_SRC_FILES := src/injector_main.c src/injector_jni.c src/ptrace_utils.c src/remote_call.c src/remote_call_arm64.c src/so_loader.c
LOCAL_LDLIBS := -llog -ldl
LOCAL_CFLAGS := -DARCH_ARM64
include $(BUILD_SHARED_LIBRARY)
