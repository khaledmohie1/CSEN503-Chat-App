
package chat;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.java_websocket.WebSocket;

import chat.protocol.Protocol;
import chat.protocol.ProtocolManager;

public class MessageHandler {

    private static final int MAX_TEXT_LENGTH = 2000;
    private static final int MAX_GROUP_NAME_LENGTH = 40;

    private final ConnectionManager connectionManager;
    private final ProtocolManager protocolManager;
    private final MessageService messageService;
    private final Store store;

    public MessageHandler(
            ConnectionManager connectionManager,
            ProtocolManager protocolManager,
            MessageService messageService,
            Store store) {

        this.connectionManager = connectionManager;
        this.protocolManager = protocolManager;
        this.messageService = messageService;
        this.store = store;
    }

    // Main entry point: called by ChatServer after decoding a request.
    public void handleRequest(WebSocket connection, AppRequest request) {

        if (connection == null || !connection.isOpen() || request == null) {
            return;
        }

        String type = request.type();

        if (type == null || type.isBlank()) {
            sendError(connection, request.id(), "INVALID_REQUEST",
                    "Request type is required.");
            return;
        }

        try {
            switch (type) {

                case "register":
                    handleRegister(connection, request);
                    break;

                case "login":
                    handleLogin(connection, request);
                    break;

                case "logout":
                    handleLogout(connection, request);
                    break;

                case "chat":
                    handlePrivateMessage(connection, request);
                    break;

                case "group_create":
                    handleGroupCreate(connection, request);
                    break;

                case "group_chat":
                    handleGroupMessage(connection, request);
                    break;

                case "history":
                    handleHistory(connection, request);
                    break;

                default:
                    sendError(connection, request.id(), "UNKNOWN_REQUEST",
                            "Unsupported request type: " + type);
            }

        } catch (Exception e) {
            sendError(connection, request.id(), "SERVER_ERROR",
                    "The server could not process this request.");
            e.printStackTrace();
        }
    }

    // ---------------------------------------------------------
    // Registration
    // ---------------------------------------------------------

    private void handleRegister(WebSocket connection, AppRequest request) {

        String username = normalizeUsername(request.username());
        String password = request.password();

        if (!isValidUsername(username)) {
            sendError(connection, request.id(), "INVALID_USERNAME",
                    "Username must contain 3-20 letters, numbers, or underscores.");
            return;
        }

        if (password == null || password.length() < 6) {
            sendError(connection, request.id(), "INVALID_PASSWORD",
                    "Password must contain at least 6 characters.");
            return;
        }

        boolean created = store.createUser(username, password);

        if (!created) {
            sendError(connection, request.id(), "USERNAME_TAKEN",
                    "This username is already registered.");
            return;
        }

        // Automatically log in after successful registration.
        establishLogin(connection, username, 0);
    }

    // ---------------------------------------------------------
    // Login
    // ---------------------------------------------------------

    private void handleLogin(WebSocket connection, AppRequest request) {

        String username = normalizeUsername(request.username());
        String password = request.password();

        if (!isValidUsername(username) || password == null) {
            sendError(connection, request.id(), "INVALID_CREDENTIALS",
                    "Invalid username or password.");
            return;
        }

        if (!store.checkPassword(username, password)) {
            sendError(connection, request.id(), "INVALID_CREDENTIALS",
                    "Invalid username or password.");
            return;
        }

        long lastSeq = request.lastSeq() == null
                ? 0
                : Math.max(0, request.lastSeq());

        establishLogin(connection, username, lastSeq);
    }

    private void establishLogin(
            WebSocket connection, String username, long lastSeq) {

        // The protocol must have been selected during the handshake.
        if (connectionManager.getProtocol(connection) == null) {
            sendError(connection, null, "PROTOCOL_NOT_SELECTED",
                    "Select a protocol before logging in.");
            return;
        }

        // We currently allow one active connection per username.
        WebSocket oldConnection = connectionManager.getConnection(username);

        if (oldConnection != null && oldConnection != connection) {
            connectionManager.removeConnection(oldConnection);

            if (oldConnection.isOpen()) {
                oldConnection.close();
            }
        }

        connection.setAttachment(username);

        // Register this connection and its selected protocol.
        connectionManager.addConnection(
                username,
                connection,
                connectionManager.getProtocol(connection)
        );

        // Prepare initial user and group information.
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("users", store.listUsernames());
        data.put("groups", store.getGroupsFor(username));

        AppResponse response = new AppResponse(
                "auth_ok",
                null,
                true,
                "Login successful.",
                username,
                lastSeq,
                data,
                connectionManager.getProtocol(connection)
        );

        sendResponse(connection, response);

        // Synchronize messages received while the user was offline.
        messageService.sendHistory(connection, lastSeq);

        // Notify other online users.
        broadcastPresence(username, true);
    }

    // ---------------------------------------------------------
    // Logout
    // ---------------------------------------------------------

    private void handleLogout(WebSocket connection, AppRequest request) {

        String username = connection.getAttachment();

        if (username == null) {
            sendError(connection, request.id(), "NOT_LOGGED_IN",
                    "You are not logged in.");
            return;
        }

        AppResponse response = new AppResponse(
                "logout_ok",
                request.id(),
                true,
                "Logged out successfully.",
                username,
                null,
                null,
                connectionManager.getProtocol(connection)
        );

        sendResponse(connection, response);

        connectionManager.removeConnection(connection);
        connection.setAttachment(null);

        broadcastPresence(username, false);
    }

    // ---------------------------------------------------------
    // Private messaging
    // ---------------------------------------------------------

    private void handlePrivateMessage(
            WebSocket connection, AppRequest request) {

        String username = connection.getAttachment();

        if (username == null) {
            sendError(connection, request.id(), "NOT_LOGGED_IN",
                    "You must log in before sending messages.");
            return;
        }

        if (!isValidMessage(request.id(), request.text())) {
            sendError(connection, request.id(), "INVALID_MESSAGE",
                    "Message ID and valid message text are required.");
            return;
        }

        String recipient = normalizeUsername(request.to());

        if (recipient == null || !store.userExists(recipient)) {
            sendError(connection, request.id(), "USER_NOT_FOUND",
                    "The recipient does not exist.");
            return;
        }

        ChatMessage message = new ChatMessage(
                "chat",
                request.id(),
                username,
                recipient,
                request.text(),
                request.sentAt(),
                0,
                0,
                null,
                connectionManager.getProtocol(connection)
        );

        messageService.sendPrivateMessage(connection, message);
    }

    // ---------------------------------------------------------
    // Group creation
    // ---------------------------------------------------------

    private void handleGroupCreate(
            WebSocket connection, AppRequest request) {

        String username = connection.getAttachment();

        if (username == null) {
            sendError(connection, request.id(), "NOT_LOGGED_IN",
                    "You must log in before creating a group.");
            return;
        }

        if (request.id() == null || request.id().isBlank()) {
            sendError(connection, request.id(), "INVALID_REQUEST",
                    "A group creation ID is required.");
            return;
        }

        String name = request.name();

        if (name == null || name.isBlank()
                || name.length() > MAX_GROUP_NAME_LENGTH) {
            sendError(connection, request.id(), "INVALID_GROUP_NAME",
                    "Group name must contain 1-40 characters.");
            return;
        }

        List<String> members = new ArrayList<>();

        if (request.members() != null) {
            for (String member : request.members()) {

                String normalized = normalizeUsername(member);

                if (!isValidUsername(normalized)) {
                    sendError(connection, request.id(), "INVALID_MEMBER",
                            "A group member has an invalid username.");
                    return;
                }

                members.add(normalized);
            }
        }

        Store.GroupResult result;

        try {
            result = store.createGroup(
                    request.id(),
                    username,
                    name.trim(),
                    members
            );
        } catch (IllegalArgumentException e) {
            sendError(connection, request.id(), "INVALID_MEMBER",
                    "The creator or one of the members is not registered.");
            return;
        }

        Store.Group group = result.group();

        AppResponse response = new AppResponse(
                "group_created",
                request.id(),
                true,
                "Group created successfully.",
                username,
                null,
                group,
                connectionManager.getProtocol(connection)
        );

        // Send confirmation to the creator.
        sendResponse(connection, response);

        // Notify other online group members only for a new group.
        if (result.isNew()) {
            for (String member : group.members()) {

                if (member.equals(username)) {
                    continue;
                }

                WebSocket target = connectionManager.getConnection(member);

                if (target != null && target.isOpen()) {
                    sendResponse(target, response);
                }
            }
        }
    }

    // ---------------------------------------------------------
    // Group messaging
    // ---------------------------------------------------------

    private void handleGroupMessage(
            WebSocket connection, AppRequest request) {

        String username = connection.getAttachment();

        if (username == null) {
            sendError(connection, request.id(), "NOT_LOGGED_IN",
                    "You must log in before sending messages.");
            return;
        }

        if (!isValidMessage(request.id(), request.text())
                || request.groupId() == null
                || request.groupId() <= 0) {

            sendError(connection, request.id(), "INVALID_MESSAGE",
                    "A valid message ID, group ID, and text are required.");
            return;
        }

        ChatMessage message = new ChatMessage(
                "group_chat",
                request.id(),
                username,
                null,
                request.text(),
                request.sentAt(),
                0,
                0,
                request.groupId(),
                connectionManager.getProtocol(connection)
        );

        messageService.sendGroupMessage(connection, message);
    }

    // ---------------------------------------------------------
    // Message history
    // ---------------------------------------------------------

    private void handleHistory(
            WebSocket connection, AppRequest request) {

        String username = connection.getAttachment();

        if (username == null) {
            sendError(connection, request.id(), "NOT_LOGGED_IN",
                    "You must log in before requesting history.");
            return;
        }

        long lastSeq = request.lastSeq() == null
                ? 0
                : Math.max(0, request.lastSeq());

        messageService.sendHistory(connection, lastSeq);
    }

    // ---------------------------------------------------------
    // Presence notifications
    // ---------------------------------------------------------

    private void broadcastPresence(String username, boolean online) {

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("online", online);

        for (Map.Entry<String, WebSocket> entry
                : connectionManager.getConnections().entrySet()) {

            if (entry.getKey().equals(username)) {
                continue;
            }

            WebSocket target = entry.getValue();

            AppResponse response = new AppResponse(
                    "presence",
                    null,
                    true,
                    null,
                    username,
                    null,
                    data,
                    connectionManager.getProtocol(target)
            );

            sendResponse(target, response);
        }
    }

    // ---------------------------------------------------------
    // Validation helpers
    // ---------------------------------------------------------

    private String normalizeUsername(String username) {

        if (username == null) {
            return null;
        }

        return username.trim().toLowerCase(Locale.ROOT);
    }

    private boolean isValidUsername(String username) {

        return username != null
                && username.matches("[a-zA-Z0-9_]{3,20}");
    }

    private boolean isValidMessage(String id, String text) {

        return id != null
                && !id.isBlank()
                && text != null
                && !text.isBlank()
                && text.length() <= MAX_TEXT_LENGTH;
    }

    // ---------------------------------------------------------
    // Protocol-aware response sending
    // ---------------------------------------------------------

    private void sendError(
            WebSocket connection,
            String requestId,
            String code,
            String description) {

        ProtocolType protocolType = connectionManager.getProtocol(connection);

        AppResponse response = new AppResponse(
                "error",
                requestId,
                false,
                code + ": " + description,
                null,
                null,
                null,
                protocolType
        );

        sendResponse(connection, response);
    }

    private void sendResponse(
            WebSocket connection, AppResponse response) {

        if (connection == null || !connection.isOpen()) {
            return;
        }

        ProtocolType type = connectionManager.getProtocol(connection);

        if (type == null) {
            return;
        }

        Protocol protocol = protocolManager.getProtocol(type);
        byte[] encoded = protocol.encodeResponse(response);

        if (type == ProtocolType.JSON) {
            connection.send(new String(encoded, StandardCharsets.UTF_8));
        } else {
            connection.send(ByteBuffer.wrap(encoded));
        }
    }


    public void handleDisconnect(WebSocket connection) {

        if (connection == null) {
            return;
        }

        String username = connection.getAttachment();

        if (username == null) {
            connectionManager.removeConnection(connection);
            return;
        }

        // Check that this is still the user's active connection.
        boolean wasCurrentConnection =
                connectionManager.getConnection(username) == connection;

        connectionManager.removeConnection(connection);
        connection.setAttachment(null);

        if (wasCurrentConnection) {
            broadcastPresence(username, false);
        }
    }

}
