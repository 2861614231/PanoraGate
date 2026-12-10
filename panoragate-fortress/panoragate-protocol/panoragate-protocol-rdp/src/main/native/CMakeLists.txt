cmake_minimum_required(VERSION 3.20)
project(smart_rdp_jni LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)

find_path(JNI_INCLUDE_DIR jni.h
    HINTS "$ENV{JAVA_HOME}/include"
    REQUIRED
)
if(WIN32)
    set(JNI_PLATFORM_SUBDIRECTORY win32)
else()
    set(JNI_PLATFORM_SUBDIRECTORY linux)
endif()
find_path(JNI_PLATFORM_INCLUDE_DIR jni_md.h
    HINTS "${JNI_INCLUDE_DIR}/${JNI_PLATFORM_SUBDIRECTORY}"
    REQUIRED
)
find_package(WinPR 3 CONFIG REQUIRED)
find_package(FreeRDP 3 CONFIG REQUIRED)
find_package(FreeRDP-Client 3 CONFIG REQUIRED)

add_library(smart-rdp-jni SHARED smart_rdp_jni.cpp)
target_include_directories(smart-rdp-jni PRIVATE
    ${JNI_INCLUDE_DIR}
    ${JNI_PLATFORM_INCLUDE_DIR}
)

if(WIN32)
    target_link_libraries(smart-rdp-jni PRIVATE freerdp-client freerdp winpr)
else()
    target_link_libraries(smart-rdp-jni PRIVATE freerdp-client freerdp winpr)
    set_target_properties(smart-rdp-jni PROPERTIES
        BUILD_RPATH "$ORIGIN"
        INSTALL_RPATH "$ORIGIN"
        BUILD_WITH_INSTALL_RPATH TRUE
    )
    target_link_options(smart-rdp-jni PRIVATE -static-libgcc -static-libstdc++)
endif()

if(MINGW)
    target_compile_definitions(smart-rdp-jni PRIVATE __STDC_NO_THREADS__ __STDC_NO_ATOMICS__)
    target_link_options(smart-rdp-jni PRIVATE -static-libgcc -static-libstdc++)
endif()

set_target_properties(smart-rdp-jni PROPERTIES OUTPUT_NAME "smart-rdp-jni")
if(WIN32)
    set_target_properties(smart-rdp-jni PROPERTIES PREFIX "")
endif()

option(SMART_RDP_BUILD_TESTS "Build the native graphics callback fixture" OFF)
if(SMART_RDP_BUILD_TESTS)
    enable_testing()
    add_executable(smart-rdp-gfx-test smart_rdp_gfx_test.cpp)
    target_link_libraries(smart-rdp-gfx-test PRIVATE freerdp-client freerdp winpr)
    if(MINGW)
        target_link_options(smart-rdp-gfx-test PRIVATE -static-libgcc -static-libstdc++)
    endif()
    add_test(NAME smart-rdp-gfx-callbacks COMMAND smart-rdp-gfx-test)
endif()

# Offline replay accepts only a local SMRP recording; it has no listening mode.
add_executable(panoragate-rdp-replay rdp_replay_main.cpp)
target_link_libraries(panoragate-rdp-replay PRIVATE freerdp winpr)
if(MINGW)
    target_compile_definitions(panoragate-rdp-replay PRIVATE __STDC_NO_THREADS__ __STDC_NO_ATOMICS__)
    target_link_options(panoragate-rdp-replay PRIVATE -static-libgcc -static-libstdc++)
elseif(CMAKE_SYSTEM_NAME STREQUAL "Linux")
    set_target_properties(panoragate-rdp-replay PROPERTIES
        BUILD_WITH_INSTALL_RPATH TRUE INSTALL_RPATH "$ORIGIN")
    target_link_options(panoragate-rdp-replay PRIVATE -static-libgcc -static-libstdc++)
endif()
