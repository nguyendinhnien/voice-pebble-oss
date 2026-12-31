package vn.voicepebble.mt;

import java.io.File;
import java.io.FileInputStream;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.util.concurrent.atomic.AtomicReference;

/** Kiểm hợp đồng API trên host, qua đúng lớp Java và cầu JNI sẽ đóng gói. Không chấm chất lượng. */
final class Check {
    private static int passed;

    private static void that(boolean ok, String name) {
        if (!ok) throw new AssertionError("KHÔNG ĐẠT: " + name);
        passed++;
        System.out.println("đạt  " + name);
    }

    private interface Body { void run() throws Exception; }

    private static void fails(Translator.MtException.Code code, String name, Body body) throws Exception {
        try {
            body.run();
        } catch (Translator.MtException e) {
            that(e.code == code, name + " → " + e.code);
            return;
        }
        throw new AssertionError("KHÔNG ĐẠT: " + name + " không ném lỗi");
    }

    public static void main(String[] args) throws Exception {
        File assets = new File(args[0]), root = Files.createTempDirectory("mt-check").toFile();
        ModelFiles.Assets source = name -> new FileInputStream(new File(assets, name));
        System.out.println("engine " + Translator.engine());
        for (Translator.Direction direction : Translator.Direction.values()) run(source, root, direction);
        System.out.println(passed + " kiểm tra đạt");
    }

    private static void run(ModelFiles.Assets source, File root, Translator.Direction direction) throws Exception {
        boolean toEnglish = direction == Translator.Direction.VI_EN;
        String text = toEnglish ? "Cuộc họp dời sang thứ Hai." : "The meeting is moved to Monday.";
        File dir = ModelFiles.install(source, root, direction);
        long stamp = new File(dir, "mt.cfg").lastModified();
        that(ModelFiles.install(source, root, direction).equals(dir) && new File(dir, "mt.cfg").lastModified() == stamp,
                direction.id + ": install lần hai không chép lại");

        long start = System.nanoTime();
        Translator translator = Translator.load(dir, direction);
        System.out.printf("host %s: nạp %d ms, gồm kiểm SHA256%n", direction.id, (System.nanoTime() - start) / 1_000_000);
        Translator.Result first = translator.translate(text);
        that(first.text.contains(toEnglish ? "Monday" : "thứ Hai") || first.text.contains("thứ hai"), direction.id + ": dịch câu mẫu: " + first.text);
        that(first.sourceTokens > 0 && first.targetTokens > 0 && !first.truncated, direction.id + ": đếm token");
        that(first.tokenizeNs > 0 && first.inferNs > 0 && first.detokenizeNs > 0
                && first.totalNs >= first.tokenizeNs + first.inferNs + first.detokenizeNs, direction.id + ": tách ba mốc thời gian");
        that(translator.translate(text).text.equals(first.text), direction.id + ": dịch lại cho cùng kết quả");

        Translator.Result empty = translator.translate("");
        that(empty.text.isEmpty() && empty.sourceTokens == 0 && empty.inferNs == 0, direction.id + ": chuỗi rỗng không gọi model");
        that(translator.translate(" \t ").text.isEmpty(), direction.id + ": khoảng trắng trả chuỗi rỗng");
        String[] lines = translator.translate(text + "\n\n" + text).text.split("\n", -1);
        that(lines.length == 3 && lines[0].equals(first.text) && lines[1].isEmpty() && lines[2].equals(first.text), direction.id + ": giữ xuống dòng");
        translator.translate("\ud83d");
        translator.translate("🎉 a\u0000b");
        that(true, direction.id + ": ký tự lẻ, emoji và NUL không làm hỏng");
        fails(Translator.MtException.Code.TOO_LONG, direction.id + ": quá 2.000 đơn vị", () -> translator.translate("a".repeat(2001)));

        String word = toEnglish ? "chúng tôi kiểm tra kho hàng " : "we check the warehouse again ";
        String longText = word.repeat(2000 / word.length());
        long full = translator.translate(longText).totalNs;
        AtomicReference<Object> outcome = new AtomicReference<>();
        Thread worker = new Thread(() -> {
            try {
                outcome.set(translator.translate(longText));
            } catch (Exception e) {
                outcome.set(e);
            }
        });
        worker.start();
        Thread.sleep(Math.max(20, full / 4_000_000));
        long cancelledAt = System.nanoTime();
        translator.cancel();
        worker.join();
        long delay = (System.nanoTime() - cancelledAt) / 1_000_000;
        that(outcome.get() instanceof Translator.MtException
                && ((Translator.MtException) outcome.get()).code == Translator.MtException.Code.CANCELLED,
                direction.id + ": huỷ giữa chừng → CANCELLED");
        System.out.printf("host %s: đoạn dài %d ms, trễ huỷ %d ms%n", direction.id, full / 1_000_000, delay);
        translator.cancel();
        that(translator.translate(text).text.equals(first.text), direction.id + ": dùng tiếp sau khi huỷ, huỷ lúc rảnh không ảnh hưởng");

        translator.close();
        translator.close();
        translator.cancel();
        that(true, direction.id + ": close hai lần");
        fails(Translator.MtException.Code.CLOSED, direction.id + ": dịch sau close", () -> translator.translate(text));
        for (int i = 0; i < 3; i++) Translator.load(dir, direction).close();
        that(true, direction.id + ": nạp và đóng lặp lại");

        Translator.Direction other = toEnglish ? Translator.Direction.EN_VI : Translator.Direction.VI_EN;
        fails(Translator.MtException.Code.CORRUPT, direction.id + ": sai chiều", () -> Translator.load(dir, other));
        File largest = null;
        for (File file : dir.listFiles()) if (largest == null || file.length() > largest.length()) largest = file;
        try (RandomAccessFile file = new RandomAccessFile(largest, "rw")) {
            file.seek(file.length() / 2);
            int old = file.read();
            file.seek(file.length() / 2);
            file.write(old ^ 1);
        }
        fails(Translator.MtException.Code.CORRUPT, direction.id + ": lật một bit trong model", () -> Translator.load(dir, direction));
        Files.delete(largest.toPath());
        fails(Translator.MtException.Code.MISSING, direction.id + ": thiếu tệp", () -> Translator.load(dir, direction));
        ModelFiles.delete(dir);
        fails(Translator.MtException.Code.MISSING, direction.id + ": thiếu thư mục", () -> Translator.load(dir, direction));
    }
}
