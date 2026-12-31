# Biên dịch phần suy luận của browsermt/marian-dev, không dùng CMakeLists.txt gốc
# (bản gốc cần .git, gọi ExternalProject và kéo theo phần huấn luyện).
cmake_minimum_required(VERSION 3.24)
project(vpmt_marian C CXX)
include(../common.cmake)

if(NOT VPMT_ARM)
  # Host x86 chạy cùng phép tính số nguyên của ARM qua ruy. AVX2 chỉ để đủ nhanh.
  add_compile_options(-march=x86-64-v3)
endif()

set(MARIAN ${VPMT_SRC}/marian/src)
set(SPM ${VPMT_SRC}/sentencepiece)
set(RUY ${VPMT_SRC}/ruy)

add_subdirectory(${SPM} sentencepiece EXCLUDE_FROM_ALL)
add_subdirectory(${RUY} ruy EXCLUDE_FROM_ALL)

file(GLOB YAML CONFIGURE_DEPENDS ${MARIAN}/3rd_party/yaml-cpp/*.cpp ${MARIAN}/3rd_party/yaml-cpp/contrib/*.cpp)
file(GLOB PATHIE CONFIGURE_DEPENDS ${MARIAN}/3rd_party/pathie-cpp/src/*.cpp)
set(MARIAN_SOURCES
  common/aliases.cpp common/binary.cpp common/cli_helper.cpp common/cli_wrapper.cpp common/config.cpp
  common/config_parser.cpp common/config_validator.cpp common/fastopt.cpp common/file_stream.cpp
  common/file_utils.cpp common/filesystem.cpp common/io.cpp common/logging.cpp common/options.cpp
  common/signal_handling.cpp common/types.cpp common/utils.cpp common/version.cpp
  data/alignment.cpp data/corpus_base.cpp data/default_vocab.cpp data/factored_vocab.cpp
  data/sentencepiece_vocab.cpp data/shortlist.cpp data/vocab.cpp
  3rd_party/cnpy/cnpy.cpp 3rd_party/phf/phf.cc
  tensors/backend.cpp tensors/rand.cpp tensors/tensor.cpp tensors/cpu/device.cpp
  tensors/cpu/integer_common.cpp tensors/cpu/prod.cpp tensors/cpu/tensor_operators.cpp tensors/cpu/topk.cpp
  graph/expression_graph.cpp graph/expression_operators.cpp graph/node.cpp graph/node_initializers.cpp
  graph/node_operators.cpp
  layers/convolution.cpp layers/generic.cpp layers/loss.cpp layers/weight.cpp
  rnn/attention.cpp rnn/cells.cpp
  models/encoder_decoder.cpp models/model_factory.cpp models/transformer_stub.cpp
  translator/beam_search.cpp translator/helpers.cpp translator/history.cpp translator/nth_element.cpp
  translator/scorers.cpp)
list(TRANSFORM MARIAN_SOURCES PREPEND ${MARIAN}/)

add_library(marian STATIC ${MARIAN_SOURCES} ${YAML} ${PATHIE} stubs.cpp)
target_include_directories(marian PUBLIC
  ${CMAKE_CURRENT_SOURCE_DIR} ${MARIAN} ${MARIAN}/3rd_party ${MARIAN}/3rd_party/CLI
  ${MARIAN}/3rd_party/pathie-cpp/include ${VPMT_SRC} ${SPM}/src ${SPM}/third_party/protobuf-lite ${RUY})
# ARM chọn đường int8 của ruy. FMA và SSE là macro mà simd_utils cần trên ARM.
target_compile_definitions(marian PUBLIC
  COMPILE_CPU=1 USE_SENTENCEPIECE _USE_INTERNAL_STRING_VIEW USE_RUY_SGEMM=1 WASM_COMPATIBLE_SOURCE
  PATHIE_ASSUME_UTF8_ON_UNIX ARM $<IF:$<BOOL:${VPMT_ARM}>,FMA,USE_SSE2> $<$<BOOL:${VPMT_ARM}>:SSE>)
target_compile_options(marian PUBLIC -fno-strict-aliasing $<$<BOOL:${VPMT_ARM}>:-flax-vector-conversions>)
target_link_libraries(marian PUBLIC sentencepiece-static ruy)

vpmt_targets(${CMAKE_CURRENT_SOURCE_DIR}/engine.cpp marian)
# Header công khai của SentencePiece gọi "third_party/absl/..." tính từ gốc của nó.
target_include_directories(vpmt_core PUBLIC ${SPM})
set_source_files_properties(${MARIAN}/data/sentencepiece_vocab.cpp stubs.cpp PROPERTIES INCLUDE_DIRECTORIES ${SPM})
