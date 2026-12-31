#include "translator.h"

#include <chrono>
#include <fstream>
#include <set>

#include "sentencepiece_processor.h"

namespace vpmt {
namespace {

using Clock = std::chrono::steady_clock;

int64_t ns(Clock::time_point from, Clock::time_point to) {
  return std::chrono::duration_cast<std::chrono::nanoseconds>(to - from).count();
}

// Đọc một điểm mã UTF-8. Byte hỏng được trả về nguyên giá trị và dài 1.
uint32_t read_utf8(const std::string& s, size_t i, size_t* length) {
  const auto b = [&](size_t k) -> uint32_t { return i + k < s.size() ? static_cast<unsigned char>(s[i + k]) : 0; };
  const uint32_t c = b(0);
  if (c >= 0xF0 && (b(3) & 0xC0) == 0x80) {
    *length = 4;
    return (c & 7) << 18 | (b(1) & 63) << 12 | (b(2) & 63) << 6 | (b(3) & 63);
  }
  if (c >= 0xE0 && c < 0xF0 && (b(2) & 0xC0) == 0x80) {
    *length = 3;
    return (c & 15) << 12 | (b(1) & 63) << 6 | (b(2) & 63);
  }
  if (c >= 0xC2 && c < 0xE0 && (b(1) & 0xC0) == 0x80) {
    *length = 2;
    return (c & 31) << 6 | (b(1) & 63);
  }
  *length = 1;
  return c;
}

bool is_space(uint32_t c) {
  return c == ' ' || (c >= 9 && c <= 13) || c == 0xA0 || (c >= 0x2000 && c <= 0x200A) || c == 0x202F || c == 0x3000;
}

// Đủ cho chữ Việt và chữ Anh. Trong Latin Extended, chữ thường nằm ở mã lẻ.
bool is_lower(uint32_t c) {
  if (c < 0x80) return c >= 'a' && c <= 'z';
  if (c >= 0xDF && c <= 0xFF) return c != 0xF7;
  if (c >= 0x100 && c <= 0x17F) return c & 1;
  if (c == 0x1A1 || c == 0x1B0) return true;
  return c >= 0x1E00 && c <= 0x1EFF && (c & 1);
}

// Dấu chấm sau các từ này không kết câu. Danh sách chung cho hai ngôn ngữ, không nhắm ca thử nào.
bool is_abbreviation(std::string word) {
  static const std::set<std::string> kWords = {"mr", "mrs", "ms", "dr", "prof", "st", "vs", "no",
                                               "ts", "ths", "pgs", "gs", "bs", "ks", "tp"};
  for (char& c : word)
    if (c >= 'A' && c <= 'Z') c = static_cast<char>(c + 32);
  return kWords.count(word) || (word.size() == 1 && word[0] >= 'a' && word[0] <= 'z');
}

bool all_digits(const std::string& word) {
  return !word.empty() && word.find_first_not_of("0123456789") == std::string::npos;
}

std::string collapse_spaces(const std::string& s) {
  std::string out;
  bool pending = false;
  for (size_t i = 0, n; i < s.size(); i += n) {
    if (is_space(read_utf8(s, i, &n))) {
      pending = !out.empty();
      continue;
    }
    if (pending) out += ' ';
    pending = false;
    out.append(s, i, n);
  }
  return out;
}

Config read_config(const std::string& dir) {
  std::ifstream in(dir + "/mt.cfg");
  if (!in) throw Error(Code::kMissing, "mt.cfg");
  Config config;
  config.dir = dir;
  for (std::string line; std::getline(in, line);) {
    const size_t at = line.find('=');
    if (line.empty() || line[0] == '#') continue;
    if (at == std::string::npos) throw Error(Code::kCorrupt, "mt.cfg");
    config.values[line.substr(0, at)] = line.substr(at + 1);
  }
  return config;
}

std::unique_ptr<sentencepiece::SentencePieceProcessor> load_tokenizer(const std::string& path) {
  auto processor = std::make_unique<sentencepiece::SentencePieceProcessor>();
  if (!processor->Load(path).ok()) throw Error(Code::kCorrupt, "sentencepiece");
  return processor;
}

// Cắt câu quá dài tại đầu từ gần nhất, để không cắt giữa từ khi còn chọn được.
std::vector<std::vector<std::string>> wrap(std::vector<std::string> pieces, size_t limit) {
  static const std::string kWordStart = "\xE2\x96\x81";
  std::vector<std::vector<std::string>> out;
  size_t begin = 0;
  while (pieces.size() - begin > limit) {
    size_t end = begin + limit;
    while (end > begin + limit / 2 && pieces[end].compare(0, kWordStart.size(), kWordStart) != 0) --end;
    if (end == begin + limit / 2) end = begin + limit;
    out.emplace_back(pieces.begin() + begin, pieces.begin() + end);
    begin = end;
  }
  out.emplace_back(pieces.begin() + begin, pieces.end());
  return out;
}

}  // namespace

const std::string& Config::get(const std::string& key) const {
  const auto it = values.find(key);
  if (it == values.end()) throw Error(Code::kCorrupt, "mt.cfg: " + key);
  return it->second;
}

size_t Config::number(const std::string& key) const {
  const std::string& value = get(key);
  if (!all_digits(value) || value.size() > 6) throw Error(Code::kCorrupt, "mt.cfg: " + key);
  return std::stoul(value);
}

std::vector<Sentence> split_sentences(const std::string& s) {
  std::vector<Sentence> out;
  std::string sentence;
  const auto flush = [&] {
    std::string text = collapse_spaces(sentence);
    if (!text.empty()) out.push_back({std::move(text), false});
    sentence.clear();
  };
  for (size_t i = 0, n; i < s.size(); i += n) {
    uint32_t c = read_utf8(s, i, &n);
    if (c == '\n') {
      flush();
      out.push_back({"", true});
      continue;
    }
    if (c != '.' && c != '!' && c != '?' && c != 0x2026) {
      sentence.append(s, i, n);
      continue;
    }
    const size_t word_at = sentence.find_last_of(" \t(\"") + 1;  // npos + 1 == 0
    const std::string word = sentence.substr(word_at);
    const bool first_word = collapse_spaces(sentence.substr(0, word_at)).empty();
    // Nuốt trọn cụm dấu kết câu và dấu đóng đi liền sau.
    size_t end = i, k;
    bool strong = false;
    for (uint32_t d = c; end < s.size(); end += k) {
      d = read_utf8(s, end, &k);
      const bool terminator = d == '.' || d == '!' || d == '?' || d == 0x2026;
      strong |= d == '!' || d == '?';
      if (!terminator && d != '"' && d != '\'' && d != ')' && d != ']' && d != 0x201D && d != 0x2019 && d != 0xBB) break;
    }
    sentence.append(s, i, end - i);
    n = end - i;
    size_t next = end;
    while (next < s.size() && s[next] != '\n' && is_space(read_utf8(s, next, &k))) next += k;
    if (next == end || next >= s.size()) continue;
    const uint32_t following = read_utf8(s, next, &k);
    const bool single_dot = c == '.' && end == i + 1;
    if (single_dot && (is_abbreviation(word) || (first_word && all_digits(word)))) continue;
    if (!strong && is_lower(following)) continue;
    flush();
  }
  flush();
  return out;
}

// Phần áp dụng được cho chữ Việt và Anh trong preprocess.sh đi kèm gói OPUS-MT.
std::string normalize_opus(const std::string& s) {
  std::string out;
  for (size_t i = 0, n; i < s.size(); i += n) {
    const uint32_t c = read_utf8(s, i, &n);
    if (c == 0x201C || c == 0x201D) out += '"';
    else if (c == 0x2019) out += '\'';
    else if (c == 0x2026) out += "...";
    else if (c == 0x2060 || c == 0x200B || c == 0xFEFF) continue;
    else if (c < 32 || c == 127 || (c >= 0x80 && c < 0xA0 && n > 1)) out += ' ';
    else out.append(s, i, n);
  }
  return collapse_spaces(out);
}

Translator::Translator(const std::string& dir) : config_(read_config(dir)) {
  source_ = load_tokenizer(config_.path("source_spm"));
  target_ = load_tokenizer(config_.path("target_spm"));
  engine_ = load_engine(config_);
}

Translator::~Translator() = default;

Result Translator::translate(const std::string& utf8) {
  const uint64_t ticket = current_.fetch_add(1) + 1;
  const auto cancelled = [&] { return cancelled_.load(std::memory_order_relaxed) == ticket; };
  const auto start = Clock::now();
  const size_t limit = config_.number("max_source_tokens"), factor = config_.number("max_length_factor");
  const bool opus = config_.get("normalize") == "opus";
  const std::string& prefix = config_.get("source_prefix");

  Result result;
  bool line_start = true;
  for (const Sentence& sentence : split_sentences(utf8)) {
    if (sentence.line_break) {
      result.text += '\n';
      line_start = true;
      continue;
    }
    const auto t0 = Clock::now();
    std::vector<std::string> pieces;
    if (!source_->Encode(opus ? normalize_opus(sentence.text) : sentence.text, &pieces).ok())
      throw Error(Code::kNative, "encode");
    const auto chunks = wrap(std::move(pieces), limit);
    result.tokenize_ns += ns(t0, Clock::now());

    for (std::vector<std::string> chunk : chunks) {
      if (chunk.empty()) continue;
      if (cancelled()) throw Error(Code::kCancelled, "cancelled");
      result.source_tokens += chunk.size();
      if (!prefix.empty()) chunk.insert(chunk.begin(), prefix);
      const auto t1 = Clock::now();
      const Decoded decoded = engine_->infer(chunk, factor * (chunk.size() + 1), cancelled);
      const auto t2 = Clock::now();
      if (cancelled()) throw Error(Code::kCancelled, "cancelled");
      std::string text;
      if (!target_->Decode(decoded.pieces, &text).ok()) throw Error(Code::kNative, "decode");
      if (!text.empty()) {
        if (!line_start) result.text += ' ';
        result.text += text;
        line_start = false;
      }
      result.target_tokens += decoded.pieces.size();
      result.truncated |= decoded.truncated;
      result.infer_ns += ns(t1, t2);
      result.detokenize_ns += ns(t2, Clock::now());
    }
  }
  result.total_ns = ns(start, Clock::now());
  return result;
}

void Translator::cancel() { cancelled_.store(current_.load()); }

}  // namespace vpmt
