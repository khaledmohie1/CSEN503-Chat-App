package chat;

/**
 * The two application-layer protocols a client can choose (Student 4).
 * <ul>
 *   <li>JSON: Protocol A. Each message is a JSON text frame (see docs/protocol.md).</li>
 *   <li>BINARY: Protocol B. The same messages in a compact binary format, sent as binary frames.</li>
 * </ul>
 * Both carry exactly the same messages; only the way they are written as bytes differs.
 */
public enum ProtocolType {
    JSON,
    BINARY
}
