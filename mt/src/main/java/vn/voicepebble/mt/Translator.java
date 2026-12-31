package vn.voicepebble.mt;

import java.io.Closeable;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;

/**
 * Một thể hiện giữ đúng một chiều dịch. Mọi lệnh trừ {@link #cancel()} chạy trên một worker,
 * không chạy trên UI hay luồng audio. Mô tả đầy đủ: docs/v0.2/models/API.md.
 */
public final class Translator implements Closeable {
    public static final int MAX_SOURCE_LENGTH = 2000;

    public enum Direction {
        VI_EN("vi-en"), EN_VI("en-vi");

        /** Tên thư mục dưới assets/mt và giá trị direction trong mt.cfg. */
        public final String id;

        Direction(String id) {
            this.id = id;
        }
    }

    public static final class Result {
        public final String text;
        public final int sourceTokens, targetTokens;
        /** Có câu dừng vì chạm trần độ dài đầu ra. */
        public final boolean truncated;
        public final long tokenizeNs, inferNs, detokenizeNs, totalNs;

        private Result(String text, long[] stats) {
            this.text = text;
            sourceTokens = (int) stats[0];
            targetTokens = (int) stats[1];
            truncated = stats[2] != 0;
            tokenizeNs = stats[3];
            inferNs = stats[4];
            detokenizeNs = stats[5];
            totalNs = stats[6];
        }
    }

    public static final class MtException extends IOException {
        /** Thứ tự khớp vpmt::Code trong engine.h. */
        public enum Code { MISSING, CORRUPT, UNSUPPORTED, TOO_LONG, CANCELLED, CLOSED, NATIVE }

        public final Code code;

        MtException(Code code, String message) {
            super(code + ": " + message);
            this.code = code;
        }

        /** Gọi từ JNI. */
        private MtException(int code, String message) {
            this(Code.values()[code], message);
        }
    }

    private static boolean loaded;

    /** Khoá này chỉ giữ rất ngắn, để cancel() không phải đợi translate(). */
    private final Object handleLock = new Object();
    private long handle;

    private Translator(long handle) {
        this.handle = handle;
    }

    /** dir chứa đúng các tệp của một chiều, chép nguyên từ assets/mt/&lt;chiều&gt;. */
    public static Translator load(File dir, Direction direction) throws MtException {
        verify(dir, direction);
        loadLibrary();
        return new Translator(nativeLoad(dir.getPath().getBytes(StandardCharsets.UTF_8)));
    }

    /** "marian" hoặc "ct2", để ghi vào báo cáo đo. */
    public static String engine() throws MtException {
        loadLibrary();
        return nativeEngine();
    }

    public synchronized Result translate(String source) throws MtException {
        if (handle == 0) throw new MtException(MtException.Code.CLOSED, "translate");
        if (source.length() > MAX_SOURCE_LENGTH) {
            throw new MtException(MtException.Code.TOO_LONG, source.length() + " > " + MAX_SOURCE_LENGTH);
        }
        long[] stats = new long[7];
        byte[] text = nativeTranslate(handle, source.getBytes(StandardCharsets.UTF_8), stats);
        return new Result(new String(text, StandardCharsets.UTF_8), stats);
    }

    public void cancel() {
        synchronized (handleLock) {
            if (handle != 0) nativeCancel(handle);
        }
    }

    @Override
    public synchronized void close() {
        synchronized (handleLock) {
            if (handle != 0) nativeFree(handle);
            handle = 0;
        }
    }

    private static synchronized void loadLibrary() throws MtException {
        if (loaded) return;
        try {
            System.loadLibrary("vpmt");
            loaded = true;
        } catch (UnsatisfiedLinkError e) {
            throw new MtException(MtException.Code.UNSUPPORTED, "libvpmt");
        }
    }

    /** Model hỏng có thể làm engine đọc ngoài vùng nhớ, nên phải kiểm hết trước khi gọi native. */
    private static void verify(File dir, Direction direction) throws MtException {
        List<String> lines, config;
        try {
            lines = Files.readAllLines(new File(dir, "files.sha256").toPath(), StandardCharsets.UTF_8);
            config = Files.readAllLines(new File(dir, "mt.cfg").toPath(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new MtException(MtException.Code.MISSING, "files.sha256, mt.cfg");
        }
        boolean sealed = false;
        for (String line : lines) {
            if (!line.matches("[0-9a-f]{64}  [\\w.-]+")) throw new MtException(MtException.Code.CORRUPT, "files.sha256");
            String name = line.substring(66);
            File file = new File(dir, name);
            if (!file.isFile()) throw new MtException(MtException.Code.MISSING, name);
            if (!sha256(file).equals(line.substring(0, 64))) throw new MtException(MtException.Code.CORRUPT, name);
            sealed |= name.equals("mt.cfg");
        }
        if (!sealed || !config.contains("direction=" + direction.id)) {
            throw new MtException(MtException.Code.CORRUPT, "mt.cfg");
        }
    }

    private static String sha256(File file) throws MtException {
        try (InputStream in = new FileInputStream(file)) {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[1 << 16];
            for (int n; (n = in.read(buffer)) > 0; ) digest.update(buffer, 0, n);
            StringBuilder hex = new StringBuilder(64);
            for (byte b : digest.digest()) hex.append(Character.forDigit(b >> 4 & 15, 16)).append(Character.forDigit(b & 15, 16));
            return hex.toString();
        } catch (IOException e) {
            throw new MtException(MtException.Code.MISSING, file.getName());
        } catch (NoSuchAlgorithmException e) {
            throw new AssertionError(e);
        }
    }

    private static native String nativeEngine();

    private static native long nativeLoad(byte[] dir) throws MtException;

    private static native byte[] nativeTranslate(long handle, byte[] utf8, long[] stats) throws MtException;

    private static native void nativeCancel(long handle);

    private static native void nativeFree(long handle);
}
