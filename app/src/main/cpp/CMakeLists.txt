cmake_minimum_required(VERSION 3.22.1)
project("driftvision")

add_library(
    driftvision
    SHARED
    drift_vision.cpp
)

target_compile_options(driftvision PRIVATE -O3 -ffast-math -Wall -Wextra)

find_library(log-lib log)

target_link_libraries(
    driftvision
    ${log-lib}
)
