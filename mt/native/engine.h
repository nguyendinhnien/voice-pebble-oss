// Hợp đồng chung giữa phần dùng chung (translator.cpp) và engine. Mỗi APK chỉ liên kết một engine.
#pragma once

#include <functional>
#include <map>
#include <memory>
#include <stdexcept>
#include <string>
#include <vector>

namespace vpmt {

// Thứ tự phải khớp Translator.MtException.Code.
enum class Code { kMissing, kCorrupt, kUnsupported, kTooLong, kCancelled, kClosed, kNative };

struct Error : std::runtime_error {
  Error(Code c, const std::string& message) : std::runtime_error(message), code(c) {}
  Code code;
};

struct Config {
  std::string dir;
  std::map<std::string, std::string> values;

  const std::string& get(const std::string& key) const;
  size_t number(const std::string& key) const;
  std::string path(const std::string& key) const { return dir + "/" + get(key); }
};

struct Decoded {
  std::vector<std::string> pieces;  // không gồm ký hiệu kết câu
  bool truncated = false;           // dừng vì chạm trần, chưa gặp ký hiệu kết câu
};

class Engine {
 public:
  virtual ~Engine() = default;
  // Nhận các mảnh SentencePiece của đúng một câu. cancelled() được hỏi ở mỗi token đích.
  virtual Decoded infer(const std::vector<std::string>& pieces, size_t max_target,
                        const std::function<bool()>& cancelled) = 0;
};

std::unique_ptr<Engine> load_engine(const Config& config);
const char* engine_name();

}  // namespace vpmt
