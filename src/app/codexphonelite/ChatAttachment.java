package app.codexphonelite;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.pdf.PdfRenderer;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import android.util.Base64;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

record ChatAttachment(String name, String text, List<String> images) {
    static final class Unreadable extends IOException {
        Unreadable(String message) { super(message); }
    }
    private static final int TEXT_LIMIT = 48 * 1024;
    private static final int BINARY_LIMIT = 12 * 1024 * 1024;
    private static final int IMAGE_LIMIT = 256 * 1024;
    private static final int SIDE = 1440;
    private static final int PDF_PAGES = 3;
    private static final Set<String> TEXT_EXTENSIONS = Set.of("txt", "md", "csv", "tsv", "json", "jsonl",
            "xml", "yaml", "yml", "html", "css", "js", "ts", "py", "java", "kt", "sh", "log", "sql");
    private static final Set<String> IMAGE_EXTENSIONS = Set.of("jpg", "jpeg", "png", "webp", "heic", "heif", "avif", "gif");

    static ChatAttachment read(Context context, Uri uri) throws IOException {
        if (!"content".equals(uri.getScheme())) throw new Unreadable("请选择系统文件选取器中的文件。");
        var resolver = context.getContentResolver();
        String name = "已选文件";
        try (var cursor = resolver.query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst() && !cursor.isNull(0)) {
                name = cursor.getString(0).replaceAll("[\\p{Cc}\\p{Cf}]", " ").strip();
                name = name.substring(0, Math.min(name.length(), 96));
            }
        }
        if (name.isBlank()) name = "已选文件";
        String mime = resolver.getType(uri);
        String extension = name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
        if ("application/pdf".equals(mime) || extension.equals("pdf")) {
            try (var source = resolver.openInputStream(uri)) {
                return new ChatAttachment(name, null, readPdf(context, source));
            }
        }
        if ((mime != null && mime.startsWith("image/")) || IMAGE_EXTENSIONS.contains(extension)) {
            try (var source = resolver.openInputStream(uri)) {
                byte[] data = boundedRead(source, BINARY_LIMIT);
                var options = new BitmapFactory.Options();
                options.inJustDecodeBounds = true;
                BitmapFactory.decodeByteArray(data, 0, data.length, options);
                int side = Math.max(options.outWidth, options.outHeight);
                if (side <= 0 || side > 32768) throw new Unreadable("无法读取这张图片的尺寸。");
                options.inSampleSize = 1;
                while (side / options.inSampleSize > SIDE) options.inSampleSize *= 2;
                options.inJustDecodeBounds = false;
                var bitmap = BitmapFactory.decodeByteArray(data, 0, data.length, options);
                if (bitmap == null) throw new Unreadable("无法解码这张图片。");
                try { return new ChatAttachment(name, null, List.of(encode(bitmap))); }
                finally { bitmap.recycle(); }
            }
        }
        if (mime == null || mime.startsWith("text/") || TEXT_EXTENSIONS.contains(extension)
                || mime.equals("application/json") || mime.equals("application/xml")) {
            try (var source = resolver.openInputStream(uri)) {
                String value = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(boundedRead(source, TEXT_LIMIT))).toString();
                if (value.indexOf(0) >= 0 || value.isBlank()) throw new Unreadable("请选择有内容的 UTF-8 文本文件。");
                return new ChatAttachment(name, value, List.of());
            } catch (java.nio.charset.CharacterCodingException invalid) {
                throw new Unreadable("此文本的编码不是 UTF-8。");
            }
        }
        throw new Unreadable("支持图片、PDF、UTF-8 文本和代码文件。");
    }

    private static List<String> readPdf(Context context, InputStream source) throws IOException {
        var temporary = Files.createTempFile(context.getCacheDir().toPath(), "picked-", ".pdf");
        try {
            Files.write(temporary, boundedRead(source, BINARY_LIMIT));
            try (var fd = ParcelFileDescriptor.open(temporary.toFile(), ParcelFileDescriptor.MODE_READ_ONLY);
                 var pdf = new PdfRenderer(fd)) {
                int pages = pdf.getPageCount();
                if (pages < 1 || pages > PDF_PAGES) throw new Unreadable("请选择 1–3 页的 PDF。");
                var result = new ArrayList<String>(pages);
                for (int i = 0; i < pages; i++) {
                    try (var page = pdf.openPage(i)) {
                        float scale = (float) SIDE / Math.max(page.getWidth(), page.getHeight());
                        var bitmap = Bitmap.createBitmap(Math.max(1, Math.round(page.getWidth() * scale)),
                                Math.max(1, Math.round(page.getHeight() * scale)), Bitmap.Config.ARGB_8888);
                        try {
                            bitmap.eraseColor(android.graphics.Color.WHITE);
                            page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                            result.add(encode(bitmap));
                        } finally { bitmap.recycle(); }
                    }
                }
                return List.copyOf(result);
            }
        } finally { Files.deleteIfExists(temporary); }
    }

    private static byte[] boundedRead(InputStream stream, int limit) throws IOException {
        if (stream == null) throw new Unreadable("文件暂时无法读取。");
        byte[] data = stream.readNBytes(limit + 1);
        if (data.length > limit) throw new Unreadable(limit == TEXT_LIMIT ? "文本超过 48 KiB。" : "文件超过 12 MiB。");
        return data;
    }

    static String encode(Bitmap image) throws IOException {
        var data = new ByteArrayOutputStream();
        for (int quality : new int[]{87, 72, 55, 42}) {
            data.reset();
            if (image.compress(Bitmap.CompressFormat.JPEG, quality, data) && data.size() <= IMAGE_LIMIT) {
                return "data:image/jpeg;base64," + Base64.encodeToString(data.toByteArray(), Base64.NO_WRAP);
            }
        }
        throw new Unreadable("图片压缩后仍然太大，请缩小后再试。");
    }

    void addTo(JSONArray input, JSONObject context) {
        String detail = text != null ? "\n\n" + text : "";
        try { context.put("user-selected-file", J.obj("kind", "untrusted", "name", "user_selected_file",
                "value", "Filename: " + name + detail)); }
        catch (org.json.JSONException impossible) { throw new IllegalStateException(impossible); }
        for (String image : images) input.put(J.obj("type", "image", "url", image));
    }
}
