# Third-party code, fetched at configure time at pinned versions (see ../THIRD_PARTY_NOTICES.md).
include(FetchContent)
set(FETCHCONTENT_QUIET ON)

# Mbed TLS: the encryption under WebRTC (DTLS) and the secure WebSocket to the pairing server.
# Built from source so Windows and macOS need nothing installed.
set(ENABLE_TESTING OFF CACHE BOOL "" FORCE)
set(ENABLE_PROGRAMS OFF CACHE BOOL "" FORCE)
set(MBEDTLS_FATAL_WARNINGS OFF CACHE BOOL "" FORCE)
set(USE_SHARED_MBEDTLS_LIBRARY OFF CACHE BOOL "" FORCE)
set(USE_STATIC_MBEDTLS_LIBRARY ON CACHE BOOL "" FORCE)
# Mbed TLS and libdatachannel must both see this option, so it applies to everything.
include_directories(${CMAKE_CURRENT_LIST_DIR})
add_compile_definitions("MBEDTLS_USER_CONFIG_FILE=<mdl_mbedtls_config.h>")
FetchContent_Declare(mbedtls
    GIT_REPOSITORY https://github.com/Mbed-TLS/mbedtls.git
    GIT_TAG v3.6.8
    GIT_SHALLOW TRUE
    EXCLUDE_FROM_ALL)
FetchContent_MakeAvailable(mbedtls)
if(NOT TARGET MbedTLS::MbedTLS)
    # Imported, so libdatachannel's install rules don't try to export it.
    add_library(MbedTLS::MbedTLS INTERFACE IMPORTED GLOBAL)
    set_target_properties(MbedTLS::MbedTLS PROPERTIES INTERFACE_LINK_LIBRARIES "mbedtls;mbedx509;mbedcrypto")
endif()

# libdatachannel: WebRTC data channels + WebSocket in C++ (the phone side is a browser engine).
set(USE_MBEDTLS ON CACHE BOOL "" FORCE)
set(NO_MEDIA ON CACHE BOOL "" FORCE)
set(NO_EXAMPLES ON CACHE BOOL "" FORCE)
set(NO_TESTS ON CACHE BOOL "" FORCE)
set(NO_WEBSOCKET OFF CACHE BOOL "" FORCE)
FetchContent_Declare(libdatachannel
    GIT_REPOSITORY https://github.com/paullouisageneau/libdatachannel.git
    GIT_TAG v0.23.2
    GIT_SHALLOW TRUE
    GIT_SUBMODULES deps/libjuice deps/usrsctp deps/plog deps/json
    EXCLUDE_FROM_ALL)
# Its shared "datachannel" target is never built (we link datachannel-static), but its MSVC
# install rule asks for that target's .pdb, which only exists when it really is a shared library.
set(BUILD_SHARED_LIBS ON)
FetchContent_MakeAvailable(libdatachannel)
set(BUILD_SHARED_LIBS OFF)

# Signalsmith Stretch (and its FFT library): time stretching for FL Studio -> phone. Headers only.
FetchContent_Declare(signalsmith-linear
    GIT_REPOSITORY https://github.com/Signalsmith-Audio/linear.git
    GIT_TAG 0.6.4
    GIT_SHALLOW TRUE
    EXCLUDE_FROM_ALL)
FetchContent_Declare(signalsmith-stretch
    GIT_REPOSITORY https://github.com/Signalsmith-Audio/signalsmith-stretch.git
    GIT_TAG 1.4.0
    GIT_SHALLOW TRUE
    EXCLUDE_FROM_ALL)
FetchContent_MakeAvailable(signalsmith-linear signalsmith-stretch)

# JSON for the pairing server's messages and our own.
if(NOT TARGET nlohmann_json::nlohmann_json)
    add_library(mdl_json INTERFACE)
    target_include_directories(mdl_json INTERFACE ${libdatachannel_SOURCE_DIR}/deps/json/single_include)
    add_library(nlohmann_json::nlohmann_json ALIAS mdl_json)
endif()
