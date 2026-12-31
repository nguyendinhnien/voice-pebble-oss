# mt · dịch Việt ↔ Anh offline

Spike cho v0.2. Chưa nối vào ứng dụng. Có hai engine, build độc lập, mỗi APK một engine.

| Engine | Vai trò | Model | Chạy trên |
|---|---|---|---|
| `marian` | Chính | Firefox Translations, int8 | browsermt/marian-dev |
| `ct2` | Dự phòng | OPUS-MT opus+bt, int8 | CTranslate2 4.9.5 |

Tài liệu: [so sánh](../docs/v0.2/models/CANDIDATES.md), [hồ sơ tệp và giấy phép](../docs/v0.2/models/DOSSIER.md), [hồ sơ phân phối APK đo](../docs/v0.2/models/PACKAGE.md), [build arm64 trên CI](../docs/v0.2/models/CI-ARM64.md), [API](../docs/v0.2/models/API.md).

## Build trên CI

Ba bước tách rời cho mỗi engine. Bước sau dùng lại kết quả bước trước. Engine này hỏng không ảnh hưởng engine kia.

```bash
# NDK r28c phải nằm ở $ANDROID_HOME/ndk/28.2.13676358. Lệnh cài và các bẫy: docs/v0.2/models/CI-ARM64.md
mt/build-marian.sh sources
mt/build-marian.sh native arm64-v8a      # không cần model
mt/build-marian.sh models                # không cần NDK

mt/build-ct2.sh sources
mt/build-ct2.sh native arm64-v8a
python3.12 -m venv "$RUNNER_TEMP/ct2" && "$RUNNER_TEMP/ct2/bin/pip" install --require-hashes -r mt/ct2.requirements.txt
PYTHON="$RUNNER_TEMP/ct2/bin/python" mt/build-ct2.sh models
```

- Runner `ubuntu-24.04` có sẵn CMake, Ninja, unzip và Python 3.12. NDK r28c **không có sẵn**. Runner đặt sẵn `ANDROID_NDK_HOME` là NDK 27, script tự bỏ qua bản sai.
- Đầu ra: `mt/prepared/<engine>/`. Nhật ký: `mt/.work/build/<engine>/*.log`. Nên lưu cả hai làm artifact.
- `JOBS=2` giảm RAM khi biên dịch.
- Mọi đầu vào ghim commit và SHA256. Sai băm thì script dừng.
- Bước native dừng nếu thư viện không căn trang 16 KiB, lộ ký hiệu ngoài JNI, hoặc cần thư viện lạ.

Đóng gói APK:

- Thêm `include(":mt")` vào `settings.gradle.kts`. Tệp này ngoài phạm vi của mt.
- Chọn engine: `-Pmt.engine=marian` hoặc `-Pmt.engine=ct2`. Thiếu tệp thì Gradle dừng ở `verifyMt`.
- `MT-NOTICE.txt` của đúng engine tự vào assets.

## Chạy trên host Linux

Dùng cùng lớp bọc và cầu JNI. Số đo chỉ mang nhãn host.

```bash
export JAVA_HOME=<JDK 17>
mt/build-marian.sh sources && mt/build-marian.sh native host && mt/build-marian.sh models
mt/host/check.sh marian                                   # hợp đồng API, huỷ, tệp hỏng
echo "Xin chào." | mt/.work/build/marian/host/vpmt-cli mt/prepared/marian/assets/mt/vi-en
python3 -I mt/eval/evaluate.py frozen mt/.work/build/marian/host/vpmt-cli mt/prepared/marian/assets/mt out.tsv
```

## Thư mục

| Đường dẫn | Nội dung |
|---|---|
| `*.sources.tsv`, `*.models.tsv`, `ct2.models.sha256`, `ct2.requirements.txt` | Danh sách ghim |
| `patches/<engine>/` | Bản vá mã nguồn bên thứ ba |
| `native/` | Lớp bọc C++, cầu JNI, công cụ dòng lệnh |
| `src/main/java/` | API Java |
| `host/` | Kiểm trên host |
| `eval/` | Bộ câu đã khoá, script chấm, kết quả |
| `audio/` | Âm thanh thử có giấy phép |
| `notices/<engine>/` | NOTICE đóng vào APK, sinh bằng `tools/notices.sh` |
