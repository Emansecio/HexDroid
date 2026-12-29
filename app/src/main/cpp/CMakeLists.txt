cmake_minimum_required(VERSION 3.22.1)
project("tinyasr_jni" C)

set(TINYASR_ROOT "${CMAKE_CURRENT_SOURCE_DIR}/../../../../native/tinyasr")
set(TINYASR_LIB "${TINYASR_ROOT}/target/aarch64-linux-android/release/libtinyasr.a")

add_library(tinyasr_static STATIC IMPORTED)
set_target_properties(tinyasr_static PROPERTIES IMPORTED_LOCATION "${TINYASR_LIB}")

add_library(tinyasr_jni SHARED tinyasr_jni.c)

target_include_directories(tinyasr_jni PRIVATE "${TINYASR_ROOT}/include")

target_compile_options(tinyasr_jni PRIVATE -O3 -Wall -Wextra -fvisibility=hidden)

# Android 15 / 16 16KB page size compatibility (Galaxy S26 FE / modern ARM64 kernels)
target_link_options(tinyasr_jni PRIVATE "-Wl,-z,max-page-size=16384")

find_library(log-lib log)

target_link_libraries(
    tinyasr_jni
    tinyasr_static
    ${log-lib}
    m
    dl
    c
)
