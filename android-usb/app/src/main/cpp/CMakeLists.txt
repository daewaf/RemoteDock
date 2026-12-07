cmake_minimum_required(VERSION 3.22.1)
project(usbipdcpp_native LANGUAGES C CXX)
set(CMAKE_CXX_STANDARD 23)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
set(CMAKE_TLS_VERIFY ON)
include(FetchContent)

FetchContent_Declare(asio URL https://codeload.github.com/chriskohlhoff/asio/zip/refs/tags/asio-1-32-0
    URL_HASH SHA256=0c0e3c36eef00a0a2b4e2410c174131bc8397422fd19835ff5cb9c170bb55f92)
FetchContent_Declare(spdlog URL https://codeload.github.com/gabime/spdlog/zip/refs/tags/v1.15.3
    URL_HASH SHA256=b74274c32c8be5dba70b7006c1d41b7d3e5ff0dff8390c8b6390c1189424e094)
FetchContent_Declare(libusb URL https://codeload.github.com/libusb/libusb/zip/refs/tags/v1.0.29
    URL_HASH SHA256=f3d18a4f0c617bd3da0b9a4f70db0397744e0c15c05b709b4de40bef5d57d4b2)
FetchContent_MakeAvailable(asio spdlog libusb)

add_library(dock_asio INTERFACE)
add_library(asio::asio ALIAS dock_asio)
target_include_directories(dock_asio INTERFACE "${asio_SOURCE_DIR}/asio/include")
target_compile_definitions(dock_asio INTERFACE ASIO_STANDALONE)

# 与 libusb 官方 android/jni/libusb.mk 使用相同的 Android 后端及配置。
set(usb_src "${libusb_SOURCE_DIR}/libusb")
add_library(dock_usb SHARED
    ${usb_src}/core.c ${usb_src}/descriptor.c ${usb_src}/hotplug.c
    ${usb_src}/io.c ${usb_src}/sync.c ${usb_src}/strerror.c
    ${usb_src}/os/linux_usbfs.c ${usb_src}/os/events_posix.c
    ${usb_src}/os/threads_posix.c ${usb_src}/os/linux_netlink.c)
file(MAKE_DIRECTORY "${CMAKE_CURRENT_BINARY_DIR}/include/libusb-1.0")
configure_file("${usb_src}/libusb.h" "${CMAKE_CURRENT_BINARY_DIR}/include/libusb-1.0/libusb.h" COPYONLY)
target_include_directories(dock_usb PRIVATE "${libusb_SOURCE_DIR}/android" "${usb_src}" "${usb_src}/os"
    PUBLIC "${CMAKE_CURRENT_BINARY_DIR}/include" "${CMAKE_CURRENT_BINARY_DIR}/include/libusb-1.0")
target_link_libraries(dock_usb PRIVATE log)
add_library(PkgConfig::libusb ALIAS dock_usb)
# libusb 版本要求 >= 1.0.23：JNI 层用 libusb_wrap_sys_device 取 busid 后 close
# 临时 handle，依赖该版本起的 fd_keep 语义才不会连带关掉 UsbDeviceConnection 的 fd
set(USBIPDCPP_BUILD_LIBUSB_COMPONENTS ON)
set(USBIPDCPP_BUILD_SHARED_LIBS OFF)
set(USBIPDCPP_BUILD_VIRTUAL_DEVICE OFF)
add_subdirectory(usbipdcpp)

add_library(usbipdcpp_native SHARED
    usbipd_jni.cpp
    jni_log_callback.cpp
)

target_link_libraries(usbipdcpp_native
    usbipdcpp
    usbipdcpp_libusb
    android
    log
)



