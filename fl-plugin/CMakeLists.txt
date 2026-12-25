# Mobile DAW Link: the FL Studio (VST3 / AU) companion of the Mobile DAW phone app.
# It shows a QR code; the phone scans it and sends the open project (stems, MIDI, sounds)
# straight into this plugin over the same WebRTC link as Projects → Transfer by QR.
#
#   cmake -B build -DCMAKE_BUILD_TYPE=Release && cmake --build build --config Release
#
# -DMDL_PLUGIN=OFF builds only the link library and the command line receiver (tools/), which
# the CI link test drives against the web app's own transfer code. See README.md.
cmake_minimum_required(VERSION 3.28)

file(STRINGS VERSION MDL_VERSION LIMIT_COUNT 1)
project(MobileDawLink VERSION ${MDL_VERSION} LANGUAGES C CXX)

option(MDL_PLUGIN "Build the plugin (needs JUCE, fetched automatically)" ON)
option(MDL_CLI "Build the command line receiver used by the link test" ON)
option(MDL_TESTS "Build the Photo Notes tests" ON)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
# Source and string literals are UTF-8 (MSVC would otherwise turn "·" and "→" into code page bytes).
if(MSVC)
    add_compile_options(/utf-8)
endif()
# One plugin file with everything inside: no DLLs to ship next to it.
set(CMAKE_MSVC_RUNTIME_LIBRARY "MultiThreaded$<$<CONFIG:Debug>:Debug>")
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
# Fetched projects with an older cmake_minimum_required must still follow the runtime choice
# above, and must still configure with CMake 4.
set(CMAKE_POLICY_DEFAULT_CMP0091 NEW)
set(CMAKE_POLICY_VERSION_MINIMUM 3.5)

include(cmake/deps.cmake)

# The WebRTC link to the phone (no JUCE: the CLI and tests use it too).
add_library(mdl_link STATIC src/link/QrReceiver.cpp src/link/QrReceiver.h)
target_include_directories(mdl_link PUBLIC src/link)
target_link_libraries(mdl_link PUBLIC LibDataChannel::LibDataChannelStatic PRIVATE nlohmann_json::nlohmann_json)

# Reads saved FL Studio projects (.flp) for FL Studio -> phone (plain C++, no JUCE).
add_library(mdl_flp STATIC src/fl/FlpReader.cpp src/fl/FlpReader.h)
target_include_directories(mdl_flp PUBLIC src/fl)
if(MDL_TESTS)
    add_executable(flp-reader-test tests/flp_reader_test.cpp)
    target_link_libraries(flp-reader-test PRIVATE mdl_flp)
endif()

# Time stretching for audio clips FL Studio plays stretched (plain C++, no JUCE).
add_library(mdl_stretch STATIC src/audio/TimeStretch.cpp src/audio/TimeStretch.h)
target_include_directories(mdl_stretch PUBLIC src/audio)
target_link_libraries(mdl_stretch PRIVATE signalsmith-stretch)
if(MSVC)
    target_compile_options(mdl_stretch PRIVATE /bigobj)
endif()
if(MDL_TESTS)
    add_executable(time-stretch-test tests/time_stretch_test.cpp)
    target_link_libraries(time-stretch-test PRIVATE mdl_stretch)
endif()

# Reads notes off a picture of a piano roll (plain C++, no JUCE).
add_library(mdl_photo STATIC src/photo/PhotoReader.cpp src/photo/PhotoReader.h)
target_include_directories(mdl_photo PUBLIC src/photo)
if(MDL_TESTS)
    add_executable(photo-reader-test tests/photo_reader_test.cpp)
    target_link_libraries(photo-reader-test PRIVATE mdl_photo)
endif()

if(MDL_CLI)
    add_executable(mdl-receive tools/receive_cli.cpp)
    target_link_libraries(mdl-receive PRIVATE mdl_link)
endif()

if(MDL_PLUGIN)
    include(cmake/plugin.cmake)
endif()
