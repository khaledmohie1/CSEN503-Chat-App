package chat;

/**
 * One stored chat message, exactly as it is sent to clients.
 * Gson converts this record into JSON using these field names.
 *
 * @param type       "chat" for individual messages, "group_chat" for group messages
 * @param id         unique ID created by the sender's client
 * @param from       sender's username
 * @param to         recipient's username; null for group messages
 * @param text       message text
 * @param sentAt     sender's timestamp (ms), may be null
 * @param seq        server-generated sequence number
 * @param serverTime server's timestamp when stored (ms)
 * @param groupId    group ID; null for individual messages
 */
public record ChatMessage( //student 4 added protocolUsed
        String type,
        String id,
        String from,
        String to,
        String text,
        Long sentAt,
        long seq,
        long serverTime,
        Long groupId,
        ProtocolType protocolUsed  ) {
}