cmake_minimum_required(VERSION 3.22.1)

project("axiscam_engine" LANGUAGES CXX)

add_library(
    axiscam_engine
    SHARED
    StabilizationEngine.cpp
    ZoomSpringEngine.cpp
    AxisCamJni.cpp
)

target_compile_features(axiscam_engine PRIVATE cxx_std_17)

target_compile_options(
    axiscam_engine
    PRIVATE
    -O3
    -ffast-math
    -Wall
    -Wextra
    -Wno-unused-parameter
)

find_library(log-lib log)

target_link_libraries(
    axiscam_engine
    ${log-lib}
    m
)
