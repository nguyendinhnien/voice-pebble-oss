cmake_minimum_required(VERSION 3.24)
project(vpmt_ct2 C CXX)
include(../common.cmake)

set(BUILD_SHARED_LIBS OFF)
set(BUILD_CLI OFF)
set(WITH_MKL OFF)
set(WITH_RUY ON)
set(OPENMP_RUNTIME NONE)
set(ENABLE_CPU_DISPATCH ON)

add_subdirectory(${VPMT_SRC}/sentencepiece sentencepiece EXCLUDE_FROM_ALL)
add_subdirectory(${VPMT_SRC}/ct2 ct2 EXCLUDE_FROM_ALL)
# CMakeLists của CTranslate2 xoá CMAKE_POSITION_INDEPENDENT_CODE sau khi thêm ruy, làm libvpmt.so không liên kết được.
set_target_properties(ctranslate2 PROPERTIES POSITION_INDEPENDENT_CODE ON)

vpmt_targets(${CMAKE_CURRENT_SOURCE_DIR}/engine.cpp ctranslate2 sentencepiece-static)
target_include_directories(vpmt_core PUBLIC ${VPMT_SRC}/sentencepiece ${VPMT_SRC}/sentencepiece/src)
