package chat.perf;

import chat.ProtocolType;
import chat.protocol.Protocol;
import chat.protocol.ProtocolManager;
import com.google.gson.JsonObject;
import org.java_websocket.client.WebSocketClient;
import org.java_websocket.handshake.ServerHandshake;

import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.LongAdder;

/**
 * One simulated chat user for the performance tests (see {@link LoadTest}).
 * It speaks Protocol A or B with the same encoders the server uses, and records the exact
 * moment (System.nanoTime) each ack or chat message arrives, so latency can be measured.
 */
class TestClient extends WebSocketClient {

    private static final ProtocolManager PROTOCOLS = new ProtocolManager();

    final String username;
    private final ProtocolType protocol;
    private final Protocol codec;

    /** Message id -> completes with the arrival time of that event. */
    private final Map<String, CompletableFuture<Long>> waitingForAck = new ConcurrentHashMap<>();
    private final Map<String, CompletableFuture<Long>> waitingForChat = new ConcurrentHashMap<>();
    private final CompletableFuture<JsonObject> authReply = new CompletableFuture<>();

    /** Size of every chat frame sent / delivered, to compare Protocol A and B. */
    final LongAdder chatBytesSent = new LongAdder();
    final LongAdder chatFramesSent = new LongAdder();
    final LongAdder chatBytesReceived = new LongAdder();
    final LongAdder chatFramesReceived = new LongAdder();

    TestClient(String host, int port, ProtocolType protocol, String username) {
        super(URI.create("ws://" + host + ":" + port + "/?protocol=" + protocol.name().toLowerCase()));
        this.protocol = protocol;
        this.codec = PROTOCOLS.get(protocol);
        this.username = username;
    }

    /** Connects and registers (or logs in, if the name exists). */
    void connectAndRegister(String password) throws Exception {
        if (!connectBlocking(10, TimeUnit.SECONDS)) throw new IllegalStateException("Could not connect to the server");
        JsonObject register = new JsonObject();
        register.addProperty("type", "register");
        register.addProperty("username", username);
        register.addProperty("password", password);
        send(register);
        JsonObject reply = authReply.get(10, TimeUnit.SECONDS);
        if (!"auth_ok".equals(reply.get("type").getAsString())) {
            throw new IllegalStateException("Registration failed for " + username + ": " + reply);
        }
    }

    /** Must be called BEFORE sending, so a very fast reply is never missed. */
    CompletableFuture<Long> expectAck(String id) {
        return waitingForAck.computeIfAbsent(id, key -> new CompletableFuture<>());
    }

    CompletableFuture<Long> expectChat(String id) {
        return waitingForChat.computeIfAbsent(id, key -> new CompletableFuture<>());
    }

    /**
     * Sends a chat message and returns the time just BEFORE encoding and sending it, so the
     * measured latency includes encoding (part of each protocol's cost) and can never be negative.
     */
    long sendChat(String id, String to, String text) {
        long start = System.nanoTime();
        JsonObject chat = new JsonObject();
        chat.addProperty("type", "chat");
        chat.addProperty("id", id);
        chat.addProperty("to", to);
        chat.addProperty("text", text);
        chat.addProperty("sentAt", System.currentTimeMillis());
        int bytes = send(chat);
        chatBytesSent.add(bytes);
        chatFramesSent.increment();
        return start;
    }

    /** Encodes with this client's protocol and sends; returns the frame size in bytes. */
    private int send(JsonObject message) {
        byte[] data = codec.encode(message);
        if (protocol == ProtocolType.BINARY) send(data);
        else send(new String(data, StandardCharsets.UTF_8));
        return data.length;
    }

    // ------------------------------------------------------------------- incoming messages

    @Override
    public void onMessage(String text) {
        handle(text.getBytes(StandardCharsets.UTF_8), ProtocolType.JSON);
    }

    @Override
    public void onMessage(ByteBuffer bytes) {
        byte[] data = new byte[bytes.remaining()];
        bytes.get(data);
        handle(data, ProtocolType.BINARY);
    }

    private void handle(byte[] data, ProtocolType frameProtocol) {
        long arrived = System.nanoTime();
        JsonObject message = PROTOCOLS.get(frameProtocol).decode(data);
        String type = message.get("type").getAsString();
        switch (type) {
            case "auth_ok", "auth_error", "error" -> authReply.complete(message);
            case "ack" -> expectAck(message.get("id").getAsString()).complete(arrived);
            case "chat" -> {
                chatBytesReceived.add(data.length);
                chatFramesReceived.increment();
                expectChat(message.get("id").getAsString()).complete(arrived);
            }
            default -> { } // history, presence...: not measured
        }
    }

    @Override
    public void onOpen(ServerHandshake handshake) {
    }

    @Override
    public void onClose(int code, String reason, boolean remote) {
    }

    @Override
    public void onError(Exception ex) {
        System.err.println(username + ": " + ex.getMessage());
    }
}
