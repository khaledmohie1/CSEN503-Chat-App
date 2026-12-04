package chat;

import java.util.List;

public interface Store {

    record SaveResult(boolean isNew, ChatMessage message) {}

    record GroupInfo(long groupId, String name, List<String> members) {}

    record CreateGroupResult(boolean isNew, GroupInfo group) {}

    boolean createUser(String username, String password);

    boolean checkPassword(String username, String password);

    boolean userExists(String username);

    List<String> listUsernames();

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

    CreateGroupResult createGroup(
            String id,
            String name,
            String creator,
            List<String> members
    );

    List<GroupInfo> getGroupsFor(String username);

    boolean isGroupMember(long groupId, String username);

    List<ChatMessage> getMessagesFor(String username, long afterSeq);
}