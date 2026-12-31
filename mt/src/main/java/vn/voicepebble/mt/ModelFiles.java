package vn.voicepebble.mt;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/** Chép model từ assets ra tệp thật, vì engine cần đường dẫn. Chạy trên worker. */
public final class ModelFiles {
    /** Trên Android: name -&gt; context.getAssets().open(name). */
    public interface Assets {
        InputStream open(String name) throws IOException;
    }

    private ModelFiles() {}

    /**
     * Trả về thư mục để đưa vào Translator.load. Đã có đúng bản này thì không chép lại.
     * Khi load báo CORRUPT, gọi {@link #delete} rồi install lại một lần.
     */
    public static File install(Assets assets, File root, Translator.Direction direction) throws IOException {
        String prefix = "mt/" + direction.id + "/";
        byte[] list = read(assets, prefix + "files.sha256");
        File target = new File(root, prefix), marker = new File(target, "files.sha256");
        if (marker.isFile() && java.util.Arrays.equals(Files.readAllBytes(marker.toPath()), list)) return target;
        delete(target);
        if (!target.mkdirs()) throw new IOException("mkdirs " + direction.id);
        for (String line : new String(list, StandardCharsets.UTF_8).split("\n")) {
            String name = line.substring(line.lastIndexOf(' ') + 1);
            if (!name.matches("[\\w.-]+")) throw new IOException("files.sha256");
            try (InputStream in = assets.open(prefix + name);
                 OutputStream out = new FileOutputStream(new File(target, name))) {
                copy(in, out);
            }
        }
        // Ghi danh sách sau cùng: chép dở thì lần sau chép lại từ đầu.
        Files.write(marker.toPath(), list);
        return target;
    }

    public static void delete(File directory) throws IOException {
        File[] files = directory.listFiles();
        if (files == null) return;
        for (File file : files) Files.delete(file.toPath());
        Files.delete(directory.toPath());
    }

    private static byte[] read(Assets assets, String name) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (InputStream in = assets.open(name)) {
            copy(in, out);
        }
        return out.toByteArray();
    }

    private static void copy(InputStream in, OutputStream out) throws IOException {
        byte[] buffer = new byte[1 << 16];
        for (int n; (n = in.read(buffer)) > 0; ) out.write(buffer, 0, n);
    }
}
