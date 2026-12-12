package chat.protocol;

import chat.ProtocolType;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Protocol B: the same messages as Protocol A, in a compact binary format (Student 4).
 *
 * <h2>Why it is smaller than JSON</h2>
 * <ul>
 *   <li>Field names ("type", "text", "serverTime"...) become a 1-byte code instead of the full text.</li>
 *   <li>Numbers (seq, timestamps) are 8 raw bytes instead of up to 13 digits of text.</li>
 *   <li>No quotes, commas, colons or braces.</li>
 * </ul>
 *
 * <h2>Format (all numbers big-endian)</h2>
 * <pre>
 * frame   = MAGIC (1 byte, 0x42 = 'B')  VERSION (1 byte, 1)  object
 * object  = count (1 byte)  then count x (key value)
 * key     = code (1 byte, 1..22 from FIELDS)  |  0 followed by a string (any other name)
 * value   = tag (1 byte) followed by:
 *             0 NULL    nothing
 *             1 STRING  length (2 bytes) + UTF-8 bytes
 *             2 INT     8-byte signed integer
 *             3 DOUBLE  8-byte floating point
 *             4 TRUE    nothing
 *             5 FALSE   nothing
 *             6 LIST    count (2 bytes) + count values
 *             7 OBJECT  object
 * </pre>
 * The browser side (client/binary-protocol.js) uses exactly the same codes, so both must change together.
 */
public class BinaryProtocol implements Protocol {

    static final int MAGIC = 0x42;
    static final int VERSION = 1;

    /** Field names with a 1-byte code: the code is the position in this list + 1. Never reorder. */
    static final List<String> FIELDS = List.of(
            "type", "id", "seq", "from", "to", "text", "sentAt", "serverTime", "groupId",
            "username", "password", "lastSeq", "name", "members", "users", "groups",
            "messages", "online", "code", "message", "refId", "reason");

    private static final Map<String, Integer> FIELD_CODES = new HashMap<>();

    static {
        for (int i = 0; i < FIELDS.size(); i++) FIELD_CODES.put(FIELDS.get(i), i + 1);
    }

    private static final int TAG_NULL = 0, TAG_STRING = 1, TAG_INT = 2, TAG_DOUBLE = 3,
            TAG_TRUE = 4, TAG_FALSE = 5, TAG_LIST = 6, TAG_OBJECT = 7;

    /** Limits that protect the server from broken or hostile frames. */
    private static final int MAX_DEPTH = 8;
    private static final int MAX_ITEMS = 255;      // fields per object (fits in 1 byte)
    private static final int MAX_STRING = 0xFFFF;  // fits in 2 bytes
    private static final int MAX_LIST = 0xFFFF;

    @Override
    public ProtocolType getProtocolType() {
        return ProtocolType.BINARY;
    }

    // ---------------------------------------------------------------------------------- encode

    @Override
    public byte[] encode(JsonObject message) {
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(bytes);
            out.writeByte(MAGIC);
            out.writeByte(VERSION);
            writeObject(out, message, 0);
            out.flush();
            return bytes.toByteArray();
        } catch (IOException e) {
            throw new IllegalArgumentException("Could not encode message", e);
        }
    }

    private void writeObject(DataOutputStream out, JsonObject object, int depth) throws IOException {
        checkDepth(depth);
        if (object.size() > MAX_ITEMS) throw new IllegalArgumentException("Too many fields");
        out.writeByte(object.size());
        for (Map.Entry<String, JsonElement> field : object.entrySet()) {
            Integer code = FIELD_CODES.get(field.getKey());
            if (code != null) {
                out.writeByte(code);
            } else {
                out.writeByte(0);                  // unknown name: written out in full
                writeString(out, field.getKey());
            }
            writeValue(out, field.getValue(), depth);
        }
    }

    private void writeValue(DataOutputStream out, JsonElement value, int depth) throws IOException {
        if (value == null || value.isJsonNull()) {
            out.writeByte(TAG_NULL);
        } else if (value.isJsonObject()) {
            out.writeByte(TAG_OBJECT);
            writeObject(out, value.getAsJsonObject(), depth + 1);
        } else if (value.isJsonArray()) {
            JsonArray list = value.getAsJsonArray();
            if (list.size() > MAX_LIST) throw new IllegalArgumentException("List too long");
            out.writeByte(TAG_LIST);
            out.writeShort(list.size());
            for (JsonElement item : list) writeValue(out, item, depth + 1);
        } else {
            JsonPrimitive primitive = value.getAsJsonPrimitive();
            if (primitive.isBoolean()) {
                out.writeByte(primitive.getAsBoolean() ? TAG_TRUE : TAG_FALSE);
            } else if (primitive.isNumber()) {
                writeNumber(out, primitive);
            } else {
                out.writeByte(TAG_STRING);
                writeString(out, primitive.getAsString());
            }
        }
    }

    /** Whole numbers (seq, timestamps, ids) become INT; anything with a fraction becomes DOUBLE. */
    private void writeNumber(DataOutputStream out, JsonPrimitive number) throws IOException {
        BigDecimal value = number.getAsBigDecimal();
        try {
            long whole = value.longValueExact();   // fails if it has a fraction or is too big
            out.writeByte(TAG_INT);
            out.writeLong(whole);
        } catch (ArithmeticException notWhole) {
            out.writeByte(TAG_DOUBLE);
            out.writeDouble(value.doubleValue());
        }
    }

    private void writeString(DataOutputStream out, String text) throws IOException {
        byte[] utf8 = text.getBytes(StandardCharsets.UTF_8);
        if (utf8.length > MAX_STRING) throw new IllegalArgumentException("Text too long");
        out.writeShort(utf8.length);
        out.write(utf8);
    }

    // ---------------------------------------------------------------------------------- decode

    @Override
    public JsonObject decode(byte[] data) {
        try {
            DataInputStream in = new DataInputStream(new ByteArrayInputStream(data));
            if (in.readUnsignedByte() != MAGIC) throw new IllegalArgumentException("Not a Protocol B frame");
            if (in.readUnsignedByte() != VERSION) throw new IllegalArgumentException("Unsupported Protocol B version");
            JsonObject message = readObject(in, 0);
            if (in.available() > 0) throw new IllegalArgumentException("Extra bytes after the message");
            return message;
        } catch (EOFException e) {
            throw new IllegalArgumentException("Protocol B frame is cut short");
        } catch (IOException e) {
            throw new IllegalArgumentException("Could not read Protocol B frame");
        }
    }

    private JsonObject readObject(DataInputStream in, int depth) throws IOException {
        checkDepth(depth);
        JsonObject object = new JsonObject();
        int count = in.readUnsignedByte();
        for (int i = 0; i < count; i++) {
            int code = in.readUnsignedByte();
            String key;
            if (code == 0) {
                key = readString(in);
            } else if (code <= FIELDS.size()) {
                key = FIELDS.get(code - 1);
            } else {
                throw new IllegalArgumentException("Unknown field code " + code);
            }
            object.add(key, readValue(in, depth));
        }
        return object;
    }

    private JsonElement readValue(DataInputStream in, int depth) throws IOException {
        int tag = in.readUnsignedByte();
        switch (tag) {
            case TAG_NULL:
                return JsonNull.INSTANCE;
            case TAG_STRING:
                return new JsonPrimitive(readString(in));
            case TAG_INT:
                return new JsonPrimitive(in.readLong());
            case TAG_DOUBLE:
                return new JsonPrimitive(in.readDouble());
            case TAG_TRUE:
                return new JsonPrimitive(true);
            case TAG_FALSE:
                return new JsonPrimitive(false);
            case TAG_LIST: {
                int size = in.readUnsignedShort();
                JsonArray list = new JsonArray();
                for (int i = 0; i < size; i++) list.add(readValue(in, depth + 1));
                return list;
            }
            case TAG_OBJECT:
                return readObject(in, depth + 1);
            default:
                throw new IllegalArgumentException("Unknown value tag " + tag);
        }
    }

    private String readString(DataInputStream in) throws IOException {
        int length = in.readUnsignedShort();
        byte[] utf8 = new byte[length];
        in.readFully(utf8);   // throws EOFException if the frame is shorter than it claims
        return new String(utf8, StandardCharsets.UTF_8);
    }

    private static void checkDepth(int depth) {
        if (depth > MAX_DEPTH) throw new IllegalArgumentException("Message is nested too deeply");
    }
}
