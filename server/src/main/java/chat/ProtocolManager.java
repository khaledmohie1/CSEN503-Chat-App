
package chat.protocol;

import chat.ProtocolType;

import java.util.EnumMap;
import java.util.Map;

public class ProtocolManager {

    private final Map<ProtocolType, Protocol> protocols =
            new EnumMap<>(ProtocolType.class);

    public ProtocolManager() {
        registerProtocol(new JsonProtocol());
        registerProtocol(new BinaryProtocol());
        registerProtocol(new ProtobufProtocol());
    }

    // Register a protocol implementation
    public void registerProtocol(Protocol protocol) {
        protocols.put(protocol.getProtocolType(), protocol);
    }

    // Get the selected protocol
    public Protocol getProtocol(ProtocolType type) {

        Protocol protocol = protocols.get(type);

        if (protocol == null) {
            throw new IllegalArgumentException(
                    "Unsupported protocol: " + type
            );
        }

        return protocol;
    }
}
