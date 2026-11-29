cmake_minimum_required(VERSION 3.22)
project(whisper_jni LANGUAGES C CXX)

include(FetchContent)
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
# whisper.cpp is unusably slow unoptimized, so optimize debug builds too.
add_compile_options($<$<CONFIG:Debug>:-O2>)
set(WHISPER_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_SERVER OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
# Use the dot-product and half-precision instructions of ARMv8.2+ phones (2017 on); much faster for
# quantized models. Whisper.isDeviceSupported() keeps older CPUs off this library.
if(ANDROID_ABI STREQUAL "arm64-v8a")
    set(GGML_CPU_ARM_ARCH "armv8.2-a+dotprod+fp16" CACHE STRING "" FORCE)
endif()
FetchContent_Declare(whisper
    URL https://codeload.github.com/ggml-org/whisper.cpp/tar.gz/refs/tags/v1.8.2
    URL_HASH SHA256=bcee25589bb8052d9e155369f6759a05729a2022d2a8085c1aa4345108523077)
FetchContent_MakeAvailable(whisper)

add_library(whisper_jni SHARED whisper_jni.cpp)
target_compile_features(whisper_jni PRIVATE cxx_std_17)
target_link_libraries(whisper_jni PRIVATE whisper)
