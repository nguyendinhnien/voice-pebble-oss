// Công cụ đánh giá trên host. Đọc mỗi dòng một đoạn từ stdin, in TSV: token nguồn, token đích, cắt cụt, bốn mốc us, bản dịch.
// Trong đầu vào và đầu ra, "\n" viết thoát là hai ký tự \ và n.
#include <sys/resource.h>

#include <chrono>
#include <cstdio>
#include <iostream>

#include "translator.h"

static std::string replace(std::string s, const std::string& from, const std::string& to) {
  for (size_t at = 0; (at = s.find(from, at)) != std::string::npos; at += to.size()) s.replace(at, from.size(), to);
  return s;
}

int main(int argc, char** argv) {
  if (argc != 2) return std::fprintf(stderr, "usage: %s <model dir> < lines\n", argv[0]), 2;
  try {
    const auto start = std::chrono::steady_clock::now();
    vpmt::Translator translator(argv[1]);
    const double load = std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - start).count();
    rusage usage;
    getrusage(RUSAGE_SELF, &usage);
    std::fprintf(stderr, "engine=%s load_ms=%.1f peak_after_load_kb=%ld\n", vpmt::engine_name(), load, usage.ru_maxrss);
    for (std::string line; std::getline(std::cin, line);) {
      const vpmt::Result r = translator.translate(replace(line, "\\n", "\n"));
      std::printf("%lld\t%lld\t%d\t%lld\t%lld\t%lld\t%lld\t%s\n", (long long)r.source_tokens, (long long)r.target_tokens,
                  r.truncated, (long long)r.tokenize_ns / 1000, (long long)r.infer_ns / 1000,
                  (long long)r.detokenize_ns / 1000, (long long)r.total_ns / 1000, replace(r.text, "\n", "\\n").c_str());
    }
    getrusage(RUSAGE_SELF, &usage);
    std::fprintf(stderr, "peak_kb=%ld\n", usage.ru_maxrss);
  } catch (const vpmt::Error& e) {
    return std::fprintf(stderr, "error %d: %s\n", (int)e.code, e.what()), 1;
  } catch (const std::exception& e) {
    return std::fprintf(stderr, "error: %s\n", e.what()), 1;
  }
}
