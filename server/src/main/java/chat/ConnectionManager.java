
package chat;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.java_websocket.WebSocket;

public class ConnectionManager {

    // Stores each online username and its WebSocket connection.
    private final Map<String, WebSocket> connections = new ConcurrentHashMap<>();

    // Stores the protocol selected by each connection.
    private final Map<WebSocket, ProtocolType> protocols = new ConcurrentHashMap<>();

    public void setProtocol(WebSocket connection, ProtocolType protocol) {
        protocols.put(connection, protocol);
    }

    // Add a connected user.
    public void addConnection(String username, WebSocket connection,
                              ProtocolType protocol) {

        connections.put(username, connection);
        protocols.put(connection, protocol);
    }

    // Remove a connection.
    public void removeConnection(WebSocket connection) {

        connections.entrySet().removeIf(
                entry -> entry.getValue().equals(connection));

        protocols.remove(connection);
    }

    // Get a user's connection.
    public WebSocket getConnection(String username) {
        return connections.get(username);
    }

    // Get the protocol used by a connection.
    public ProtocolType getProtocol(WebSocket connection) {
        return protocols.get(connection);
    }

    // Check whether a user is online.
    public boolean isOnline(String username) {
        return connections.containsKey(username);
    }

    // Get all online usernames.
    public Map<String, WebSocket> getConnections() {
        return Map.copyOf(connections);
    }
}
