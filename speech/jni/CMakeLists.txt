# libspeechJNI.so for the Thor, or speech_cli for testing the same code on a PC.
cmake_minimum_required(VERSION 3.21)
project(speech C CXX)

set(FFMPEG_PREFIX "" CACHE PATH "FFmpeg built by build.sh: include/ and lib/")
set(WHISPER_SOURCE "" CACHE PATH "whisper.cpp source")

set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_SERVER OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
add_subdirectory(${WHISPER_SOURCE} whisper EXCLUDE_FROM_ALL)

add_library(ffmpeg INTERFACE)
target_include_directories(ffmpeg INTERFACE ${FFMPEG_PREFIX}/include)
target_link_libraries(ffmpeg INTERFACE
  ${FFMPEG_PREFIX}/lib/libavformat.a ${FFMPEG_PREFIX}/lib/libavcodec.a
  ${FFMPEG_PREFIX}/lib/libswresample.a ${FFMPEG_PREFIX}/lib/libavutil.a m)

add_library(speech_core STATIC speech_core.c)
target_link_libraries(speech_core PUBLIC whisper ffmpeg)

if(ANDROID)
  add_library(speechJNI SHARED speech_jni.c)
  target_link_libraries(speechJNI PRIVATE speech_core log)
  # FFmpeg's hand-written ARM code refers to its own tables directly; only the JNI call is exported,
  # so this FFmpeg never meets the player's (libffmpegJNI).
  target_link_options(speechJNI PRIVATE -Wl,-Bsymbolic -Wl,--exclude-libs,ALL -Wl,--gc-sections -Wl,-z,max-page-size=16384)
else()
  add_executable(speech_cli speech_cli.c)
  target_link_libraries(speech_cli PRIVATE speech_core pthread)
endif()
