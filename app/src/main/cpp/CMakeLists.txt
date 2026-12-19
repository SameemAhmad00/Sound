cmake_minimum_required(VERSION 3.22)
project(soundfi LANGUAGES CXX)

add_library(soundfi SHARED modem_jni.cpp ggwave/src/ggwave.cpp)
target_compile_features(soundfi PRIVATE cxx_std_17)
target_compile_definitions(soundfi PRIVATE GGWAVE_DISABLE_LOG)
target_include_directories(soundfi PRIVATE ggwave/include)
target_link_options(soundfi PRIVATE "-Wl,-z,max-page-size=16384")
