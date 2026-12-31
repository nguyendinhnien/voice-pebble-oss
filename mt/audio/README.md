# Mẫu âm cho v0.2

Danh sách đầy đủ: [manifest.tsv](manifest.tsv). Mỗi dòng có mã, lời chuẩn, ngôn ngữ, giọng thật hay tổng hợp, nguồn, revision, giấy phép, câu ghi công, thời lượng, SHA256 và các bước cắt ghép. Tổng 20 mẫu, 5.716.606 byte PCM. Kiểm: `python3 -I mt/audio/verify.py`.

**A và B phải chạy đúng cùng mẫu trong manifest này.** Đây là mẫu phát triển, không phải bộ QA.

## Mẫu so sánh A/B

| Nhóm | Mẫu | Giọng | Nguồn |
|---|---|---|---|
| Câu dài tiếng Việt, 22,6 đến 23,6 s | long-vi1, long-vi2 | Người thật, đọc văn bản | FLEURS test |
| Câu dài tiếng Anh, 19,1 đến 20,8 s | long-en1, long-en2 | Người thật, đọc văn bản | FLEURS test |
| Tiếng Việt có từ mượn internet, web, radio | mix-real1, mix-real2 | Người thật, đọc văn bản | FLEURS test |
| Tiếng Việt xen thuật ngữ công việc | mix-tts1, mix-tts2, mix-tts3 | **Tổng hợp** | Piper vais1000 |
| Nghỉ 2 s giữa câu | pause-vi, pause-en | Người thật, quãng nghỉ do ghép | FLEURS test |
| Im lặng 5 s | silence-zero, silence-noise | Không có lời | Tạo bằng script |

**Khoảng trống về giọng tự nhiên**

- **Câu xen thuật ngữ công việc chỉ có giọng tổng hợp.** Máy đọc từ Anh theo chữ phiên kiểu Việt, ghi ở cột `steps`. Kết quả nhận dạng trên nhóm này không suy ra được cho người thật.
- Có ba bộ giọng thật xen Anh, tôi không dùng bộ nào:
  - [ViMedCSS](https://huggingface.co/datasets/tensorxt/ViMedCSS) gắn nhãn CC BY 4.0, nhưng mỗi đoạn dẫn về một video gốc. Nhãn không chứng minh quyền với giọng và video của người khác.
  - [VietPrism](https://arxiv.org/abs/2609.30005) cũng lấy từ YouTube. Giấy phép dữ liệu: Chưa rõ.
  - [CanVEC](https://github.com/Bak3rLi/CanVEC) phải xin quyền truy cập.
- mix-real chỉ có từ mượn phổ thông, không có thuật ngữ như deadline hay review.
- Mọi giọng thật đều là đọc văn bản. Chưa có hội thoại tự nhiên, nói vấp, nói chồng hay tiếng ồn thật.
- Quãng nghỉ là số 0 chèn vào, không phải người nói tự ngừng.
- Nhãn giới tính của FLEURS tiếng Việt trong tập test chỉ có nam.

**Luật chọn** viết sẵn ở đầu [make_ab.py](make_ab.py), trước khi chạy mẫu nào qua ASR hay model dịch. Tôi chỉ xét clip nằm trọn trong phần đầu của `test.tar.gz`: 79.577.088 byte tiếng Việt (122 clip), 97.161.216 byte tiếng Anh (220 clip). Dựng lại hai lần cho cùng từng byte.

**Giấy phép**

- FLEURS: CC BY 4.0, theo [README ở revision 70bb2e8](https://huggingface.co/datasets/google/fleurs/blob/70bb2e84b976b7e960aa89f1c648e09c59f894dd/README.md). Phải ghi công, và nêu các thay đổi ở cột `steps`.
- Giọng vais1000: dữ liệu CC BY 4.0, theo [MODEL_CARD](https://huggingface.co/rhasspy/piper-voices/blob/b35e8d70c72a6e090b48d2886a80bce91d8a9593/vi/vi_VN/vais1000/medium/MODEL_CARD). piper-tts là GPL-3.0, chỉ chạy trên host để tạo âm thanh, không đóng gói.
- Loại: giọng Piper 25hours_single (giấy phép không rõ) và vivos (CC BY-NC-SA).

## Mẫu "Happy New Year" và đối chứng

PCM16LE, mono, 16 kHz, không có header. Chuyển từ tệp gốc trên Wikimedia Commons bằng ffmpeg 9.0.2, không cắt, không đổi tốc độ. Giọng người thật do người đăng tự thu và cấp phép. Chỉ dùng cho app đo và kiểm trên host, không đóng vào sản phẩm.

| Tệp | Lời | Người đăng | Giấy phép ghi trên trang tệp |
|---|---|---|---|
| hny-human.pcm | Happy New Year | Flame, not lame | CC0 (`cc-zero`) |
| hny-jimbo.pcm | Merry Christmas and a Happy New Year | Jimbo Wales | Public domain (`PD-self`) |
| ctl-penalty.pcm | Death penalty | Flame, not lame | CC0 |
| ctl-pen.pcm | Fountain pen | Flame, not lame | CC0 |
| ctl-lunch.pcm | Lunch lady | Flame, not lame | CC0 |
| ctl-widow.pcm | Merry widow | Flame, not lame | CC0 |
| ctl-bleeds.pcm | If it bleeds, it leads | Flame, not lame | CC0 |

- Tên tệp gốc và SHA1 do Commons công bố: [sources.tsv](sources.tsv). SHA256 của PCM: [pcm.sha256](pcm.sha256).
- Tạo lại: `python3 -I mt/audio/fetch.py`, rồi `(cd mt/audio && sha256sum -c pcm.sha256)`. Bản ffmpeg khác có thể cho byte khác.
- Bốn câu đối chứng ngắn dài 1,22 đến 1,27 s, cùng người nói với hny-human (1,22 s).
- Không cắt khoảng lặng đầu và cuối. Bench cần khoảng lặng thì chèn số 0 và ghi số mẫu đã chèn.
