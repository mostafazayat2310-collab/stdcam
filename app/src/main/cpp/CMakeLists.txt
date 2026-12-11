cmake_minimum_required(VERSION 3.10)
project(rnnoise_jni C)

file(GLOB RN_SRC ${CMAKE_CURRENT_SOURCE_DIR}/rnnoise/src/*.c)
list(FILTER RN_SRC EXCLUDE REGEX "rnn_reader\\.c$")

add_library(rnnoise_jni SHARED jni.c ${RN_SRC})
target_include_directories(rnnoise_jni PRIVATE
    ${CMAKE_CURRENT_SOURCE_DIR}/rnnoise/include
    ${CMAKE_CURRENT_SOURCE_DIR}/rnnoise/src)
target_compile_options(rnnoise_jni PRIVATE -O3 -w)
