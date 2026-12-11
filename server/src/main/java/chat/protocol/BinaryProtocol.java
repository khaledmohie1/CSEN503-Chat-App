
package chat.protocol;

import chat.AppRequest;
import chat.AppResponse;
import chat.ChatMessage;
import chat.ProtocolType;

import com.google.gson.Gson;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

public class BinaryProtocol implements Protocol {

    private final Gson gson = new Gson();

    @Override
    public ProtocolType getProtocolType() {
        return ProtocolType.BINARY;
    }

    // =========================
    // AppRequest
    // =========================

    @Override
    public byte[] encodeRequest(AppRequest request) {
        try {
            ByteArrayOutputStream byteStream = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(byteStream);

            writeString(out, request.type());
            writeNullableString(out, request.id());
            writeNullableString(out, request.username());
            writeNullableString(out, request.password());
            writeNullableString(out, request.to());
            writeNullableString(out, request.text());

            writeNullableLong(out, request.sentAt());
            writeNullableLong(out, request.lastSeq());
            writeNullableLong(out, request.groupId());

            writeNullableString(out, request.name());
            writeStringList(out, request.members());
            writeProtocolType(out, request.protocolUsed());

            out.flush();
            return byteStream.toByteArray();

        } catch (IOException e) {
            throw new IllegalArgumentException("Could not encode request", e);
        }
    }

    @Override
    public AppRequest decodeRequest(byte[] data) {
        try {
            DataInputStream in = new DataInputStream(
                    new ByteArrayInputStream(data));

            String type = readString(in);
            String id = readNullableString(in);
            String username = readNullableString(in);
            String password = readNullableString(in);
            String to = readNullableString(in);
            String text = readNullableString(in);

            Long sentAt = readNullableLong(in);
            Long lastSeq = readNullableLong(in);
            Long groupId = readNullableLong(in);

            String name = readNullableString(in);
            List<String> members = readStringList(in);
            ProtocolType protocolUsed = readProtocolType(in);

            checkExtraData(in);

            return new AppRequest(
                    type, id, username, password, to, text,
                    sentAt, lastSeq, groupId, name, members, protocolUsed
            );

        } catch (IOException | IllegalArgumentException e) {
            throw new IllegalArgumentException("Could not decode request", e);
        }
    }

    // =========================
    // AppResponse
    // =========================

    @Override
    public byte[] encodeResponse(AppResponse response) {
        try {
            ByteArrayOutputStream byteStream = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(byteStream);

            writeString(out, response.type());
            writeNullableString(out, response.requestId());
            out.writeBoolean(response.success());

            writeNullableString(out, response.message());
            writeNullableString(out, response.username());
            writeNullableLong(out, response.lastSeq());

            // Additional response data is serialized as JSON.
            String dataJson = response.data() == null
                    ? null
                    : gson.toJson(response.data());

            writeNullableString(out, dataJson);
            writeProtocolType(out, response.protocolUsed());

            out.flush();
            return byteStream.toByteArray();

        } catch (IOException e) {
            throw new IllegalArgumentException("Could not encode response", e);
        }
    }

    @Override
    public AppResponse decodeResponse(byte[] data) {
        try {
            DataInputStream in = new DataInputStream(
                    new ByteArrayInputStream(data));

            String type = readString(in);
            String requestId = readNullableString(in);
            boolean success = in.readBoolean();

            String message = readNullableString(in);
            String username = readNullableString(in);
            Long lastSeq = readNullableLong(in);

            String dataJson = readNullableString(in);
            Object responseData = dataJson == null
                    ? null
                    : gson.fromJson(dataJson, Object.class);

            ProtocolType protocolUsed = readProtocolType(in);

            checkExtraData(in);

            return new AppResponse(
                    type, requestId, success, message,
                    username, lastSeq, responseData, protocolUsed
            );

        } catch (IOException | IllegalArgumentException e) {
            throw new IllegalArgumentException("Could not decode response", e);
        }
    }

    // =========================
    // ChatMessage
    // =========================

    @Override
    public byte[] encodeChatMessage(ChatMessage message) {
        try {
            ByteArrayOutputStream byteStream = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(byteStream);

            writeString(out, message.type());
            writeString(out, message.id());
            writeString(out, message.from());
            writeNullableString(out, message.to());
            writeString(out, message.text());

            writeNullableLong(out, message.sentAt());

            out.writeLong(message.seq());
            out.writeLong(message.serverTime());

            writeNullableLong(out, message.groupId());
            writeProtocolType(out, message.protocolUsed());

            out.flush();
            return byteStream.toByteArray();

        } catch (IOException e) {
            throw new IllegalArgumentException("Could not encode chat message", e);
        }
    }

    @Override
    public ChatMessage decodeChatMessage(byte[] data) {
        try {
            DataInputStream in = new DataInputStream(
                    new ByteArrayInputStream(data));

            String type = readString(in);
            String id = readString(in);
            String from = readString(in);
            String to = readNullableString(in);
            String text = readString(in);

            Long sentAt = readNullableLong(in);

            long seq = in.readLong();
            long serverTime = in.readLong();

            Long groupId = readNullableLong(in);
            ProtocolType protocolUsed = readProtocolType(in);

            checkExtraData(in);

            return new ChatMessage(
                    type, id, from, to, text,
                    sentAt, seq, serverTime, groupId, protocolUsed
            );

        } catch (IOException | IllegalArgumentException e) {
            throw new IllegalArgumentException("Could not decode chat message", e);
        }
    }

    // =========================
    // Helper methods
    // =========================

    private void writeString(DataOutputStream out, String value)
            throws IOException {

        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        out.writeInt(bytes.length);
        out.write(bytes);
    }

    private String readString(DataInputStream in) throws IOException {
        int length = in.readInt();

        if (length < 0 || length > 1_000_000) {
            throw new IOException("Invalid string length: " + length);
        }

        byte[] bytes = new byte[length];
        in.readFully(bytes);

        return new String(bytes, StandardCharsets.UTF_8);
    }

    private void writeNullableString(DataOutputStream out, String value)
            throws IOException {

        out.writeBoolean(value != null);

        if (value != null) {
            writeString(out, value);
        }
    }

    private String readNullableString(DataInputStream in)
            throws IOException {

        return in.readBoolean() ? readString(in) : null;
    }

    private void writeNullableLong(DataOutputStream out, Long value)
            throws IOException {

        out.writeBoolean(value != null);

        if (value != null) {
            out.writeLong(value);
        }
    }

    private Long readNullableLong(DataInputStream in) throws IOException {
        return in.readBoolean() ? in.readLong() : null;
    }

    private void writeStringList(
            DataOutputStream out, List<String> values) throws IOException {

        out.writeBoolean(values != null);

        if (values != null) {
            out.writeInt(values.size());

            for (String value : values) {
                writeString(out, value);
            }
        }
    }

    private List<String> readStringList(DataInputStream in)
            throws IOException {

        if (!in.readBoolean()) {
            return null;
        }

        int size = in.readInt();

        if (size < 0 || size > 10_000) {
            throw new IOException("Invalid list size: " + size);
        }

        List<String> values = new ArrayList<>();

        for (int i = 0; i < size; i++) {
            values.add(readString(in));
        }

        return values;
    }

    private void writeProtocolType(
            DataOutputStream out, ProtocolType type) throws IOException {

        writeNullableString(out, type == null ? null : type.name());
    }

    private ProtocolType readProtocolType(DataInputStream in)
            throws IOException {

        String value = readNullableString(in);

        return value == null ? null : ProtocolType.valueOf(value);
    }

    private void checkExtraData(DataInputStream in) throws IOException {
        if (in.available() != 0) {
            throw new IOException("Unexpected extra data");
        }
    }
}
