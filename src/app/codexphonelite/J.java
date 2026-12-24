package app.codexphonelite;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

final class J {
    private static final SecureRandom RANDOM = new SecureRandom();

    static JSONObject obj(Object... pairs) {
        JSONObject value = new JSONObject();
        for (int i = 0; i < pairs.length; i += 2) {
            put(value, (String) pairs[i], pairs[i + 1]);
        }
        return value;
    }

    static void put(JSONObject object, String name, Object value) {
        try {
            object.put(name, value);
        } catch (JSONException error) {
            throw new IllegalArgumentException(error);
        }
    }

    static JSONArray arr(Object... items) {
        JSONArray result = new JSONArray();
        for (Object item : items) result.put(item);
        return result;
    }

    static String token() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        StringBuilder value = new StringBuilder(64);
        for (byte item : bytes) {
            int bits = item & 255;
            value.append(Character.forDigit(bits >> 4, 16)).append(Character.forDigit(bits & 15, 16));
        }
        return value.toString();
    }

    static String utf8(byte[] bytes) throws IOException {
        return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
    }

    static String line(InputStream input, int limit, boolean crlf, long deadline) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        int previous = -1;
        for (int i = 0; i <= limit; i++) {
            if ((i & 63) == 0 && System.nanoTime() > deadline) throw new IOException("deadline");
            int next = input.read();
            if (next < 0 && i == 0) return null;
            if (next < 0) throw new IOException("truncated line");
            if (next == '\n') {
                if (crlf && previous != '\r') throw new IOException("expected CRLF");
                return utf8(bytes.toByteArray());
            }
            if (previous == '\r') throw new IOException("invalid line break");
            if (next != '\r') bytes.write(next);
            previous = next;
        }
        throw new IOException("line limit");
    }

    private J() {}
}
