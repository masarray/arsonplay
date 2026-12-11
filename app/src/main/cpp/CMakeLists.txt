cmake_minimum_required(VERSION 3.22)
project(arsonplay LANGUAGES CXX)

add_library(arsonplay SHARED PreviewDsp.cpp ../../../../native/dsp/MediaPlaybackIngress.cpp)
target_compile_features(arsonplay PRIVATE cxx_std_20)
target_compile_options(arsonplay PRIVATE -Wall -Wextra -Wpedantic)
target_include_directories(arsonplay PRIVATE ../../../../native/dsp)
target_link_options(arsonplay PRIVATE "-Wl,-z,max-page-size=16384")
target_link_libraries(arsonplay PRIVATE aaudio)
