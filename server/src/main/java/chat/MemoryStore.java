package chat;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public class MemoryStore implements Store {

    private final Map<String, String> passwords = new HashMap<>();

    private final List<ChatMessage> messages = new ArrayList<>();
    private final Map<String, ChatMessage> messagesById = new HashMap<>();

    private final Map<Long, GroupInfo> groups = new LinkedHashMap<>();
    private final Map<String, GroupInfo> groupsByRequestId = new HashMap<>();

    private long nextSeq = 1;
    private long nextGroupId = 1;

    @Override
    public synchronized boolean createUser(String username, String password) {
        if (passwords.containsKey(username)) return false;

        passwords.put(username, password);
        return true;
    }

    @Override
    public synchronized boolean checkPassword(String username, String password) {
        String stored = passwords.get(username);
        return stored != null && stored.equals(password);
    }

    @Override
    public synchronized boolean userExists(String username) {
        return passwords.containsKey(username);
    }

    @Override
    public synchronized List<String> listUsernames() {
        return new ArrayList<>(passwords.keySet());
    }

    @Override
    public synchronized SaveResult saveMessage(
            String type,
            String id,
            String from,
            String to,
            String text,
            Long sentAt) {

        ChatMessage existing = messagesById.get(id);

        if (existing != null) {
            return new SaveResult(false, existing);
        }

        ChatMessage stored = new ChatMessage(
                type,
                id,
                from,
                to,
                text,
                sentAt,
                nextSeq++,
                System.currentTimeMillis(),
                null
        );

        messages.add(stored);
        messagesById.put(id, stored);

        return new SaveResult(true, stored);
    }

    @Override
    public synchronized SaveResult saveGroupMessage(
            String id,
            String from,
            long groupId,
            String text,
            Long sentAt) {

        ChatMessage existing = messagesById.get(id);

        if (existing != null) {
            return new SaveResult(false, existing);
        }

        ChatMessage stored = new ChatMessage(
                "group_chat",
                id,
                from,
                null,
                text,
                sentAt,
                nextSeq++,
                System.currentTimeMillis(),
                groupId
        );

        messages.add(stored);
        messagesById.put(id, stored);

        return new SaveResult(true, stored);
    }

    @Override
    public synchronized CreateGroupResult createGroup(
            String id,
            String name,
            String creator,
            List<String> members) {

        GroupInfo existing = groupsByRequestId.get(id);

        if (existing != null) {
            return new CreateGroupResult(false, existing);
        }

        Set<String> uniqueMembers = new LinkedHashSet<>(members);
        uniqueMembers.add(creator);

        GroupInfo group = new GroupInfo(
                nextGroupId++,
                name,
                new ArrayList<>(uniqueMembers)
        );

        groups.put(group.groupId(), group);
        groupsByRequestId.put(id, group);

        return new CreateGroupResult(true, group);
    }

    @Override
    public synchronized List<GroupInfo> getGroupsFor(String username) {
        List<GroupInfo> result = new ArrayList<>();

        for (GroupInfo group : groups.values()) {
            if (group.members().contains(username)) {
                result.add(group);
            }
        }

        return result;
    }

    @Override
    public synchronized boolean isGroupMember(long groupId, String username) {
        GroupInfo group = groups.get(groupId);

        return group != null && group.members().contains(username);
    }

    @Override
    public synchronized List<ChatMessage> getMessagesFor(
            String username,
            long afterSeq) {

        List<ChatMessage> result = new ArrayList<>();

        for (ChatMessage message : messages) {

            if (message.seq() <= afterSeq) {
                continue;
            }

            // Individual message
            if (message.groupId() == null) {
                if (message.from().equals(username)
                        || username.equals(message.to())) {
                    result.add(message);
                }
            }

            // Group message
            else if (isGroupMember(message.groupId(), username)) {
                result.add(message);
            }
        }

        return result;
    }
}