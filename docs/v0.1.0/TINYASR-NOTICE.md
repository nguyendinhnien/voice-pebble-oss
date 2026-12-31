# QA · Kiểm xuất xứ Android-sysroot.txt

Ngày 30/12/2026 lúc 19:59 +07, kiểm độc lập tệp đã đóng gói trong APK c357297. [Google repository2-3.xml](https://dl.google.com/android/repository/repository2-3.xml) công bố NDK r28c 28.2.13676358 Linux, ZIP 722261334 byte và SHA1 a7b54a5de87fecd125a17d54f73c446199e72a64 **cho toàn ZIP**. Chỉ tải dải byte từ HTTPS Google bằng curl với kiểm TLS mặc định, không kiểm được SHA1 cả ZIP trong lần này. Các SHA256 dưới đây đều do nhóm tự tính, không phải do Google ký hoặc công bố.

[android-ndk-r28c-linux.zip](https://dl.google.com/android/repository/android-ndk-r28c-linux.zip) trả HTTP 206 Content-Range bytes 343293978-343333000/722261334 (39023 byte, SHA256 0a7ac1e18842555610510cdf560c816fa3ca50072335527767292c07734fa4b0). Dải thứ hai 701586002-701586300 lấy android-ndk-r28c/source.properties, Pkg.Revision 28.2.13676358. [Script QA](TINYASR-check-notice.sh) đọc trực tiếp local header trong hai dải tải lại, kiểm tên, method Deflate, độ dài, CRC32, không dùng code giải nén từ inputs.py. Entry NOTICE nén 38747 byte, CRC32 fa39ee2f trùng central directory đã dùng ở prepare. Không dùng NOTICE cấp gốc NDK.

| Bản đối chiếu | Byte | SHA256 | cmp với bản Google |
|---|---:|---|---|
| android-ndk-r28c/toolchains/llvm/prebuilt/linux-x86_64/sysroot/NOTICE | 494921 | 2905ac5c59628352af990c748a8f4c3675a04f36eca7914612e3068661d2c6a6 | gốc |
| tinyasr/.work/sysroot/NOTICE | 494921 | 2905ac5c59628352af990c748a8f4c3675a04f36eca7914612e3068661d2c6a6 | 0 |
| tinyasr/prepared/assets/tinyasr/licenses/Android-sysroot.txt | 494921 | 2905ac5c59628352af990c748a8f4c3675a04f36eca7914612e3068661d2c6a6 | 0 |
| assets/tinyasr/licenses/Android-sysroot.txt trong APK spike | 494921 | 2905ac5c59628352af990c748a8f4c3675a04f36eca7914612e3068661d2c6a6 | 0 |

Từ root có đầu ra prepare và APK, dùng Python 3 mặc định, curl, unzip, cmp, sha256sum. Không cần tạo lại APK. Lần kiểm trả cmp OK cả ba, SHA256 APK giữ nguyên fdff75632179c786111e71bb5c7bdba71bb16142e474a3732c83554bb73321d1. Không cần sửa nguồn. Chưa kiểm APK notebook.

```sh
curl -qfsSL --proto '=https' https://dl.google.com/android/repository/repository2-3.xml | grep -B8 'android-ndk-r28c-linux.zip'
bash docs/v0.1.0/TINYASR-check-notice.sh spike/build/voice-pebble-tinyasr-spike.apk tinyasr/.work/sysroot/NOTICE tinyasr/prepared/assets/tinyasr/licenses/Android-sysroot.txt
```

Khi kiểm notebook, đổi đối số đầu thành đường dẫn APK thực và đối chiếu hash APK riêng của core. Nếu có toàn bộ ZIP tải độc lập, có thể kiểm thêm như sau (không chạy trong spike).

```sh
curl -qfsSL --proto '=https' https://dl.google.com/android/repository/android-ndk-r28c-linux.zip -o spike/.work/ndk-full.zip
echo 'a7b54a5de87fecd125a17d54f73c446199e72a64  spike/.work/ndk-full.zip' | sha1sum -c - &&
unzip -p spike/.work/ndk-full.zip android-ndk-r28c/toolchains/llvm/prebuilt/linux-x86_64/sysroot/NOTICE | cmp - tinyasr/prepared/assets/tinyasr/licenses/Android-sysroot.txt
```
