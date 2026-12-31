// Engine chính: model Firefox Translations chạy trên browsermt/marian-dev (MIT).
// Trình tự nạp theo tài liệu của marian-dev; không dùng mã của bergamot-translator.
#include "../engine.h"

#include <sys/stat.h>

#include <mutex>

#include "common/binary.h"
#include "common/config_parser.h"
#include "common/io.h"
#include "common/logging.h"
#include "data/corpus_base.h"
#include "data/shortlist.h"
#include "data/vocab.h"
#include "marian.h"
#include "models/encoder_decoder.h"
#include "models/model_factory.h"
#include "spdlog/sinks/null_sink.h"
#include "translator/beam_search.h"
#include "translator/scorers.h"

namespace vpmt {
namespace {

// Bọc một model. Nạp xong thì thả bản sao trên heap, và hỏi cờ hủy trước mỗi token đích.
class CancellableScorer final : public marian::Scorer {
 public:
  CancellableScorer(marian::Ptr<marian::Options> options, marian::Ptr<marian::ExpressionGraph> graph,
                    std::vector<marian::io::Item> items)
      : Scorer("F0", 1.f) {
    options->set("inference", true);
    model_ = std::static_pointer_cast<marian::IEncoderDecoder>(marian::models::createModelFromOptions(
        options, options->get<bool>("skip-cost") ? marian::models::usage::raw : marian::models::usage::translation));
    graph->switchParams(getName());
    model_->load(graph, items);
  }

  void clear(marian::Ptr<marian::ExpressionGraph> graph) override {
    graph->switchParams(getName());
    model_->clear(graph);
  }

  marian::Ptr<marian::ScorerState> startState(marian::Ptr<marian::ExpressionGraph> graph,
                                              marian::Ptr<marian::data::CorpusBatch> batch) override {
    graph->switchParams(getName());
    return marian::New<marian::ScorerWrapperState>(model_->startState(graph, batch));
  }

  marian::Ptr<marian::ScorerState> step(marian::Ptr<marian::ExpressionGraph> graph,
                                        marian::Ptr<marian::ScorerState> state,
                                        const std::vector<marian::IndexType>& hypotheses, const marian::Words& words,
                                        const std::vector<marian::IndexType>& batch, int beam) override {
    if (*cancelled_ && (*cancelled_)()) throw Error(Code::kCancelled, "cancelled");
    graph->switchParams(getName());
    auto wrapped = std::static_pointer_cast<marian::ScorerWrapperState>(state);
    return marian::New<marian::ScorerWrapperState>(
        model_->step(graph, wrapped->getState(), hypotheses, words, batch, beam));
  }

  void setShortlistGenerator(marian::Ptr<const marian::data::ShortlistGenerator> generator) override {
    model_->setShortlistGenerator(generator);
  }
  marian::Ptr<marian::data::Shortlist> getShortlist() override { return model_->getShortlist(); }
  std::vector<float> getAlignment() override { return model_->getAlignment().front(); }

  void watch(const std::function<bool()>* cancelled) { cancelled_ = cancelled; }

 private:
  static const std::function<bool()>& never() {
    static const std::function<bool()> value;
    return value;
  }
  marian::Ptr<marian::IEncoderDecoder> model_;
  const std::function<bool()>* cancelled_ = &never();
};

void quiet_and_throwing() {
  static std::once_flag once;
  std::call_once(once, [] {
    marian::setThrowExceptionOnAbort(true);  // mặc định Marian gọi abort() và làm chết ứng dụng
    for (const char* name : {"general", "valid"})
      if (!spdlog::get(name)) spdlog::create<spdlog::sinks::null_sink_st>(name);
  });
}

// Khoá tuỳ chọn. Model Mozilla dùng một tệp .spm cho cả tách từ lẫn từ vựng. Model Marian khác có từ vựng riêng
// và không có danh sách rút gọn.
std::string path_or(const Config& config, const char* key, const char* fallback) {
  return config.path(config.values.count(key) ? key : fallback);
}

marian::Ptr<marian::Options> make_options(const Config& config) {
  auto options = marian::New<marian::Options>();
  options->merge(marian::ConfigParser(marian::cli::mode::translation).getConfig());
  options->set("beam-size", config.number("beam"));
  options->set("normalize", 1.f);
  options->set("word-penalty", 0.f);
  options->set("max-length-factor", static_cast<float>(config.number("max_length_factor")));
  options->set("workspace", config.number("workspace_mb"));
  options->set("skip-cost", config.number("beam") == 1);
  options->set("cpu-threads", size_t{0});
  options->set("gemm-precision", config.get("gemm_precision"));
  options->set("vocabs", std::vector<std::string>{path_or(config, "source_vocab", "source_spm"),
                                                  path_or(config, "target_vocab", "target_spm")});
  return options;
}

class MarianEngine final : public Engine {
 public:
  explicit MarianEngine(const Config& config) : options_(make_options(config)) {
    const std::string source = path_or(config, "source_vocab", "source_spm");
    const std::string target = path_or(config, "target_vocab", "target_spm");
    const bool shared = source == target;
    source_ = load_vocab(source, 0);
    target_ = shared ? source_ : load_vocab(target, 1);

    graph_ = marian::New<marian::ExpressionGraph>(/*inference=*/true);
    graph_->setDefaultElementType(marian::Type::float32);
    graph_->setDevice(marian::DeviceId(0, marian::DeviceType::cpu));
    graph_->getBackend()->configureDevice(options_);
    graph_->reserveWorkspaceMB(config.number("workspace_mb"));

    std::vector<marian::io::Item> items = marian::io::loadItems(config.path("model"));
    auto model_options = marian::New<marian::Options>(options_->clone());
    YAML::Node model_yaml;
    marian::io::getYamlFromModel(model_yaml, "special:model.yml", items);
    if (model_yaml.IsNull()) throw Error(Code::kCorrupt, "model config");
    model_options->merge(model_yaml, /*overwrite=*/true);
    scorer_ = marian::New<CancellableScorer>(model_options, graph_, std::move(items));

    if (config.values.count("lexicon")) {
      // "0" tắt phép kiểm của Marian: nó từ chối tệp en-vi hợp lệ, vì từ cuối của từ vựng có danh sách rỗng.
      // Translator.java đã kiểm SHA256 của mọi tệp trước khi tới đây.
      options_->set("shortlist", std::vector<std::string>{config.path("lexicon"), "0"});
      scorer_->setShortlistGenerator(marian::New<marian::data::BinaryShortlistGenerator>(
          options_, source_, target_, 0, 1, shared));
    }
    graph_->forward();  // chép tham số vào đồ thị, sau đó bản tạm được giải phóng
  }

  Decoded infer(const std::vector<std::string>& pieces, size_t, const std::function<bool()>& cancelled) override {
    const size_t length = pieces.size() + 1;
    auto sub = marian::New<marian::data::SubBatch>(1, length, source_);
    for (size_t i = 0; i < length; ++i) {
      sub->data()[i] = i < pieces.size() ? (*source_)[pieces[i]] : source_->getEosId();
      sub->mask()[i] = 1.f;
    }
    sub->setWords(length);
    auto batch = marian::New<marian::data::CorpusBatch>(std::vector<marian::Ptr<marian::data::SubBatch>>{sub});
    batch->setSentenceIds({0});

    struct Watch {
      CancellableScorer& scorer;
      Watch(CancellableScorer& s, const std::function<bool()>& f) : scorer(s) { scorer.watch(&f); }
      ~Watch() { scorer.watch(nullptr_function()); }
      static const std::function<bool()>* nullptr_function() {
        static const std::function<bool()> value;
        return &value;
      }
    } watch(*scorer_, cancelled);

    marian::BeamSearch search(options_, {scorer_}, target_);
    const marian::Histories histories = search.search(graph_, batch);
    marian::Words words = std::get<0>(histories.front()->top());
    Decoded decoded;
    decoded.truncated = words.empty() || words.back() != target_->getEosId();
    if (!decoded.truncated) words.pop_back();
    for (const marian::Word& word : words) decoded.pieces.push_back((*target_)[word]);
    return decoded;
  }

 private:
  marian::Ptr<marian::Vocab> load_vocab(const std::string& path, size_t index) {
    auto vocab = marian::New<marian::Vocab>(options_, index);
    vocab->load(path);
    return vocab;
  }

  marian::Ptr<marian::Options> options_;
  marian::Ptr<marian::Vocab> source_, target_;
  marian::Ptr<marian::ExpressionGraph> graph_;
  marian::Ptr<CancellableScorer> scorer_;
};

}  // namespace

std::unique_ptr<Engine> load_engine(const Config& config) {
  if (config.get("engine") != "marian") throw Error(Code::kUnsupported, "engine");
  for (const char* key : {"model", "lexicon", "source_spm", "target_spm", "source_vocab", "target_vocab"}) {
    struct stat info;
    if (std::string(key).find("_vocab") != std::string::npos && !config.values.count(key)) continue;
    if (std::string(key) == "lexicon" && !config.values.count(key)) continue;
    if (stat(config.path(key).c_str(), &info) != 0) throw Error(Code::kMissing, key);
  }
  quiet_and_throwing();
  return std::make_unique<MarianEngine>(config);
}

const char* engine_name() { return "marian"; }

}  // namespace vpmt
