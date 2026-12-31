// Engine dự phòng: OPUS-MT chạy trên CTranslate2 (MIT) với ruy int8.
#include "../engine.h"

#include <sys/stat.h>

#include "ctranslate2/logging.h"
#include "ctranslate2/translator.h"

namespace vpmt {
namespace {

class Ct2Engine final : public Engine {
 public:
  explicit Ct2Engine(const Config& config) : beam_(config.number("beam")) {
    ctranslate2::set_log_level(ctranslate2::LogLevel::Off);
    ctranslate2::ReplicaPoolConfig pool;
    pool.num_threads_per_replica = config.number("threads");
    translator_ = std::make_unique<ctranslate2::Translator>(config.dir, ctranslate2::Device::CPU,
                                                            ctranslate2::ComputeType::INT8, std::vector<int>{0},
                                                            /*tensor_parallel=*/false, pool);
  }

  Decoded infer(const std::vector<std::string>& pieces, size_t max_target,
                const std::function<bool()>& cancelled) override {
    ctranslate2::TranslationOptions options;
    options.beam_size = beam_;
    options.max_input_length = 0;
    options.max_decoding_length = max_target;
    options.return_end_token = true;
    if (beam_ == 1) options.callback = [&](ctranslate2::GenerationStepResult) { return cancelled(); };
    const auto results = translator_->translate_batch({pieces}, options);
    Decoded decoded;
    decoded.pieces = results.at(0).output();
    decoded.truncated = decoded.pieces.empty() || decoded.pieces.back() != "</s>";
    if (!decoded.truncated) decoded.pieces.pop_back();
    return decoded;
  }

 private:
  size_t beam_;
  std::unique_ptr<ctranslate2::Translator> translator_;
};

}  // namespace

std::unique_ptr<Engine> load_engine(const Config& config) {
  if (config.get("engine") != "ct2") throw Error(Code::kUnsupported, "engine");
  for (const char* name : {"model.bin", "config.json", "shared_vocabulary.json"}) {
    struct stat info;
    if (stat((config.dir + "/" + name).c_str(), &info) != 0) throw Error(Code::kMissing, name);
  }
  return std::make_unique<Ct2Engine>(config);
}

const char* engine_name() { return "ct2"; }

}  // namespace vpmt
