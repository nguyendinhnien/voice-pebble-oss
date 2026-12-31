// Thay cho các phần của marian-dev không dùng khi suy luận.
#include "common/build_info.h"
#include "sentencepiece_trainer.h"

std::string marian::cmakeBuildOptions() { return ""; }
std::string marian::cmakeBuildOptionsAdvanced() { return ""; }

// Vocab::create tham chiếu bộ huấn luyện SentencePiece. Ứng dụng không bao giờ tạo vocab, nên không liên kết bộ này.
sentencepiece::util::Status sentencepiece::SentencePieceTrainer::Train(
    absl::string_view, SentenceIterator*, std::string*) {
  return util::Status(util::StatusCode::kUnimplemented, "training is not built");
}
