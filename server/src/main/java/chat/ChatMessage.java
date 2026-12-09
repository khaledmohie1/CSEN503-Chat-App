package chat;

/**
 * One stored chat message, exactly as it is sent to clients (see docs/protocol.md).
 * Gson turns this record into JSON using these field names. Gson leaves out null fields, so a
 * one-to-one message has no "groupId" in its JSON and a group message has no "to".
 *
 * @param type       "chat" (one-to-one) or "group_chat"
 * @param id         unique id created by the sender's client; used to detect duplicates
 * @param from       sender's username
 * @param to         recipient's username; null for group messages
 * @param groupId    id of the group; null for one-to-one messages
 * @param text       message text
 * @param sentAt     sender's clock when sent (ms), may be null
 * @param seq        number given by the server when stored; used for ordering and offline sync
 * @param serverTime server's clock when stored (ms)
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
