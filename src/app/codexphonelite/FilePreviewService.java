package app.codexphonelite;

import android.app.Service;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.pdf.PdfRenderer;
import android.media.MediaMetadataRetriever;
import android.os.*;
import java.io.FileDescriptor;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;
import org.json.JSONObject;

/** Isolated process receives a single read-only descriptor, never a file path or a storage grant. */
public final class FilePreviewService extends Service {
    private HandlerThread worker;
    private Messenger endpoint;
    private static final int CHUNK = 12288;
    static String kind(String name) {
        String ext = name.substring(name.lastIndexOf('.') + 1);
        return switch (ext) {
            case "pdf", "docx", "pptx", "xlsx", "zip" -> ext;
            case "jpg","jpeg","png","webp","bmp","gif","heic","heif","avif" -> "image";
            case "mp3","m4a","flac","aac","wav","ogg","mp4","webm","mkv","mov","3gp" -> "media";
            case "apk","dex","exe","so","dll","bin","db","sqlite","7z","rar","tar","gz","doc","xls","ppt" -> "binary";
            default -> "text";
        };
    }

    static Mcp.Reply request(Context host, FileDescriptor fd, String kind, long offset, int page, BooleanSupplier live)
            throws Exception {
        var answer = new CompletableFuture<Bundle>();
        var replies = new Messenger(new Handler(Looper.getMainLooper(), m -> {
            answer.complete(m.getData());
            return true;
        }));
        var connection = new ServiceConnection() {
            public void onServiceConnected(ComponentName name, IBinder binder) {
                if (answer.isDone() || !live.getAsBoolean()) { answer.complete(null); return; }
                try (var copy = ParcelFileDescriptor.dup(fd)) {
                    Message msg = Message.obtain();
                    msg.replyTo = replies;
                    var data = msg.getData();
                    data.putParcelable("input", copy);
                    data.putString("kind", kind);
                    data.putLong("offset", offset);
                    data.putInt("page", page);
                    new Messenger(binder).send(msg);
                } catch (Exception failure) { answer.complete(null); }
            }
            public void onServiceDisconnected(ComponentName name) { answer.complete(null); }
            public void onBindingDied(ComponentName name) { answer.complete(null); }
            public void onNullBinding(ComponentName name) { answer.complete(null); }
        };
        if (!host.bindService(new Intent(host, FilePreviewService.class), connection, BIND_AUTO_CREATE))
            return SharedFiles.failure("PREVIEW_FAILED");
        try {
            Bundle result = answer.get(20, TimeUnit.SECONDS);
            if (result == null) return SharedFiles.failure("PREVIEW_FAILED");
            if (result.containsKey("error")) return SharedFiles.failure(result.getString("error"));
            return new Mcp.Reply(new JSONObject(result.getString("json")), result.getString("jpeg"), false);
        } catch (java.util.concurrent.TimeoutException expired) {
            return SharedFiles.failure("FILE_TIMEOUT");
        } finally {
            answer.cancel(false);
            host.unbindService(connection);
        }
    }

    @Override public void onCreate() {
        worker = new HandlerThread("isolated-file-preview");
        worker.start();
        endpoint = new Messenger(new Handler(worker.getLooper(), this::preview));
    }
    @Override public IBinder onBind(Intent intent) { return endpoint.getBinder(); }
    @Override public void onDestroy() { worker.quitSafely(); super.onDestroy(); }

    private boolean preview(Message request) {
        var input = request.getData();
        Bundle output = new Bundle();
        try (var fd = input.getParcelable("input", ParcelFileDescriptor.class)) {
            String kind = input.getString("kind");
            long offset = input.getLong("offset");
            int page = input.getInt("page");
            if ((offset != 0 && !"text".equals(kind)) || (page != 1 && !"pdf".equals(kind)))
                throw new IOException("INVALID_RANGE");
            var result = J.obj("format", kind, "size_bytes", fd.getStatSize(), "untrusted", true);
            switch (kind) {
                case "image" -> image(fd, output, result);
                case "pdf" -> pdf(fd, page, output, result);
                case "media" -> media(fd, result);
                case "digest" -> digest(fd, result);
                case "text" -> text(fd, offset, result);
                case "docx","xlsx","pptx","zip" -> OfficePreview.extract(fd, kind, result);
                default -> throw new IOException("UNSUPPORTED_FILE");
            }
            output.putString("json", result.toString());
        } catch (Exception | OutOfMemoryError failure) {
            output.clear();
            String reason = String.valueOf(failure.getMessage());
            output.putString("error", switch (reason) {
                case "INVALID_RANGE", "PROTECTED_FILE", "FILE_TOO_LARGE", "FILE_TIMEOUT" -> reason;
                default -> "UNSUPPORTED_FILE";
            });
        }
        Message response = Message.obtain();
        response.setData(output);
        try { request.replyTo.send(response); } catch (RemoteException ignored) {}
        return true;
    }

    private static final Pattern SECRET = Pattern.compile(
            "(?i)-----BEGIN [^\\n]*PRIVATE KEY|(?:password|passwd|access[_-]?token|refresh[_-]?token|api[_-]?key|authorization|client_secret|密码|密钥)[\"' ]{0,8}[:=]|Bearer\\s+[A-Za-z0-9._-]{12,}|\\bsk-[a-zA-Z0-9_-]{18,}");
    static void check(String text) throws IOException {
        if (SECRET.matcher(text).find()) throw new IOException("PROTECTED_FILE");
    }

    private static void text(ParcelFileDescriptor fd, long offset, JSONObject result) throws Exception {
        long size = fd.getStatSize();
        if (offset < 0 || offset > size) throw new IOException("INVALID_RANGE");
        try (var in = new ParcelFileDescriptor.AutoCloseInputStream(fd)) {
            in.getChannel().position(offset);
            // Inspect across the next boundary before returning even a partial credential marker.
            byte[] bytes = in.readNBytes(CHUNK + 256);
            check(new String(bytes, StandardCharsets.UTF_8));
            int end = Math.min(bytes.length, CHUNK);
            while (end > 0 && end < bytes.length && (bytes[end] & 0xc0) == 0x80) end--;
            if (end == 0 && bytes.length != 0) throw new IOException("INVALID_RANGE");
            String text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes, 0, end)).toString();
            if (text.indexOf(0) >= 0) throw new IOException("UNSUPPORTED_FILE");
            J.put(result, "text", text);
            J.put(result, "offset", offset);
            J.put(result, "more", offset + end < size);
            if (offset + end < size) J.put(result,"next_offset",offset + end);
        }
    }

    private static void digest(ParcelFileDescriptor fd, JSONObject result) throws Exception {
        var hash = MessageDigest.getInstance("SHA-256");
        long deadline = SystemClock.elapsedRealtime() + 15500;
        try (var in = new ParcelFileDescriptor.AutoCloseInputStream(fd)) {
            byte[] buf = new byte[65536];
            for (int n; (n = in.read(buf)) != -1;) {
                if (SystemClock.elapsedRealtime() > deadline) throw new IOException("FILE_TIMEOUT");
                hash.update(buf, 0, n);
            }
        }
        var text = new StringBuilder();
        for (byte b : hash.digest()) text.append(Integer.toHexString((b & 255) + 256).substring(1));
        J.put(result,"sha256",text.toString());
    }

    private static void jpeg(Bitmap bitmap, Bundle output, JSONObject result) throws Exception {
        if (bitmap == null) throw new IOException();
        try {
            String url = ChatAttachment.encode(bitmap);
            output.putString("jpeg", url.substring(url.indexOf(',')+1));
            J.put(result, "width", bitmap.getWidth());
            J.put(result, "height", bitmap.getHeight());
        } finally { bitmap.recycle(); }
    }

    private static void image(ParcelFileDescriptor fd, Bundle out, JSONObject result) throws Exception {
        var opt = new BitmapFactory.Options();
        opt.inJustDecodeBounds = true;
        BitmapFactory.decodeFileDescriptor(fd.getFileDescriptor(), null, opt);
        int side = Math.max(opt.outHeight, opt.outWidth);
        if (side <= 0 || side > 65536) throw new IOException("FILE_TOO_LARGE");
        opt.inSampleSize = 1;
        while (side / opt.inSampleSize > 1440) opt.inSampleSize *= 2;
        opt.inJustDecodeBounds = false;
        jpeg(BitmapFactory.decodeFileDescriptor(fd.getFileDescriptor(), null, opt), out, result);
    }

    private static void pdf(ParcelFileDescriptor fd, int number, Bundle out, JSONObject result) throws Exception {
        try (var pdf = new PdfRenderer(fd)) {
            if (number < 1 || number > pdf.getPageCount()) throw new IOException("INVALID_RANGE");
            J.put(result,"page",number);
            J.put(result,"pages",pdf.getPageCount());
            try (var page = pdf.openPage(number-1)) {
                float scale = 1440f / Math.max(page.getWidth(), page.getHeight());
                var bitmap = Bitmap.createBitmap(Math.max(1, Math.round(page.getWidth()*scale)),
                        Math.max(1, Math.round(page.getHeight()*scale)), Bitmap.Config.ARGB_8888);
                bitmap.eraseColor(android.graphics.Color.WHITE);
                page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                jpeg(bitmap,out,result);
            }
        }
    }

    private static void media(ParcelFileDescriptor fd, JSONObject result) throws Exception {
        try (var reader = new MediaMetadataRetriever()) {
            reader.setDataSource(fd.getFileDescriptor());
            J.put(result,"duration_ms",reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION));
            J.put(result,"mime",reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE));
            J.put(result,"width",reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH));
            J.put(result,"height",reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT));
            J.put(result,"metadata_only",true);
        }
    }
}
