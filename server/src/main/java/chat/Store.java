package chat;

import java.util.List;

/**
 * Everything the chat server needs from storage.
 * {@link MemoryStore} keeps data in memory (used for tests and for the "no database" performance
 * comparison); {@link SqliteStore} keeps it in an SQLite file. The rest of the server only talks to
 * this interface, so it does not know or care which one it is using.
 *
 * Implementations must be thread-safe: the WebSocket server, and later the HTTP/SSE server,
 * may call these methods from different threads at the same time.
 *
 * Usernames: callers pass them in lower case (the server lower-cases them). Implementations
 * also lower-case them again, so "Khaled" and "khaled" are always the same user.
 */
public interface Store extends AutoCloseable {

    /** Result of saving a message: isNew is false when a message with the same id already existed. */
    record SaveResult(boolean isNew, ChatMessage message) {
    }

    /** A group chat. members is in join order: the creator first. */
    record Group(long groupId, String name, List<String> members) {
    }

    /** Result of creating a group: isNew is false when this create request was already processed. */
    record GroupResult(boolean isNew, Group group) {
    }

    // ---------------------------------------------------------------- users

    /** @return true if created, false if the username is already taken. */
    boolean createUser(String username, String password);

    /** @return true if the user exists and the password matches. */
    boolean checkPassword(String username, String password);

    boolean userExists(String username);

    List<String> listUsernames();

    // ------------------------------------------------------------- messages

    /**
     * Stores a new one-to-one message and gives it the next seq number.
     * If a message with the same id was already stored, nothing is stored again and the
     * original stored message is returned with isNew = false.
     */
    SaveResult saveMessage(String type, String id, String from, String to, String text, Long sentAt);

    /**
     * Stores a new group message (type "group_chat"), with the same duplicate rule as
     * {@link #saveMessage}. The caller must already have checked that the group exists and that
     * the sender is a member.
     */
    SaveResult saveGroupMessage(String id, String from, long groupId, String text, Long sentAt);

    /**
     * All messages sent by or to this user, plus all messages of the groups this user belongs to,
     * with seq greater than afterSeq, in seq order. Used for offline sync and for history on a new
     * device (afterSeq = 0).
     */
    List<ChatMessage> getMessagesFor(String username, long afterSeq);

    // --------------------------------------------------------------- groups

    /**
     * Creates a group. The creator is added automatically and duplicates in members are ignored.
     * createId is the client's id of the group_create message: if the same createId arrives again,
     * no second group is created and the existing one is returned with isNew = false.
     *
     * @throws IllegalArgumentException if the creator or any member is not a registered user
     */
    GroupResult createGroup(String createId, String creator, String name, List<String> members);

    /** @return the group, or null if no group has this id. */
    Group getGroup(long groupId);

    /** All groups this user belongs to, ordered by groupId. */
    List<Group> getGroupsFor(String username);

    /** Releases resources (the database connection). Does nothing by default. */
    @Override
    default void close() {
    }
}
