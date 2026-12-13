package chat;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.google.gson.JsonSyntaxException;

import org.java_websocket.WebSocket;
import org.java_websocket.exceptions.WebsocketNotConnectedException;
import org.java_websocket.handshake.ClientHandshake;
import org.java_websocket.server.WebSocketServer;

import chat.metrics.ServerMetrics;
import chat.protocol.Protocol;
import chat.protocol.ProtocolManager;

import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * The chat server: one WebSocket server (port 3001) that speaks both application-layer protocols.
 *
 * <h2>Two protocols, one chat (Student 4)</h2>
 * <ul>
 *   <li>Each connection chooses its protocol when it connects:
 *       ws://laptop:3001/?protocol=json (Protocol A, default) or ?protocol=binary (Protocol B).</li>
 *   <li>Incoming frames are decoded by their frame type: text frame = JSON, binary frame = Protocol B.
 *       Both become the same JsonObject, so all the chat logic below is shared.</li>
 *   <li>Outgoing messages are encoded in the RECEIVER's protocol (see {@link #send}).
 *       So a Protocol A user and a Protocol B user can chat in both directions.</li>
 *   <li>Everyone is in the same online list, whatever their protocol.</li>
 * </ul>
 *
 * Threads: the library calls onMessage/onClose from several threads; every handler runs inside
 * synchronized(lock), so only one message is processed at a time.
 */
public final class ChatServer extends WebSocketServer {

    private static final int MAX_MESSAGE_BYTES = 16 * 1024;
    private static final int MAX_TEXT_LENGTH = 2000;

    private static final Pattern USERNAME_PATTERN =
            Pattern.compile("^[a-zA-Z0-9_]{3,20}$");

    private static final int MIN_PASSWORD_LENGTH = 6;
    // Heartbeat: the server pings every client every 4 s and disconnects one that has not answered
    // for about 6 s, so a phone that is cut off (airplane mode) leaves the online list and the
    // connection count within about 10 s. Browsers answer pings automatically.
    private static final int HEARTBEAT_SECONDS = 4;

    private final Store store;
    private final Gson gson = new Gson();
    private final Object lock = new Object();
    private final ProtocolManager protocols = new ProtocolManager();
    private final ServerMetrics metrics;

    // connection -> the protocol it chose when connecting
    private final Map<WebSocket, ProtocolType> protocolOf = new ConcurrentHashMap<>();

    // username -> open connections
    private final Map<String, Set<WebSocket>> online = new HashMap<>();

    public ChatServer(int port, Store store, ServerMetrics metrics) {
        super(new InetSocketAddress("0.0.0.0", port));

        this.store = store;
        this.metrics = metrics;

        setReuseAddr(true);
        setConnectionLostTimeout(HEARTBEAT_SECONDS);
    }

    // ------------------------------------------------------------
    // Connection events
    // ------------------------------------------------------------

    @Override
    public void onStart() {
        System.out.println("WebSocket server running on port " + getPort());
    }

    @Override
    public void onOpen(WebSocket conn, ClientHandshake handshake) {
        ProtocolType protocol = chosenProtocol(handshake.getResourceDescriptor());
        protocolOf.put(conn, protocol);
        metrics.connectionOpened(protocol);

        System.out.println("Connected: " + conn.getRemoteSocketAddress()
                + " using " + protocol
                + " (total sockets: " + getConnections().size() + ")");
    }

    /** Reads the protocol from the address the client connected to, e.g. "/?protocol=binary". */
    private static ProtocolType chosenProtocol(String resource) {
        if (resource != null && resource.toLowerCase().contains("protocol=binary")) {
            return ProtocolType.BINARY;
        }
        return ProtocolType.JSON; // default: Protocol A
    }

    @Override
    public void onClose(WebSocket conn, int code, String reason, boolean remote) {
        String username;

        synchronized (lock) {
            username = usernameOf(conn);
            removeSocket(conn);
        }
        metrics.connectionClosed(protocolOf.remove(conn));

        System.out.println("Disconnected: "
                + (username != null ? username : "(not logged in)")
                + " (code " + code + ", total sockets: "
                + getConnections().size() + ")");
    }

    @Override
    public void onError(WebSocket conn, Exception ex) {
        if (conn == null) {
            System.err.println("WebSocket server error: " + ex.getMessage());
        } else {
            System.err.println("Socket error (" + usernameOf(conn)
                    + "): " + ex.getMessage());
        }
    }

    /** Binary frame: Protocol B. */
    @Override
    public void onMessage(WebSocket conn, ByteBuffer bytes) {
        byte[] data = new byte[bytes.remaining()];
        bytes.get(data);
        handleFrame(conn, ProtocolType.BINARY, data);
    }

    /** Text frame: Protocol A (JSON). */
    @Override
    public void onMessage(WebSocket conn, String raw) {
        handleFrame(conn, ProtocolType.JSON, raw.getBytes(StandardCharsets.UTF_8));
    }

    // ------------------------------------------------------------
    // Incoming messages
    // ------------------------------------------------------------

    /**
     * Decodes one frame with the protocol of its frame type, then handles it.
     * Bad input of any kind gets an error reply and never crashes the server.
     */
    private void handleFrame(WebSocket conn, ProtocolType frameProtocol, byte[] data) {
        metrics.recordMessageReceived(frameProtocol, data.length);

        synchronized (lock) {
            try {
                if (data.length > MAX_MESSAGE_BYTES) {
                    sendError(conn, "INVALID_MESSAGE", "Message too large", null);
                    return;
                }

                JsonObject msg;
                try {
                    msg = protocols.get(frameProtocol).decode(data);
                } catch (JsonSyntaxException e) {
                    sendError(conn, "INVALID_JSON", "Message is not valid JSON", null);
                    return;
                } catch (IllegalArgumentException e) {
                    sendError(conn, "INVALID_MESSAGE", e.getMessage(), null);
                    return;
                }

                handleMessage(conn, msg);

            } catch (Exception e) {
                // Last safety net: a bug in one handler must not take the server down.
                System.err.println("Error while handling message: " + e);
                sendError(conn, "INVALID_MESSAGE", "Server could not process this message", null);
            }
        }
    }

    /** Handles one decoded message. The same code runs for both protocols. */
    private void handleMessage(WebSocket conn, JsonObject msg) {

        String type = getString(msg, "type");

        if (type == null) {
            sendError(conn, "INVALID_MESSAGE",
                    "Message must be a JSON object with a \"type\" field",
                    null);
            return;
        }

        if (usernameOf(conn) == null
                && !type.equals("register")
                && !type.equals("login")) {

            sendError(conn, "NOT_LOGGED_IN",
                    "Log in first", null);
            return;
        }

        switch (type) {
            case "register" -> handleRegister(conn, msg);
            case "login" -> handleLogin(conn, msg);
            case "chat" -> handleChat(conn, msg);
            case "logout" -> handleLogout(conn);
            case "group_create" -> handleGroupCreate(conn, msg);
            case "group_chat" -> handleGroupChat(conn, msg);

            default -> sendError(conn, "INVALID_MESSAGE",
                    "Unknown type: " + type, null);
        }
    }

    // ------------------------------------------------------------
    // Registration and login
    // ------------------------------------------------------------

    private void handleRegister(WebSocket conn, JsonObject msg) {

        String[] credentials = readCredentials(conn, msg);

        if (credentials == null) {
            return;
        }

        if (!store.createUser(credentials[0], credentials[1])) {
            sendError(conn, "USERNAME_TAKEN",
                    "This username is already taken", null);
            return;
        }

        System.out.println("Registered: " + credentials[0]);

        logIn(conn, credentials[0], 0);
    }

    private void handleLogin(WebSocket conn, JsonObject msg) {

        String[] credentials = readCredentials(conn, msg);

        if (credentials == null) {
            return;
        }

        if (!store.checkPassword(credentials[0], credentials[1])) {

            send(conn, json(
                    "type", "auth_error",
                    "reason", "Wrong username or password"
            ));

            return;
        }

        logIn(conn, credentials[0], readLastSeq(msg));
    }

    // ------------------------------------------------------------
    // Direct messages
    // ------------------------------------------------------------

    private void handleChat(WebSocket conn, JsonObject msg) {

        String id = getString(msg, "id");

        if (id == null || id.isEmpty() || id.length() > 100) {
            sendError(conn, "INVALID_MESSAGE",
                    "Missing or invalid field: id", null);
            return;
        }

        String toField = getString(msg, "to");

        if (toField == null) {
            sendError(conn, "INVALID_MESSAGE",
                    "Missing field: to", id);
            return;
        }

        String text = getString(msg, "text");

        if (text == null || text.isEmpty()
                || text.length() > MAX_TEXT_LENGTH) {

            sendError(conn, "INVALID_MESSAGE",
                    "Text must be 1-" + MAX_TEXT_LENGTH + " characters",
                    id);
            return;
        }

        String to = toField.toLowerCase();

        if (!store.userExists(to)) {
            sendError(conn, "UNKNOWN_USER",
                    "No user named " + toField, id);
            return;
        }

        String from = usernameOf(conn);

        Store.SaveResult result = store.saveMessage(
                "chat",
                id,
                from,
                to,
                text,
                getLong(msg, "sentAt")
        );

        ChatMessage message = result.message();

        send(conn, json(
                "type", "ack",
                "id", message.id(),
                "seq", message.seq(),
                "serverTime", message.serverTime()
        ));

        if (result.isNew()) {

            Set<WebSocket> targets =
                    new LinkedHashSet<>(socketsOf(to));

            targets.addAll(socketsOf(from));
            targets.remove(conn);

            for (WebSocket target : targets) {
                send(target, message);
            }
        }
    }

    // ------------------------------------------------------------
    // Group creation
    // ------------------------------------------------------------

    private void handleGroupCreate(WebSocket conn, JsonObject msg) {

        String id = getString(msg, "id");

        if (id == null || id.isEmpty() || id.length() > 100) {
            sendError(conn, "INVALID_MESSAGE",
                    "Missing or invalid field: id", null);
            return;
        }

        String name = getString(msg, "name");

        if (name == null || name.trim().isEmpty()) {
            sendError(conn, "INVALID_MESSAGE",
                    "Group name cannot be empty", id);
            return;
        }

        name = name.trim();

        JsonElement membersElement = msg.get("members");

        if (membersElement == null || !membersElement.isJsonArray()) {
            sendError(conn, "INVALID_MESSAGE",
                    "Members must be an array of usernames", id);
            return;
        }

        JsonArray membersArray = membersElement.getAsJsonArray();

        Set<String> members = new LinkedHashSet<>();

        for (JsonElement element : membersArray) {

            if (!element.isJsonPrimitive()
                    || !element.getAsJsonPrimitive().isString()) {

                sendError(conn, "INVALID_MESSAGE",
                        "Every group member must be a username", id);
                return;
            }

            String member = element.getAsString();

            if (!USERNAME_PATTERN.matcher(member).matches()) {
                sendError(conn, "INVALID_MESSAGE",
                        "Invalid username in group members: " + member,
                        id);
                return;
            }

            member = member.toLowerCase();

            if (!store.userExists(member)) {
                sendError(conn, "UNKNOWN_USER",
                        "No user named " + member, id);
                return;
            }

            members.add(member);
        }

        String creator = usernameOf(conn);

        Store.GroupResult result;

        try {
            result = store.createGroup(
                    id,
                    creator,
                    name,
                    new ArrayList<>(members)
            );

        } catch (IllegalArgumentException e) {
            sendError(conn, "UNKNOWN_USER",
                    e.getMessage(), id);
            return;
        }

        Store.Group group = result.group();

        if (group == null || !group.members().contains(creator)) {
            sendError(conn, "INVALID_MESSAGE",
                    "This group creation request ID is already in use",
                    id);
            return;
        }

        Map<String, Object> response = json(
                "type", "group_created",
                "groupId", group.groupId(),
                "name", group.name(),
                "members", group.members()
        );

        if (result.isNew()) {

            Set<WebSocket> targets = new LinkedHashSet<>();

            for (String member : group.members()) {
                targets.addAll(socketsOf(member));
            }

            for (WebSocket target : targets) {
                send(target, response);
            }

            System.out.println("Group created: " + group.name()
                    + " (ID: " + group.groupId() + ")");

        } else {
            send(conn, response);
        }
    }

    // ------------------------------------------------------------
    // Group messages
    // ------------------------------------------------------------

    private void handleGroupChat(WebSocket conn, JsonObject msg) {

        String id = getString(msg, "id");

        if (id == null || id.isEmpty() || id.length() > 100) {
            sendError(conn, "INVALID_MESSAGE",
                    "Missing or invalid field: id", null);
            return;
        }

        Long groupId = getLong(msg, "groupId");

        if (groupId == null || groupId <= 0) {
            sendError(conn, "INVALID_MESSAGE",
                    "Invalid groupId", id);
            return;
        }

        String from = usernameOf(conn);

        Store.Group group = store.getGroup(groupId);

        if (group == null || !group.members().contains(from)) {
            sendError(conn, "INVALID_MESSAGE",
                    "You are not a member of this group", id);
            return;
        }

        String text = getString(msg, "text");

        if (text == null || text.isEmpty()
                || text.length() > MAX_TEXT_LENGTH) {

            sendError(conn, "INVALID_MESSAGE",
                    "Text must be 1-" + MAX_TEXT_LENGTH + " characters",
                    id);
            return;
        }

        Store.SaveResult result = store.saveGroupMessage(
                id,
                from,
                groupId,
                text,
                getLong(msg, "sentAt")
        );

        ChatMessage message = result.message();

        send(conn, json(
                "type", "ack",
                "id", message.id(),
                "seq", message.seq(),
                "serverTime", message.serverTime()
        ));

        if (result.isNew()) {

            Set<WebSocket> targets = new LinkedHashSet<>();

            for (String member : group.members()) {
                targets.addAll(socketsOf(member));
            }

            targets.remove(conn);

            for (WebSocket target : targets) {
                send(target, message);
            }
        }
    }

    // ------------------------------------------------------------
    // Logout
    // ------------------------------------------------------------

    private void handleLogout(WebSocket conn) {
        removeSocket(conn);
        conn.setAttachment(null);
    }

    // ------------------------------------------------------------
    // Login and online tracking
    // ------------------------------------------------------------

    private void logIn(WebSocket conn, String username, long lastSeq) {

        if (usernameOf(conn) != null) {
            removeSocket(conn);
        }

        boolean wasOffline = socketsOf(username).isEmpty();

        conn.setAttachment(username);

        online.computeIfAbsent(username, name -> new HashSet<>())
                .add(conn);

        System.out.println("Logged in: " + username
                + " (online users: " + online.size() + ")");

        List<Map<String, Object>> users = new ArrayList<>();

        for (String name : store.listUsernames()) {

            if (!name.equals(username)) {
                users.add(json(
                        "username", name,
                        "online", online.containsKey(name)
                ));
            }
        }

        List<Map<String, Object>> groups = new ArrayList<>();

        for (Store.Group group : store.getGroupsFor(username)) {

            groups.add(json(
                    "groupId", group.groupId(),
                    "name", group.name(),
                    "members", group.members()
            ));
        }

        send(conn, json(
                "type", "auth_ok",
                "username", username,
                "users", users,
                "groups", groups
        ));

        sendHistory(conn, lastSeq);

        if (wasOffline) {
            broadcastPresence(username, true);
        }
    }

    private void removeSocket(WebSocket conn) {

        String username = usernameOf(conn);

        if (username == null) {
            return;
        }

        Set<WebSocket> sockets = online.get(username);

        if (sockets == null) {
            return;
        }

        sockets.remove(conn);

        if (sockets.isEmpty()) {
            online.remove(username);
            broadcastPresence(username, false);
        }
    }

    private void broadcastPresence(String username, boolean isOnline) {

        Map<String, Object> presence = json(
                "type", "presence",
                "username", username,
                "online", isOnline
        );

        for (Map.Entry<String, Set<WebSocket>> entry : online.entrySet()) {

            if (entry.getKey().equals(username)) {
                continue;
            }

            for (WebSocket conn : entry.getValue()) {
                send(conn, presence);
            }
        }
    }

    private void sendHistory(WebSocket conn, long lastSeq) {

        send(conn, json(
                "type", "history",
                "messages", store.getMessagesFor(usernameOf(conn), lastSeq)
        ));
    }

    // ------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------

    private static String usernameOf(WebSocket conn) {
        return conn.getAttachment();
    }

    private Set<WebSocket> socketsOf(String username) {
        return online.getOrDefault(username, Set.of());
    }

    /**
     * Sends one message, encoded in the RECEIVER's protocol: a text frame for Protocol A (JSON),
     * a binary frame for Protocol B. This is what lets A and B users talk to each other.
     */
    private void send(WebSocket conn, Object message) {

        if (!conn.isOpen()) {
            return;
        }

        ProtocolType protocol = protocolOf.getOrDefault(conn, ProtocolType.JSON);
        Protocol encoder = protocols.get(protocol);
        byte[] data = encoder.encode(gson.toJsonTree(message).getAsJsonObject());

        try {
            if (protocol == ProtocolType.BINARY) {
                conn.send(data);
            } else {
                conn.send(new String(data, StandardCharsets.UTF_8));
            }
            metrics.recordMessageSent(protocol, data.length);

        } catch (WebsocketNotConnectedException e) {
            // Connection closed between checking and sending; onClose will clean it up.
            metrics.recordFailedDelivery();
        }
    }

    private void sendError(
            WebSocket conn,
            String code,
            String message,
            String refId
    ) {

        Map<String, Object> error = json(
                "type", "error",
                "code", code,
                "message", message
        );

        if (refId != null) {
            error.put("refId", refId);
        }

        send(conn, error);
    }

    private String[] readCredentials(WebSocket conn, JsonObject msg) {

        String username = getString(msg, "username");

        if (username == null
                || !USERNAME_PATTERN.matcher(username).matches()) {

            sendError(conn, "INVALID_MESSAGE",
                    "Username must be 3-20 letters, digits or _",
                    null);
            return null;
        }

        String password = getString(msg, "password");

        if (password == null || password.length() < MIN_PASSWORD_LENGTH) {

            sendError(conn, "INVALID_MESSAGE",
                    "Password must be at least "
                            + MIN_PASSWORD_LENGTH + " characters",
                    null);
            return null;
        }

        return new String[]{
                username.toLowerCase(),
                password
        };
    }

    private static long readLastSeq(JsonObject msg) {

        Long lastSeq = getLong(msg, "lastSeq");

        return (lastSeq != null && lastSeq >= 0)
                ? lastSeq
                : 0;
    }

    private static String getString(JsonObject obj, String key) {

        JsonElement element = obj.get(key);

        if (element == null || !element.isJsonPrimitive()) {
            return null;
        }

        JsonPrimitive primitive = element.getAsJsonPrimitive();

        return primitive.isString()
                ? primitive.getAsString()
                : null;
    }

    private static Long getLong(JsonObject obj, String key) {

        JsonElement element = obj.get(key);

        if (element == null || !element.isJsonPrimitive()) {
            return null;
        }

        JsonPrimitive primitive = element.getAsJsonPrimitive();

        return primitive.isNumber()
                ? primitive.getAsLong()
                : null;
    }

    private static Map<String, Object> json(Object... keysAndValues) {

        Map<String, Object> map = new LinkedHashMap<>();

        for (int i = 0; i < keysAndValues.length; i += 2) {
            map.put((String) keysAndValues[i], keysAndValues[i + 1]);
        }

        return map;
    }
}