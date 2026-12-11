package chat;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Storage kept in memory.
 * Everything is lost when the server restarts.
 */
public class MemoryStore implements Store {

    private final Map<String, String> passwords = new HashMap<>();
    private final List<ChatMessage> messages = new ArrayList<>();
    private final Map<String, ChatMessage> messagesById = new HashMap<>();
    private final Map<Long, Group> groups = new HashMap<>();
    private final Map<String, Long> groupIdsByCreateId = new HashMap<>();

    private long nextSeq = 1;
    private long nextGroupId = 1;

    private static String normalize(String username) {
        return username.toLowerCase(Locale.ROOT);
    }

    // Users

    @Override
    public synchronized boolean createUser(String username, String password) {
        String name = normalize(username);

        if (passwords.containsKey(name)) {
            return false;
        }

        passwords.put(name, password);
        return true;
    }

    @Override
    public synchronized boolean checkPassword(String username, String password) {
        String stored = passwords.get(normalize(username));
        return stored != null && stored.equals(password);
    }

    @Override
    public synchronized boolean userExists(String username) {
        return passwords.containsKey(normalize(username));
    }

    @Override
    public synchronized List<String> listUsernames() {
        List<String> names = new ArrayList<>(passwords.keySet());
        names.sort(null);
        return names;
    }

    // Messages

    @Override
    public synchronized SaveResult saveMessage(
            String type,
            String id,
            String from,
            String to,
            String text,
            Long sentAt
    ) {
        return store(type, id, normalize(from), normalize(to),
                null, text, sentAt);
    }

    @Override
    public synchronized SaveResult saveGroupMessage(
            String id,
            String from,
            long groupId,
            String text,
            Long sentAt
    ) {
        return store("group_chat", id, normalize(from), null,
                groupId, text, sentAt);
    }

    private SaveResult store(
            String type,
            String id,
            String from,
            String to,
            Long groupId,
            String text,
            Long sentAt
    ) {
        ChatMessage existing = messagesById.get(id);

        if (existing != null) {
            return new SaveResult(false, existing);
        }

        ChatMessage stored = new ChatMessage(
                type,
                id,
                from,
                to,
                groupId,
                text,
                sentAt,
                nextSeq++,
                System.currentTimeMillis()
        );

        messages.add(stored);
        messagesById.put(id, stored);

        return new SaveResult(true, stored);
    }

    @Override
    public synchronized List<ChatMessage> getMessagesFor(
            String username,
            long afterSeq
    ) {
        String name = normalize(username);
        List<ChatMessage> result = new ArrayList<>();

        for (ChatMessage message : messages) {
            if (message.seq() <= afterSeq) {
                continue;
            }

            boolean mine = message.from().equals(name)
                    || name.equals(message.to());

            Group group = message.groupId() == null
                    ? null
                    : groups.get(message.groupId());

            boolean inMyGroup = group != null
                    && group.members().contains(name);

            if (mine || inMyGroup) {
                result.add(message);
            }
        }

        return result;
    }

    // Groups

    @Override
    public synchronized GroupResult createGroup(
            String createId,
            String creator,
            String name,
            List<String> members
    ) {
        Long existingId = groupIdsByCreateId.get(createId);

        if (existingId != null) {
            return new GroupResult(false, groups.get(existingId));
        }

        Set<String> all = new LinkedHashSet<>();
        all.add(normalize(creator));

        for (String member : members) {
            all.add(normalize(member));
        }

        for (String member : all) {
            if (!passwords.containsKey(member)) {
                throw new IllegalArgumentException("Unknown user: " + member);
            }
        }

        Group group = new Group(
                nextGroupId++,
                name,
                List.copyOf(all)
        );

        groups.put(group.groupId(), group);
        groupIdsByCreateId.put(createId, group.groupId());

        return new GroupResult(true, group);
    }

    @Override
    public synchronized Group getGroup(long groupId) {
        return groups.get(groupId);
    }

    @Override
    public synchronized List<Group> getGroupsFor(String username) {
        String name = normalize(username);
        List<Group> result = new ArrayList<>();

        for (Group group : groups.values()) {
            if (group.members().contains(name)) {
                result.add(group);
            }
        }

        result.sort((a, b) ->
                Long.compare(a.groupId(), b.groupId()));

        return result;
    }
}