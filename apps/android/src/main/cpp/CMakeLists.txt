cmake_minimum_required(VERSION 3.22.1)
project(rinlo_gif LANGUAGES C)

set(giflib third-party/giflib)
add_library(rinlo_gif_core STATIC
    chat_gif_optimizer.c
    ${giflib}/dgif_lib.c
    ${giflib}/egif_lib.c
    ${giflib}/gifalloc.c
    ${giflib}/gif_err.c
    ${giflib}/gif_hash.c
    ${giflib}/openbsd-reallocarray.c
)
target_include_directories(rinlo_gif_core PUBLIC . ${giflib})
target_compile_features(rinlo_gif_core PRIVATE c_std_11)
set_target_properties(rinlo_gif_core PROPERTIES POSITION_INDEPENDENT_CODE ON C_VISIBILITY_PRESET hidden)

if(ANDROID)
    add_library(rinlo_gif SHARED chat_gif_jni.c)
    target_link_libraries(rinlo_gif PRIVATE rinlo_gif_core)
    target_link_options(rinlo_gif PRIVATE -Wl,-z,max-page-size=16384 -Wl,--no-undefined)
    # The optional runtime has only 64-bit downloads. Keep the loader aligned with RinloHarnessFiles.
    if(CMAKE_SIZEOF_VOID_P EQUAL 8)
        add_library(rinlo_harness SHARED rinlo_harness.c)
        target_compile_features(rinlo_harness PRIVATE c_std_11)
        set_target_properties(rinlo_harness PROPERTIES C_VISIBILITY_PRESET hidden)
        target_link_libraries(rinlo_harness PRIVATE dl)
        target_link_options(rinlo_harness PRIVATE -Wl,-z,max-page-size=16384 -Wl,--no-undefined)
    endif()
endif()
