LOCAL_PATH := $(call my-dir)

include $(CLEAR_VARS)

LOCAL_MODULE := ghostloc_payload
LOCAL_SRC_FILES := \
    ../src/payload_main.cpp \
    ../src/hook_manager.cpp \
    ../src/hook_location.cpp \
    ../src/config_reader.cpp \
    ../src/arm_hook.c \
    ../src/dex_bootstrap.cpp

LOCAL_C_INCLUDES := $(LOCAL_PATH)/../src

LOCAL_CPPFLAGS := -std=c++17 -fvisibility=default
LOCAL_LDFLAGS := -llog -ldl

# Build as shared library
include $(BUILD_SHARED_LIBRARY)
