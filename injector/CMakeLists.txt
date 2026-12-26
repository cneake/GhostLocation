cmake_minimum_required(VERSION 3.18.1)
project(ghostloc_injector)

set(CMAKE_C_STANDARD 11)

# Android API level
set(CMAKE_ANDROID_API 34)

# Detect architecture
if(CMAKE_ANDROID_ARCH_ABI STREQUAL "arm64-v8a")
    set(ARCH_SOURCES src/remote_call_arm64.c)
    add_definitions(-DARCH_ARM64)
elseif(CMAKE_ANDROID_ARCH_ABI STREQUAL "armeabi-v7a")
    set(ARCH_SOURCES src/remote_call.c)
    add_definitions(-DARCH_ARM)
else()
    set(ARCH_SOURCES src/remote_call.c)
endif()

# Injector executable (runs in GhostLocation app context)
add_executable(ghostloc_injector
    src/injector_main.c
    src/ptrace_utils.c
    src/remote_call.c
    ${ARCH_SOURCES}
    src/so_loader.c
)

target_include_directories(ghostloc_injector PRIVATE
    ${CMAKE_CURRENT_SOURCE_DIR}/src
)

target_link_libraries(ghostloc_injector
    log
    dl
)

# Also build as library for JNI integration
add_library(ghostloc_injector_lib SHARED
    src/injector_jni.c
    src/ptrace_utils.c
    src/remote_call.c
    ${ARCH_SOURCES}
    src/so_loader.c
)

target_link_libraries(ghostloc_injector_lib
    log
    dl
)

# Export symbols
target_compile_options(ghostloc_injector PRIVATE -fvisibility=default)
target_compile_options(ghostloc_injector_lib PRIVATE -fvisibility=default)
