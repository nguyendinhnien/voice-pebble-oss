package vn.voicepebble.tinyasr;

import android.content.Context;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CancellationException;
import java.util.zip.GZIPInputStream;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Vietnamese only. Serialize work off the UI and capture threads. Always close on the worker. */
public final class TinyAsr implements Closeable {
    interface Assets { InputStream open(String name) throws IOException; }

    private final float[] pcm = new float[16000];
    private final StringBuilder committed = new StringBuilder();
    private String displayed = "";
    private volatile boolean cancelled;
    private long model;
    private long stream;

    public TinyAsr(Context context) throws IOException {
        this(name -> context.getAssets().open(name));
    }

    TinyAsr(Assets assets) throws IOException {
        try {
            System.loadLibrary("vp_asr");
        } catch (UnsatisfiedLinkError e) {
            throw new IllegalStateException("TinyASR ABI", e);
        }
        ByteBuffer asr = inflate(assets, "vi.tzf.gz", 41179177);
        try {
            ByteBuffer vad = inflate(assets, "silero_vad.onnx.gz", 2204103);
            try {
                model = checked(load(asr, vad));
            } finally {
                release(vad);
            }
        } finally {
            release(asr);
        }
    }

    // Use temporary native buffers instead of a large managed byte[] or persistent copies.
    private static ByteBuffer inflate(Assets assets, String name, int size) throws IOException {
        ByteBuffer target = allocate(size);
        if (target == null) throw new IOException("Model allocation");
        try (InputStream source = assets.open("tinyasr/" + name);
             InputStream in = new GZIPInputStream(source, 65536)) {
            byte[] buffer = new byte[65536];
            int count;
            while ((count = in.read(buffer)) != -1) {
                if (count > target.remaining()) throw new IOException("Oversize model");
                target.put(buffer, 0, count);
            }
            if (target.hasRemaining()) throw new IOException("Truncated model");
            return target;
        } catch (Throwable e) {
            release(target);
            throw e;
        }
    }

    private static long checked(long value) {
        if (value == 0) throw new IllegalStateException("TinyASR initialization");
        return value;
    }

    private void check() {
        if (cancelled) throw new CancellationException();
        if (model == 0) throw new IllegalStateException("Closed");
    }

    public synchronized void start() {
        check();
        if (stream != 0) throw new IllegalStateException("Already started");
        committed.setLength(0);
        displayed = "";
        stream = checked(begin(model, true));
    }

    /** Signed PCM16 mono at 16 kHz. Returns a full snapshot or null if unchanged. */
    public synchronized String push(short[] samples, int count) {
        check();
        if (stream == 0) throw new IllegalStateException("Not started");
        if (count <= 0 || count > pcm.length || count > samples.length)
            throw new IllegalArgumentException("Invalid sample count");
        for (int i = 0; i < count; ++i) pcm[i] = samples[i] / 32768f;
        String previous = displayed;
        update(feed(stream, true, pcm, count));
        check();
        return displayed.equals(previous) ? null : displayed;
    }

    public synchronized String finish() {
        check();
        if (stream == 0) throw new IllegalStateException("Not started");
        try {
            update(end(stream, true));
            check();
            return displayed;
        } finally {
            destroy(stream, true);
            stream = 0;
        }
    }

    private void update(byte[] json) {
        if (json == null) throw new IllegalStateException("No event array");
        if (json.length == 2) return; // []
        try {
            JSONArray events = new JSONArray(new String(json, StandardCharsets.UTF_8));
            for (int i = 0; i < events.length(); ++i) {
                JSONObject e = events.getJSONObject(i);
                switch (e.getString("type")) {
                    case "commit":
                    case "replace":
                        if ("replace".equals(e.getString("type"))) committed.setLength(0);
                        append(committed, e.getJSONArray("words"));
                        displayed = committed.toString();
                        break;
                    case "partial":
                        StringBuilder text = new StringBuilder(committed);
                        append(text, e.getJSONArray("open"));
                        append(text, e.getJSONArray("tail"));
                        displayed = text.toString();
                        break;
                    case "eou": break;
                    default: throw new IllegalStateException("Unexpected event");
                }
            }
        } catch (JSONException e) {
            throw new IllegalStateException("Invalid ASR event");
        }
    }

    private static void append(StringBuilder text, JSONArray words) throws JSONException {
        for (int i = 0; i < words.length(); ++i) {
            JSONObject word = words.getJSONObject(i);
            if (text.length() != 0 && !word.optBoolean("join", false)) text.append(' ');
            text.append(word.getString("text"));
        }
    }

    /** Reads a closed, private, headerless PCM16LE file. Never writes, renames or deletes it. */
    public synchronized String secondPass(File file) throws IOException {
        check();
        if (stream != 0) throw new IllegalStateException("Finish live stream first");
        long pass = checked(begin(model, false));
        try (FileInputStream in = new FileInputStream(file)) {
            StringBuilder text = new StringBuilder();
            ByteBuffer block = ByteBuffer.allocate(8192).order(ByteOrder.LITTLE_ENDIAN);
            while (true) {
                check();
                int n = in.getChannel().read(block);
                if (n == -1) break;
                block.flip();
                int count = block.remaining() / 2;
                for (int i = 0; i < count; ++i) pcm[i] = block.getShort() / 32768f;
                block.compact(); // keep an odd trailing byte across short reads
                check();
                if (count > 0) feed(pass, false, pcm, count);
                drain(pass, text);
            }
            if (block.position() != 0) throw new EOFException("Incomplete PCM16 sample");
            check();
            end(pass, false);
            drain(pass, text);
            check();
            return text.toString();
        } finally {
            destroy(pass, false);
        }
    }

    private void drain(long pass, StringBuilder text) {
        while (true) {
            check();
            byte[] json = next(pass);
            if (json == null) return;
            try {
                append(text, new JSONArray(new String(json, StandardCharsets.UTF_8)));
            } catch (JSONException e) {
                throw new IllegalStateException("Invalid ASR words");
            }
        }
    }

    /** Non-blocking. In-flight native work finishes before cancellation takes effect. */
    public void cancel() { cancelled = true; }

    @Override public synchronized void close() {
        if (stream != 0) destroy(stream, true);
        if (model != 0) unload(model);
        stream = model = 0;
        committed.setLength(0);
        displayed = "";
        java.util.Arrays.fill(pcm, 0f);
    }

    private static native ByteBuffer allocate(int size);
    private static native void release(ByteBuffer buffer);
    private static native long load(ByteBuffer asr, ByteBuffer vad);
    private static native void unload(long model);
    private static native long begin(long model, boolean live);
    private static native byte[] feed(long handle, boolean live, float[] samples, int count);
    private static native byte[] end(long handle, boolean live);
    private static native byte[] next(long handle);
    private static native void destroy(long handle, boolean live);
}
