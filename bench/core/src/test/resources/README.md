# Kết quả engine thật dùng trong test

Đầu ra của hai lượt TinyASR (`c2e03f26442ab2e4b9e14c3919a85eede2f86d84`) trên host Linux, ngày 30/12/2026. Chỉ có chữ, mốc giờ và lời chuẩn. Không có âm thanh. Model `vi` và `en-ru-uk`, bản ghim ở `tinyasr/inputs.sha256` và `bench/inputs.tsv`.

| Tệp | Âm vào | Bản ghi |
|---|---|---|
| `replay-en.jsonl` | Sáu clip Commons nối bằng khoảng lặng | 5 |
| `replay-ab.jsonl` | Bộ của mt (`mt/audio/manifest.tsv`): nguyên mẫu, nối câu, lặp câu, cắt đôi ở chỗ tạm dừng | 36 |
| `replay-fleurs.jsonl` | 44 câu FLEURS và 23 lượt chạy clip Commons ngắn | 67 |
| `replay-repeats.jsonl` | Năm lượt chạy lặp không có trong `replay-fleurs.jsonl`, xem dưới | 5 |
| `replay-stop.jsonl` | Chữ tạm cuối cùng và kết quả chốt. 44 câu FLEURS cắt ở 35%, 60%, 85% (132 bản) và 91 bản ghi hết tự nhiên | 223 |

Hai tệp nhãn đặt tay, "chỗ đổi có tên thật hay không": `replay-stop-names.tsv` cho 24 ca của kết quả chốt, `replay-second-names.tsv` cho các đoạn của lượt hai.

**Vì sao chỉ có 23 lượt clip ngắn mà không phải 28.** Bảy clip chạy bốn lượt. Bộ lọc khi gom dữ liệu đã bỏ lượt nào có kết quả lượt hai giống hệt một lượt trước của cùng clip. Năm lượt bị bỏ: `ctl-pen` ba lượt, `ctl-penalty` một lượt, `hny-jimbo` một lượt. Bốn lượt đầu có lượt hai rỗng. Bỏ chúng làm số ca rỗng thấp hơn thực tế: 6 thay vì 10. Các bảng giữ số đã thống nhất, test `whatTheRepeatedRunsWouldAdd` cho biết phần chênh.

Nguồn và giấy phép:

- FLEURS, Google (Conneau et al., 2022), CC BY 4.0. Lời chuẩn lấy nguyên. Âm đã đổi sang PCM 16 bit, một số bản được nối hoặc cắt.
- Clip ngắn tiếng Anh từ Wikimedia Commons, tác giả Flame, not lame và Jimbo Wales, CC0 hoặc phạm vi công cộng.
- Ba câu `mix-tts` là giọng tổng hợp vais1000 của Piper, huấn luyện từ VAIS1000 (CC BY 4.0).

Từng clip có liên kết gốc, giấy phép và các bước biến đổi trong `mt/audio/manifest.tsv`. Không có giọng hay ghi chú của người dùng.

## `moto-39983d6.jsonl`

Sáu lượt "Thử app" trên Moto ngày 31/12/2026, app ở `39983d6`. Chỉ giữ các trường cần để đếm: tên tệp, lượt, `valid`, `problems`, `exit`, cắm sạc, máy bay và độ sáng. Không có số đo, chữ hay âm thanh. Dùng trong `TallyTest`.

## `continuous/`

Chữ TinyASR đưa ra cho năm mẫu nói liền trong `mt/audio` (FLEURS, CC BY 4.0), trên host ngày 31/12/2026. Mỗi dòng: mốc âm tính bằng mili giây, loại (`P` chữ tạm, `C` đoạn chốt, `S` hết âm), số đoạn, chữ. Mốc là lúc âm tới, coi như nhận dạng không tốn thời gian. Dùng trong `ContinuousTest`.
