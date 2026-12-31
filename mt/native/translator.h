#pragma once

#include <atomic>
#include <cstdint>
#include <memory>
#include <string>
#include <vector>

#include "engine.h"

namespace sentencepiece {
class SentencePieceProcessor;
}

namespace vpmt {

struct Result {
  std::string text;
  int64_t source_tokens = 0, target_tokens = 0;
  bool truncated = false;
  int64_t tokenize_ns = 0, infer_ns = 0, detokenize_ns = 0, total_ns = 0;
};

// Một câu, hoặc một dấu xuống dòng khi text rỗng.
struct Sentence {
  std::string text;
  bool line_break = false;
};

std::vector<Sentence> split_sentences(const std::string& utf8);
std::string normalize_opus(const std::string& utf8);

class Translator {
 public:
  explicit Translator(const std::string& dir);
  ~Translator();

  // Chỉ một luồng gọi tại một thời điểm.
  Result translate(const std::string& utf8);
  // Gọi được từ luồng khác. Chỉ tác động lên lệnh translate đang chạy.
  void cancel();

  const Config& config() const { return config_; }

 private:
  Config config_;
  std::unique_ptr<sentencepiece::SentencePieceProcessor> source_, target_;
  std::unique_ptr<Engine> engine_;
  std::atomic<uint64_t> current_{0}, cancelled_{0};
};

}  // namespace vpmt
