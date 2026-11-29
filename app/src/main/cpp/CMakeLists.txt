cmake_minimum_required(VERSION 3.22.1)
project("cc_native")

add_library(cc_native SHARED
    native_impl.c
    native_data_gen.c
)

target_link_libraries(cc_native log)

# 16 KB page size alignment (Android 15+)
target_link_options(cc_native PRIVATE "-Wl,-z,max-page-size=16384")
