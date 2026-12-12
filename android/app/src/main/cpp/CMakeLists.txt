cmake_minimum_required(VERSION 3.22.1)
project(sayin_punctuation LANGUAGES CXX)
# ONNX Runtime comes from the sherpa-onnx AAR (loaded first from Kotlin) and is resolved with dlopen,
# so only the vendored C API header is needed at build time.
add_library(sayin_punctuation SHARED punctuation_onnx.cpp)
target_include_directories(sayin_punctuation PRIVATE onnxruntime)
target_link_libraries(sayin_punctuation PRIVATE dl)
