package chat;

/**
 * One stored chat message, exactly as it is sent to clients (see docs/protocol.md).
 * Gson turns this record into JSON using these field names.
 *
 * @param type       "chat" (one-to-one) or "group_chat"
 * @param id         unique id created by the sender's client
 * @param from       sender's username
 * @param to         recipient's username; null for group messages
 * @param groupId    id of the group; null for one-to-one messages
 * @param text       message text
 * @param sentAt     sender's timestamp (ms), may be null
 * @param seq        server-generated sequence number
 * @param serverTime server's timestamp when stored (ms)
 */
public record ChatMessage(
        String type,
        String id,
        String from,
        String to,
        Long groupId,
        String text,
        Long sentAt,
        long seq,
        long serverTime) {
}