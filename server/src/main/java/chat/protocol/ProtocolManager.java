package chat.protocol;

import chat.ProtocolType;

import java.util.EnumMap;
import java.util.Map;

/** Keeps one instance of each protocol, so the server can look one up by its type (Student 4). */
public class ProtocolManager {

    private final Map<ProtocolType, Protocol> protocols = new EnumMap<>(ProtocolType.class);

    public ProtocolManager() {
        register(new JsonProtocol());
        register(new BinaryProtocol());
    }

    private void register(Protocol protocol) {
        protocols.put(protocol.getProtocolType(), protocol);
    }

    public Protocol get(ProtocolType type) {
        Protocol protocol = protocols.get(type);
        if (protocol == null) throw new IllegalArgumentException("Unsupported protocol: " + type);
        return protocol;
    }
}
