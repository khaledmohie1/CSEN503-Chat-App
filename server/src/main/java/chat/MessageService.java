
package chat;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.java_websocket.WebSocket;

import chat.protocol.Protocol;
import chat.protocol.ProtocolManager;

public class MessageService {

    private static final int MAX_TEXT_LENGTH = 2000;

    private final Store store;
    private final ConnectionManager connectionManager;
    private final ProtocolManager protocolManager;

    public MessageService(
            Store store,
            ConnectionManager connectionManager,
            ProtocolManager protocolManager) {

        this.store = store;
        this.connectionManager = connectionManager;
        this.protocolManager = protocolManager;
    }

    // --------------------------------------------------
    // PRIVATE MESSAGING
    // --------------------------------------------------

    public void sendPrivateMessage(
            WebSocket senderConnection,
            ChatMessage message) {

        String sender = senderConnection.getAttachment();

        if (sender == null) {
            sendError(senderConnection, message.id(),
                    "NOT_LOGGED_IN", "Log in first");
            return;
        }

        // Validate message ID.
        if (message.id() == null
                || message.id().isBlank()
                || message.id().length() > 100) {

            sendError(senderConnection, null,
                    "INVALID_MESSAGE", "Invalid message ID");
            return;
        }

        // Validate recipient.
        if (message.to() == null || message.to().isBlank()) {
            sendError(senderConnection, message.id(),
                    "INVALID_MESSAGE", "Recipient is required");
            return;
        }

        String recipient = message.to().toLowerCase(Locale.ROOT);

        if (!store.userExists(recipient)) {
            sendError(senderConnection, message.id(),
                    "UNKNOWN_USER", "Recipient does not exist");
            return;
        }

        // Validate message text.
        if (message.text() == null
                || message.text().isBlank()
                || message.text().length() > MAX_TEXT_LENGTH) {

            sendError(senderConnection, message.id(),
                    "INVALID_MESSAGE", "Invalid message text");
            return;
        }

        // Save message. Store handles duplicate detection.
        Store.SaveResult result = store.saveMessage(
                "chat",
                message.id(),
                sender,
                recipient,
                message.text(),
                message.sentAt()
        );

        ChatMessage savedMessage = result.message();

        // Always acknowledge, including duplicate messages.
        sendAck(senderConnection, savedMessage);

        // Deliver only if this is a new message.
        if (result.isNew()) {

            WebSocket recipientConnection =
                    connectionManager.getConnection(recipient);

            if (recipientConnection != null
                    && !recipientConnection.equals(senderConnection)) {

                sendChatMessage(recipientConnection, savedMessage);
            }
        }
    }

    // --------------------------------------------------
    // GROUP MESSAGING
    // --------------------------------------------------

    public void sendGroupMessage(
            WebSocket senderConnection,
            ChatMessage message) {

        String sender = senderConnection.getAttachment();

        if (sender == null) {
            sendError(senderConnection, message.id(),
                    "NOT_LOGGED_IN", "Log in first");
            return;
        }

        // Validate message ID.
        if (message.id() == null
                || message.id().isBlank()
                || message.id().length() > 100) {

            sendError(senderConnection, null,
                    "INVALID_MESSAGE", "Invalid message ID");
            return;
        }

        // Validate group ID.
        Long groupId = message.groupId();

        if (groupId == null || groupId <= 0) {
            sendError(senderConnection, message.id(),
                    "INVALID_MESSAGE", "Invalid group ID");
            return;
        }

        // Retrieve the group.
        Store.Group group = store.getGroup(groupId);

        if (group == null) {
            sendError(senderConnection, message.id(),
                    "UNKNOWN_GROUP", "Group does not exist");
            return;
        }

        // Check group membership using the Store.Group record.
        if (!group.members().contains(sender)) {
            sendError(senderConnection, message.id(),
                    "NOT_GROUP_MEMBER",
                    "You are not a member of this group");
            return;
        }

        // Validate message text.
        if (message.text() == null
                || message.text().isBlank()
                || message.text().length() > MAX_TEXT_LENGTH) {

            sendError(senderConnection, message.id(),
                    "INVALID_MESSAGE", "Invalid message text");
            return;
        }

        // Save message and detect duplicates.
        Store.SaveResult result = store.saveGroupMessage(
                message.id(),
                sender,
                groupId,
                message.text(),
                message.sentAt()
        );

        ChatMessage savedMessage = result.message();

        // Always acknowledge the sender.
        sendAck(senderConnection, savedMessage);

        // Do not deliver duplicate messages again.
        if (!result.isNew()) {
            return;
        }

        // Deliver to every online group member except sender.
        Set<WebSocket> targets = new LinkedHashSet<>();

        for (String member : group.members()) {

            WebSocket connection =
                    connectionManager.getConnection(member);

            if (connection != null) {
                targets.add(connection);
            }
        }

        targets.remove(senderConnection);

        for (WebSocket target : targets) {
            sendChatMessage(target, savedMessage);
        }
    }

    // --------------------------------------------------
    // OFFLINE MESSAGE SYNCHRONIZATION
    // --------------------------------------------------

    public List<ChatMessage> getMissedMessages(
            String username,
            long lastSequence) {

        if (username == null || lastSequence < 0) {
            return List.of();
        }

        return store.getMessagesFor(username, lastSequence);
    }

    public void sendHistory(
            WebSocket connection,
            long lastSequence) {

        String username = connection.getAttachment();

        if (username == null) {
            sendError(connection, null,
                    "NOT_LOGGED_IN", "Log in first");
            return;
        }

        if (lastSequence < 0) {
            sendError(connection, null,
                    "INVALID_SEQUENCE", "Invalid last sequence");
            return;
        }

        List<ChatMessage> messages =
                getMissedMessages(username, lastSequence);

        ProtocolType protocolType =
                connectionManager.getProtocol(connection);

        AppResponse response = new AppResponse(
                "history",
                null,
                true,
                null,
                username,
                lastSequence,
                messages,
                protocolType
        );

        sendResponse(connection, response);
    }

    // --------------------------------------------------
    // ACKNOWLEDGMENTS
    // --------------------------------------------------

    private void sendAck(
            WebSocket connection,
            ChatMessage message) {

        Map<String, Object> data = Map.of(
                "id", message.id(),
                "seq", message.seq(),
                "serverTime", message.serverTime()
        );

        ProtocolType protocolType =
                connectionManager.getProtocol(connection);

        AppResponse response = new AppResponse(
                "ack",
                message.id(),
                true,
                null,
                null,
                message.seq(),
                data,
                protocolType
        );

        sendResponse(connection, response);
    }

    // --------------------------------------------------
    // ERROR RESPONSES
    // --------------------------------------------------

    private void sendError(
            WebSocket connection,
            String requestId,
            String code,
            String description) {

        ProtocolType protocolType =
                connectionManager.getProtocol(connection);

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

    // --------------------------------------------------
    // PROTOCOL-AWARE SENDING
    // --------------------------------------------------

    private void sendResponse(
            WebSocket connection,
            AppResponse response) {

        if (connection == null || !connection.isOpen()) {
            return;
        }

        ProtocolType type =
                connectionManager.getProtocol(connection);

        if (type == null) {
            return;
        }

        Protocol protocol = protocolManager.getProtocol(type);

        byte[] encoded = protocol.encodeResponse(response);

        sendEncoded(connection, type, encoded);
    }

    private void sendChatMessage(
            WebSocket connection,
            ChatMessage message) {

        if (connection == null || !connection.isOpen()) {
            return;
        }

        ProtocolType type =
                connectionManager.getProtocol(connection);

        if (type == null) {
            return;
        }

        Protocol protocol = protocolManager.getProtocol(type);

        byte[] encoded = protocol.encodeChatMessage(message);

        sendEncoded(connection, type, encoded);
    }

    private void sendEncoded(
            WebSocket connection,
            ProtocolType type,
            byte[] data) {

        if (!connection.isOpen()) {
            return;
        }

        // JSON uses WebSocket text frames.
        // BINARY uses WebSocket binary frames.
        if (type == ProtocolType.JSON) {

            connection.send(new String(
                    data, StandardCharsets.UTF_8));

        } else if (type == ProtocolType.BINARY) {

            connection.send(ByteBuffer.wrap(data));
        }
    }
}
