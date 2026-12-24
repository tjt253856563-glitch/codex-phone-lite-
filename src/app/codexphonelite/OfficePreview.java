package app.codexphonelite;

import android.os.ParcelFileDescriptor;
import android.util.Xml;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.zip.ZipInputStream;
import org.json.JSONObject;
import org.xmlpull.v1.XmlPullParser;

/** Bounded text preview. No extraction to disk, embedded files, external references, or formula execution. */
final class OfficePreview {
    private static final int MAX_TEXT = 24000;
    static void extract(ParcelFileDescriptor descriptor, String kind, JSONObject result) throws Exception {
        var texts = new LinkedHashMap<String,byte[]>();
        var names = J.arr();
        int count = 0, budget = 24 * 1024 * 1024;
        try (var zip = new ZipInputStream(new ParcelFileDescriptor.AutoCloseInputStream(descriptor))) {
            for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                if (++count > 2048) throw new IOException("FILE_TOO_LARGE");
                String path = entry.getName();
                if (kind.equals("zip")) {
                    if (count > 100) break;
                    names.put(path.substring(0,Math.min(200,path.length())));
                }
                boolean needed = switch (kind) {
                    case "docx" -> path.equals("word/document.xml");
                    case "xlsx" -> path.equals("xl/sharedStrings.xml") || path.matches("xl/worksheets/sheet[0-9]+\\.xml");
                    case "pptx" -> path.matches("ppt/slides/slide[0-9]+\\.xml");
                    default -> false;
                };
                if (needed) {
                    byte[] data = zip.readNBytes(Math.min(budget, 8 * 1024 * 1024) + 1);
                    budget -= data.length;
                    if (budget < 0 || data.length > 8 * 1024 * 1024) throw new IOException("FILE_TOO_LARGE");
                    texts.put(path, data);
                } else {
                    byte[] buffer = new byte[16384];
                    for (int n; (n=zip.read(buffer)) != -1;) {
                        budget -= n;
                        if (budget < 0) throw new IOException("FILE_TOO_LARGE");
                    }
                }
            }
        }
        if (count == 0) throw new IOException("UNSUPPORTED_FILE");
        if (kind.equals("zip")) {
            J.put(result,"entries",names);
            J.put(result,"truncated",count>100);
            J.put(result,"metadata_only",true);
            return;
        }
        var shared = new ArrayList<String>();
        var output = new StringBuilder();
        var strings = texts.remove("xl/sharedStrings.xml");
        if (strings != null) parse(strings,shared,null);
        if (texts.isEmpty()) throw new IOException("UNSUPPORTED_FILE");
        for (var part : texts.entrySet()) {
            output.append('\n').append(part.getKey()).append('\n');
            parse(part.getValue(),shared,output);
            if (output.length() > MAX_TEXT) break;
        }
        String text = output.substring(0, Math.min(output.length(),MAX_TEXT));
        FilePreviewService.check(text);
        J.put(result,"text",text);
        J.put(result,"preview_only",true);
        J.put(result,"truncated",output.length()>MAX_TEXT);
    }

    private static void parse(byte[] data, ArrayList<String> shared, StringBuilder output) throws Exception {
        var xml = Xml.newPullParser();
        xml.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL,false);
        xml.setInput(new ByteArrayInputStream(data),null);
        StringBuilder cell = new StringBuilder();
        boolean indexed = false;
        for (int event=xml.next();event!=XmlPullParser.END_DOCUMENT;event=xml.next()) {
            String name = xml.getName();
            if (event == XmlPullParser.START_TAG) {
                if (name.equals("si")) cell.setLength(0);
                if (name.equals("c")) {
                    indexed = "s".equals(xml.getAttributeValue(null,"t"));
                    String position = xml.getAttributeValue(null,"r");
                    if (position != null && output != null) output.append(position).append('=');
                }
                if (name.equals("t") || name.equals("v")) {
                    String text = xml.nextText();
                    if (output == null) cell.append(text);
                    else if (name.equals("v") && indexed) output.append(shared.get(Integer.parseInt(text)));
                    else output.append(text);
                }
            } else if (event==XmlPullParser.END_TAG) {
                if (output == null && name.equals("si")) {
                    if (shared.size() > 100000) throw new IOException("FILE_TOO_LARGE");
                    shared.add(cell.toString());
                }
                if (output != null && (name.equals("p") || name.equals("row"))) output.append('\n');
                if (output != null && name.equals("c")) output.append('\t');
            }
            if (output != null && output.length()>MAX_TEXT) break;
        }
    }
    private OfficePreview() {}
}
