cmake_minimum_required(VERSION 3.22)
project(song_cover_native LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

if(NOT DEFINED AUDIOCPP_LIB_PATH OR NOT EXISTS "${AUDIOCPP_LIB_PATH}")
    message(FATAL_ERROR "AUDIOCPP_LIB_PATH must point to the Android libaudiocpp.so")
endif()
if(NOT DEFINED AUDIOCPP_INCLUDE_DIR OR NOT EXISTS "${AUDIOCPP_INCLUDE_DIR}/audiocpp.h")
    message(FATAL_ERROR "AUDIOCPP_INCLUDE_DIR must point to audio.cpp/include")
endif()

add_library(audiocpp SHARED IMPORTED GLOBAL)
set_target_properties(audiocpp PROPERTIES
    IMPORTED_LOCATION "${AUDIOCPP_LIB_PATH}"
)

add_library(songvc SHARED song_cover_jni.cpp)
target_include_directories(songvc PRIVATE "${AUDIOCPP_INCLUDE_DIR}")
find_library(android-log log REQUIRED)
target_link_libraries(songvc PRIVATE audiocpp ${android-log})
target_link_options(songvc PRIVATE "-Wl,-z,max-page-size=16384")
