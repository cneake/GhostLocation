cmake_minimum_required(VERSION 3.18.1)
project(ghostloc_payload)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# Android API level
set(CMAKE_ANDROID_API 34)

# Build as shared library
add_library(ghostloc_payload SHARED
    src/payload_main.cpp
    src/hook_manager.cpp
    src/hook_location.cpp
    src/config_reader.cpp
)

# Include directories
target_include_directories(ghostloc_payload PRIVATE
    ${CMAKE_CURRENT_SOURCE_DIR}/src
)

# Link against Android libraries
target_link_libraries(ghostloc_payload
    log
    dl
)

# Export JNI symbols
target_compile_options(ghostloc_payload PRIVATE -fvisibility=default)

# Output to /data/local/tmp/ location
# (will be copied there by app or manually)
set_target_properties(ghostloc_payload PROPERTIES
    OUTPUT_NAME "ghostloc_payload"
    LIBRARY_OUTPUT_DIRECTORY "${CMAKE_CURRENT_SOURCE_DIR}/../build/libs"
)
