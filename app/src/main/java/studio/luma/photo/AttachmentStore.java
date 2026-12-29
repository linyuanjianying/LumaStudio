package studio.luma.photo;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.ColorSpace;
import android.graphics.ImageDecoder;
import android.os.SystemClock;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.HashMap;
import java.util.Timer;
import java.util.TimerTask;
import java.util.UUID;
import org.json.JSONException;
import org.json.JSONObject;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.*;
import static studio.luma.photo.Editor.args;

/** One per RuntimeSession. IDs are lookup keys only; never open a path supplied by a client. */
final class AttachmentStore {
    static final int MAX_BASE64 = 409600, MAX_BYTES = 16 * 1024 * 1024;
    private static final int MAX_TOTAL = 2 * MAX_BYTES, MAX_COUNT = 6, MAX_CHUNKS = 256;
    private static final long IDLE_MS = 10 * 60_000L, LIFETIME_MS = 30 * 60_000L;
    private final HashMap<String,Entry> entries = new HashMap<>();
    private final Path dir;
    private Timer timer;
    private boolean closed;

    AttachmentStore(Context context) {
        dir = context.getCacheDir().toPath().resolve("mcp-inbox");
        // Only a crash between create and unlink can leave a name. Never recurse or follow links.
        if (Files.isDirectory(dir, NOFOLLOW_LINKS)) {
            try (var files = Files.newDirectoryStream(dir, "*.part")) {
                for (Path path : files) if (path.getFileName().toString().matches("[a-f0-9-]{36}\\.part")
                        && Files.isRegularFile(path, NOFOLLOW_LINKS)) Files.deleteIfExists(path);
            } catch (IOException | java.nio.file.DirectoryIteratorException ignored) { }
        }
    }

    private static final class Entry {
        final FileChannel file;
        final long created = SystemClock.elapsedRealtime();
        long touched = created;
        int bytes, chunks;
        boolean ready;
        Entry(FileChannel file) { this.file = file; }
        void close() { try { file.close(); } catch (IOException ignored) { } }
    }

    private Entry create() throws IOException {
        if (!Files.isDirectory(dir, NOFOLLOW_LINKS)) Files.createDirectory(dir);
        Path path = dir.resolve(UUID.randomUUID() + ".part");
        FileChannel file = FileChannel.open(path, CREATE_NEW, READ, WRITE, NOFOLLOW_LINKS);
        try {
            // Android/Linux: the inode lives only while this fd is open, including after process death.
            Files.delete(path);
            return new Entry(file);
        } catch (Throwable failure) { file.close(); throw failure; }
    }

    private void startTimer() {
        if (timer != null) return;
        timer = new Timer("Luma-attachment-expiry", true);
        timer.schedule(new TimerTask() {
            @Override public void run() { synchronized (AttachmentStore.this) { expire(); } }
        }, 30_000L, 30_000L);
    }

    private void expire() {
        long now = SystemClock.elapsedRealtime();
        var it = entries.values().iterator();
        while (it.hasNext()) {
            Entry e = it.next();
            if (now - e.touched >= IDLE_MS || now - e.created >= LIFETIME_MS) {
                it.remove(); e.close();
            }
        }
        if (entries.isEmpty() && timer != null) { timer.cancel(); timer = null; }
    }

    synchronized void close() {
        closed = true;
        for (Entry e : entries.values()) e.close();
        entries.clear(); expire();
    }

    synchronized void remove(String imageId) {
        Entry e = entries.remove(imageId);
        if (e != null) e.close();
        expire();
    }

    private static byte[] chunk(Object value) {
        if (value instanceof String s && !s.isEmpty() && s.length() <= MAX_BASE64 && s.length() % 4 == 0) {
            try {
                byte[] data = Base64.getDecoder().decode(s);
                if (Base64.getEncoder().encodeToString(data).equals(s)) return data;
            } catch (IllegalArgumentException ignored) { }
        }
        throw new IllegalArgumentException("data 需为独立编码的标准 Base64，不带前缀或换行，每块最多 300 KiB 原始字节");
    }

    // RuntimeSession calls these on the editor worker. A rejected offset or chunk does not advance
    // the stream. A write failure or an invalid final image invalidates that upload entirely.
    synchronized JSONObject upload(JSONObject a) throws JSONException {
        if(closed)throw new IllegalStateException("MCP 已停止，请重新连接后上传");
        expire();
        boolean first = !a.has("upload_id");
        if ((!first && !(a.opt("upload_id") instanceof String)) || (a.has("final") && !(a.opt("final") instanceof Boolean)))
            throw new IllegalArgumentException("upload_id 或 final 类型错误");
        String id = first ? UUID.randomUUID().toString() : a.getString("upload_id");
        Entry e = entries.get(id);
        if (!first && (e == null || e.ready)) throw new IllegalArgumentException("upload_id 无效或已过期，请重新上传");
        int offset = Editor.integer(a, "offset", first ? 0 : -1, 0, MAX_BYTES);
        if (offset != (first ? 0 : e.bytes)) throw new IllegalArgumentException("offset 须等于上一块返回的 next_offset，首块为 0");
        boolean last = a.optBoolean("final", true);
        byte[] data = chunk(a.opt("data"));
        if (offset + data.length > MAX_BYTES || (!last && offset + data.length == MAX_BYTES)
                || (!first && e.chunks + (last ? 1 : 2) > MAX_CHUNKS))
            throw new IllegalArgumentException("单张最多 16 MiB、256 块，末块必须包含数据");
        int total = 0;
        for (Entry item : entries.values()) total += item.bytes;
        if ((first && entries.size() >= MAX_COUNT) || total + data.length > MAX_TOTAL)
            throw new IllegalStateException("临时图片已满（含未完成上传共 6 张、32 MiB），请先使用或等待过期");
        boolean keep = false;
        try {
            if (first) {
                startTimer();
                e = create(); entries.put(id, e);
            }
            ByteBuffer block = ByteBuffer.wrap(data);
            e.file.position(offset);
            while (block.hasRemaining()) if (e.file.write(block) <= 0) throw new IOException();
            e.bytes += data.length; e.chunks++; e.touched = SystemClock.elapsedRealtime();
            if (!last) {
                JSONObject reply = args("complete", false, "upload_id", id, "next_offset", e.bytes);
                keep = true; return reply;
            }
            // Do a real decode before publishing an image_id, not just a bounds check. Do not
            // retain decoded images in the inbox: the resident quota is for encoded bytes only.
            ByteBuffer source = read(e);
            String mime = format(source);
            Bitmap bitmap = decodeImage(source, mime);
            try {
                JSONObject reply = args("complete", true, "image_id", id, "bytes", e.bytes, "mime_type", mime,
                        "width", bitmap.getWidth(), "height", bitmap.getHeight());
                e.ready = true; keep = true; return reply;
            } finally { bitmap.recycle(); }
        } catch (IOException ex) { throw new IllegalStateException("无法暂存图片，请检查空间并重新上传"); }
        finally { if (!keep) remove(id); }
    }

    /** Returns a new software bitmap owned by the caller. Consume with remove only after commit. */
    synchronized Bitmap decode(String imageId) {
        expire();
        Entry e = entries.get(imageId);
        if (e == null || !e.ready) throw new IllegalArgumentException("image_id 无效、未上传完成或已过期");
        try {
            ByteBuffer source = read(e);
            return decodeImage(source, format(source));
        } catch (IOException ex) {
            remove(imageId); throw new IllegalStateException("暂存图片读取失败，请重新上传");
        }
    }

    private static ByteBuffer read(Entry e) throws IOException {
        ByteBuffer data = ByteBuffer.allocate(e.bytes);
        e.file.position(0);
        while (data.hasRemaining()) if (e.file.read(data) <= 0) throw new IOException();
        data.flip(); return data;
    }

    // Require complete container boundaries as well as successful decoding. In particular,
    // some platform codecs tolerate missing end markers after the last scanline.
    private static String format(ByteBuffer b) {
        int n = b.remaining();
        if (n >= 45 && b.getLong(0) == 0x89504e470d0a1a0aL && b.getInt(n-12) == 0
                && b.getLong(n-8) == 0x49454e44ae426082L) {
            // Some ImageDecoder versions silently expose APNG as a static first frame.
            for (int pos = 8; pos <= n-12; ) {
                int size = b.getInt(pos), type = b.getInt(pos+4);
                if (size < 0 || size > n-pos-12 || type == 0x6163544c) break; // acTL
                if (type == 0x49454e44) {
                    if (pos == n-12) return "image/png";
                    break;
                }
                pos += size+12;
            }
        }
        if (n >= 4 && (b.getInt(0) >>> 8) == 0xffd8ff && (b.getShort(n-2) & 0xffff) == 0xffd9) return "image/jpeg";
        if (n >= 20 && b.getInt(0) == 0x52494646 && b.getInt(8) == 0x57454250
                && b.duplicate().order(ByteOrder.LITTLE_ENDIAN).getInt(4) == n-8) return "image/webp";
        throw new IllegalArgumentException("请上传完整的 PNG、JPEG 或 WebP 图片");
    }

    private static Bitmap decodeImage(ByteBuffer b, String mime) {
        try {
            return ImageDecoder.decodeBitmap(ImageDecoder.createSource(b), (decoder, info, source) -> {
                if (!mime.equals(info.getMimeType()) || info.isAnimated()) throw new IllegalArgumentException("仅支持静态 PNG、JPEG、WebP");
                int w = info.getSize().getWidth(), h = info.getSize().getHeight();
                if (w < 1 || h < 1 || Math.max(w,h) > 16384 || (long) w*h > 50_000_000L)
                    throw new IllegalArgumentException("原图长边不得超过 16384，最多 5000 万像素");
                // Match Editor.decode, but enforce source bounds first, before any pixel allocation.
                double scale = Math.min(4096d/Math.max(w,h), Math.sqrt(12_000_000d/((long) w*h)));
                if (scale < 1) decoder.setTargetSize(Math.max(1,(int)(w*scale)), Math.max(1,(int)(h*scale)));
                decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
                decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB));
                decoder.setOnPartialImageListener(error -> false);
            });
        } catch (IOException ex) { throw new IllegalArgumentException("图片不完整或无法解码，请重新上传"); }
    }
}
