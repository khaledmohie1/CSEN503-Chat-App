package chat;

import java.util.List;

/**
 * Everything the chat server needs from storage.
 */
public interface Store extends AutoCloseable {

    record SaveResult(boolean isNew, ChatMessage message) {}

    /** A group chat. Members are in join order, with the creator first. */
    record Group(long groupId, String name, List<String> members) {}

    /** Result of creating a group. */
    record GroupResult(boolean isNew, Group group) {}

    // Users

    boolean createUser(String username, String password);

    boolean checkPassword(String username, String password);

    boolean userExists(String username);

    List<String> listUsernames();

    // Messages

    SaveResult saveMessage(
            String type,
            String id,
            String from,
            String to,
            String text,
            Long sentAt
    );

    SaveResult saveGroupMessage(
            String id,
            String from,
            long groupId,
            String text,
            Long sentAt
    );

    List<ChatMessage> getMessagesFor(String username, long afterSeq);

    // Groups

    GroupResult createGroup(
            String createId,
            String creator,
            String name,
            List<String> members
    );

    Group getGroup(long groupId);

    List<Group> getGroupsFor(String username);

    @Override
    default void close() {
    }
}