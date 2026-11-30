# SPDX-License-Identifier: MIT
cmake_minimum_required(VERSION 3.22.1)
project(screendock_xr_usb LANGUAGES CXX)

add_library(screendock_xr_usb SHARED usbfs.cpp uvc.cpp uac.cpp tracking_claim.cpp)
target_compile_features(screendock_xr_usb PRIVATE cxx_std_17)
target_compile_options(screendock_xr_usb PRIVATE -Wall -Wextra -Werror -fno-exceptions -fno-rtti)
target_link_options(screendock_xr_usb PRIVATE -Wl,-z,max-page-size=16384)
