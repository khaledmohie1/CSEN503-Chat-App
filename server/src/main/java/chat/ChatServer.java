
package chat;

import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

import org.java_websocket.WebSocket;
import org.java_websocket.handshake.ClientHandshake;
import org.java_websocket.server.WebSocketServer;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import chat.protocol.Protocol;
import chat.protocol.ProtocolManager;

public class ChatServer extends WebSocketServer {

    private static final int MAX_JSON_LENGTH = 16_000;
    private static final int MAX_BINARY_LENGTH = 64_000;

    private final ConnectionManager connectionManager;
    private final ProtocolManager protocolManager;
    private final MessageHandler messageHandler;
    private final ServerMetrics metrics = new ServerMetrics();

    public ChatServer(
            InetSocketAddress address,
            ConnectionManager connectionManager,
            ProtocolManager protocolManager,
            MessageHandler messageHandler) {

        super(address);

        this.connectionManager = connectionManager;
        this.protocolManager = protocolManager;
        this.messageHandler = messageHandler;

        setConnectionLostTimeout(30);
    }

    // ---------------------------------------------------------
    // Server started
    // ---------------------------------------------------------

    @Override
    public void onStart() {
        System.out.println(
                "Chat WebSocket server started on port "
                        + getPort()
        );
    }

    // ---------------------------------------------------------
    // New client connection
    // ---------------------------------------------------------

    @Override
    public void onOpen(WebSocket connection, ClientHandshake handshake) {

        metrics.connectionOpened(null);
        System.out.println(
                "New client connected: " + connection.getRemoteSocketAddress()
        );

        // The client must perform a protocol handshake first.
        connection.send(
                "{\"type\":\"hello_required\",\"message\":\"Select JSON or BINARY.\"}"
        );
    }

    // ---------------------------------------------------------
    // Incoming text frame
    // ---------------------------------------------------------

    @Override
    public void onMessage(WebSocket connection, String message) {

        if (message == null || message.length() > MAX_JSON_LENGTH) {
            connection.close(1009, "Message too large.");
            return;
        }

        // Before protocol selection, only the JSON handshake is accepted.
        if (connectionManager.getProtocol(connection) == null) {
            handleHandshake(connection, message);
            return;
        }

        // JSON application messages must arrive as text frames.
        if (connectionManager.getProtocol(connection) != ProtocolType.JSON) {
            connection.close(1002, "Binary protocol requires binary frames.");
            return;
        }

        try {
            byte[] data = message.getBytes(StandardCharsets.UTF_8);
            metrics.recordMessageReceived(data.length);

            Protocol protocol = protocolManager.getProtocol(ProtocolType.JSON);

            AppRequest request = protocol.decodeRequest(data);

            if (request == null) {
                connection.close(1002, "Invalid request.");
                return;
            }

            messageHandler.handleRequest(connection, request);

        } catch (Exception e) {
            System.err.println("Error processing JSON request: " + e.getMessage());
            connection.close(1002, "Invalid JSON request.");
        }
    }

    // ---------------------------------------------------------
    // Incoming binary frame
    // ---------------------------------------------------------

    @Override
    public void onMessage(WebSocket connection, ByteBuffer message) {

        if (message == null || message.remaining() > MAX_BINARY_LENGTH) {
            connection.close(1009, "Binary message too large.");
            return;
        }

        // The initial handshake must always be a JSON text frame.
        if (connectionManager.getProtocol(connection) == null) {
            connection.close(1002, "Send the protocol handshake as text first.");
            return;
        }

        // Binary application messages must arrive as binary frames.
        if (connectionManager.getProtocol(connection) != ProtocolType.BINARY) {
            connection.close(1002, "JSON protocol requires text frames.");
            return;
        }

        try {
            ByteBuffer copy = message.slice();
            byte[] data = new byte[copy.remaining()];
            copy.get(data);

            metrics.recordMessageReceived(data.length);

            Protocol protocol = protocolManager.getProtocol(ProtocolType.BINARY);

            AppRequest request = protocol.decodeRequest(data);

            if (request == null) {
                connection.close(1002, "Invalid binary request.");
                return;
            }

            messageHandler.handleRequest(connection, request);

        } catch (Exception e) {
            System.err.println("Error processing binary request: " + e.getMessage());
            connection.close(1002, "Invalid binary request.");
        }
    }

    // ---------------------------------------------------------
    // Protocol handshake
    // ---------------------------------------------------------

    private void handleHandshake(WebSocket connection, String message) {

        try {
            JsonObject object = JsonParser.parseString(message)
                    .getAsJsonObject();

            String type = object.has("type")
                    ? object.get("type").getAsString()
                    : null;

            String selectedProtocol = object.has("protocol")
                    ? object.get("protocol").getAsString()
                    : null;

            if (!"hello".equals(type) || selectedProtocol == null) {
                sendHandshakeError(connection, "Invalid handshake.");
                return;
            }

            ProtocolType protocolType;

            try {
                protocolType = ProtocolType.valueOf(
                        selectedProtocol.toUpperCase()
                );
            } catch (IllegalArgumentException e) {
                sendHandshakeError(
                        connection,
                        "Supported protocols are JSON and BINARY."
                );
                return;
            }

            // Protobuf is not one of our selected project protocols.
            if (protocolType != ProtocolType.JSON
                    && protocolType != ProtocolType.BINARY) {

                sendHandshakeError(
                        connection,
                        "Supported protocols are JSON and BINARY."
                );
                return;
            }

            // Remember the selected protocol for this connection.
            connectionManager.setProtocol(connection, protocolType);
            metrics.protocolSelected(protocolType);

            // Handshake confirmation is always sent as JSON text.
            JsonObject response = new JsonObject();
            response.addProperty("type", "hello_ok");
            response.addProperty("protocol", protocolType.name());

            connection.send(response.toString());

            System.out.println(
                    "Client selected " + protocolType + " protocol."
            );

        } catch (Exception e) {
            sendHandshakeError(connection, "Could not understand handshake.");
        }
    }

    private void sendHandshakeError(WebSocket connection, String message) {

        if (connection == null || !connection.isOpen()) {
            return;
        }

        JsonObject response = new JsonObject();
        response.addProperty("type", "hello_error");
        response.addProperty("message", message);

        connection.send(response.toString());
    }

    // ---------------------------------------------------------
    // Client disconnected
    // ---------------------------------------------------------

    @Override
    public void onClose(
            WebSocket connection,
            int code,
            String reason,
            boolean remote) {

        System.out.println(
                "Client disconnected. Code: " + code
                        + ", reason: " + reason
        );

        metrics.connectionClosed(connection);
        messageHandler.handleDisconnect(connection);
    }

    // ---------------------------------------------------------
    // Server error
    // ---------------------------------------------------------

    @Override
    public void onError(WebSocket connection, Exception exception) {

        System.err.println("WebSocket server error: "
                + exception.getMessage());

        if (connection != null && connection.isOpen()) {
            connection.close(1011, "Internal server error.");
        }
    }
}
