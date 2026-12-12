package chat.protocol;

import chat.ProtocolType;
import com.google.gson.JsonObject;

/**
 * One application-layer protocol: how a message is turned into bytes and back (Student 4).
 *
 * The chat logic in ChatServer always works with a JsonObject (the message described in
 * docs/protocol.md). A protocol only changes how that message travels:
 * <ul>
 *   <li>{@link JsonProtocol}: Protocol A, readable JSON text</li>
 *   <li>{@link BinaryProtocol}: Protocol B, compact binary</li>
 * </ul>
 * Because both protocols carry the same messages, a user on Protocol A can chat with a user on
 * Protocol B: the server decodes with the sender's protocol and encodes with the receiver's.
 */
public interface Protocol {

    ProtocolType getProtocolType();

    /** Turns a message into the bytes sent over the network. */
    byte[] encode(JsonObject message);

    /**
     * Turns received bytes back into a message.
     *
     * @throws IllegalArgumentException          if the bytes are not a valid message in this protocol
     * @throws com.google.gson.JsonSyntaxException (JSON only) if the text is not valid JSON
     */
    JsonObject decode(byte[] data);
}
