cmake_minimum_required(VERSION 3.22.1)
project(autoapp_capture LANGUAGES CXX)

add_library(autoapp_capture SHARED bridge_capture.cpp bridge_preview.cpp)
target_compile_features(autoapp_capture PRIVATE cxx_std_17)
target_compile_options(autoapp_capture PRIVATE -O2 -fvisibility=hidden)
target_link_options(autoapp_capture PRIVATE -Wl,-z,max-page-size=16384)
target_link_libraries(autoapp_capture log android jnigraphics mediandk EGL GLESv2)
