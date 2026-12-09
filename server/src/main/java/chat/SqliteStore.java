package chat;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Permanent storage in an SQLite file (Student 3). Implements {@link Store}, so the rest of the
 * server did not have to change when it replaced {@link MemoryStore}.
 *
 * <ul>
 *   <li><b>Accounts:</b> passwords are hashed with bcrypt ({@link PasswordHasher}), never stored.</li>
 *   <li><b>No duplicates:</b> messages.id is UNIQUE. Saving an id that already exists inserts
 *       nothing and returns the original row.</li>
 *   <li><b>Ordering:</b> messages.seq is AUTOINCREMENT, so the database itself hands out
 *       increasing, never-reused numbers.</li>
 *   <li><b>Offline sync:</b> {@link #getMessagesFor} returns everything a user missed after
 *       a given seq; with seq 0 (a new device) it returns the full history.</li>
 *   <li><b>Threads:</b> one shared connection, and every method is synchronized, so only one thread
 *       talks to the database at a time. The slow bcrypt work is done outside the lock.</li>
 * </ul>
 * All SQL uses PreparedStatement with ? parameters (never string concatenation), which prevents
 * SQL injection.
 */
public class SqliteStore implements Store {

    private static final String MESSAGE_COLUMNS =
            "seq, id, type, sender, recipient, group_id, text, sent_at, server_time";

    private final Connection db;

    /** Opens the database file, creating it and its tables on first use. */
    public SqliteStore(String file) throws SQLException {
        this.db = Database.open(file);
    }

    private static String normalize(String username) {
        return username.toLowerCase(Locale.ROOT);
    }

    // ---------------------------------------------------------------- users

    @Override
    public boolean createUser(String username, String password) {
        String name = normalize(username);
        if (userExists(name)) return false;            // cheap check first: skip hashing if taken
        String hash = PasswordHasher.hash(password);   // slow (bcrypt): done outside the lock
        return insertUser(name, hash);
    }

    private synchronized boolean insertUser(String name, String hash) {
        String sql = "INSERT INTO users(username, password_hash, created_at) VALUES (?, ?, ?) "
                + "ON CONFLICT(username) DO NOTHING";
        try (PreparedStatement ps = db.prepareStatement(sql)) {
            ps.setString(1, name);
            ps.setString(2, hash);
            ps.setLong(3, System.currentTimeMillis());
            return ps.executeUpdate() == 1;            // 0 rows: someone registered it just before us
        } catch (SQLException e) {
            throw new IllegalStateException("Could not create user", e);
        }
    }

    @Override
    public boolean checkPassword(String username, String password) {
        String hash = findPasswordHash(normalize(username));
        return hash != null && PasswordHasher.matches(password, hash); // slow part outside the lock
    }

    private synchronized String findPasswordHash(String name) {
        try (PreparedStatement ps = db.prepareStatement("SELECT password_hash FROM users WHERE username = ?")) {
            ps.setString(1, name);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Could not read user", e);
        }
    }

    @Override
    public synchronized boolean userExists(String username) {
        try (PreparedStatement ps = db.prepareStatement("SELECT 1 FROM users WHERE username = ?")) {
            ps.setString(1, normalize(username));
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Could not read user", e);
        }
    }

    @Override
    public synchronized List<String> listUsernames() {
        List<String> names = new ArrayList<>();
        try (Statement st = db.createStatement();
             ResultSet rs = st.executeQuery("SELECT username FROM users ORDER BY username")) {
            while (rs.next()) names.add(rs.getString(1));
        } catch (SQLException e) {
            throw new IllegalStateException("Could not list users", e);
        }
        return names;
    }

    // ------------------------------------------------------------- messages

    @Override
    public synchronized SaveResult saveMessage(String type, String id, String from, String to,
                                               String text, Long sentAt) {
        return insertMessage(type, id, normalize(from), normalize(to), null, text, sentAt);
    }

    @Override
    public synchronized SaveResult saveGroupMessage(String id, String from, long groupId,
                                                    String text, Long sentAt) {
        return insertMessage("group_chat", id, normalize(from), null, groupId, text, sentAt);
    }

    /**
     * Duplicate check by id first: a message that is already stored is returned as it was (same seq
     * and serverTime) without writing anything, so retries cost no write and use up no seq number.
     * Otherwise the row is inserted. ON CONFLICT(id) DO NOTHING is only a safety net: all methods
     * are synchronized, so nothing can insert the same id between the check and the insert.
     */
    private SaveResult insertMessage(String type, String id, String from, String to, Long groupId,
                                     String text, Long sentAt) {
        String sql = "INSERT INTO messages(id, type, sender, recipient, group_id, text, sent_at, server_time) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?) ON CONFLICT(id) DO NOTHING";
        try {
            ChatMessage existing = findMessageById(id);
            if (existing != null) return new SaveResult(false, existing);
        } catch (SQLException e) {
            throw new IllegalStateException("Could not check for a duplicate message", e);
        }
        try (PreparedStatement ps = db.prepareStatement(sql)) {
            ps.setString(1, id);
            ps.setString(2, type);
            ps.setString(3, from);
            setNullableString(ps, 4, to);
            setNullableLong(ps, 5, groupId);
            ps.setString(6, text);
            setNullableLong(ps, 7, sentAt);
            ps.setLong(8, System.currentTimeMillis());
            ps.executeUpdate();
            return new SaveResult(true, findMessageById(id));
        } catch (SQLException e) {
            throw new IllegalStateException("Could not save message", e);
        }
    }

    /** @return the stored message with this id, or null if there is none. */
    private ChatMessage findMessageById(String id) throws SQLException {
        try (PreparedStatement ps = db.prepareStatement(
                "SELECT " + MESSAGE_COLUMNS + " FROM messages WHERE id = ?")) {
            ps.setString(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? mapMessage(rs) : null;
            }
        }
    }

    @Override
    public synchronized List<ChatMessage> getMessagesFor(String username, long afterSeq) {
        String name = normalize(username);
        String sql = "SELECT " + MESSAGE_COLUMNS + " FROM messages WHERE seq > ? AND ("
                + "sender = ? OR recipient = ? "
                + "OR group_id IN (SELECT group_id FROM group_members WHERE username = ?)) "
                + "ORDER BY seq";
        List<ChatMessage> result = new ArrayList<>();
        try (PreparedStatement ps = db.prepareStatement(sql)) {
            ps.setLong(1, afterSeq);
            ps.setString(2, name);
            ps.setString(3, name);
            ps.setString(4, name);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) result.add(mapMessage(rs));
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Could not read messages", e);
        }
        return result;
    }

    /** Turns the current row into a ChatMessage; NULL columns become null fields. */
    private static ChatMessage mapMessage(ResultSet rs) throws SQLException {
        long groupIdValue = rs.getLong("group_id");
        Long groupId = rs.wasNull() ? null : groupIdValue;
        long sentAtValue = rs.getLong("sent_at");
        Long sentAt = rs.wasNull() ? null : sentAtValue;
        return new ChatMessage(
                rs.getString("type"),
                rs.getString("id"),
                rs.getString("sender"),
                rs.getString("recipient"),   // null for group messages
                groupId,
                rs.getString("text"),
                sentAt,
                rs.getLong("seq"),
                rs.getLong("server_time"));
    }

    // --------------------------------------------------------------- groups

    @Override
    public synchronized GroupResult createGroup(String createId, String creator, String name,
                                                List<String> members) {
        Long existingId = findGroupIdByCreateId(createId);
        if (existingId != null) return new GroupResult(false, getGroup(existingId));

        // Creator first, then the others in the order given; the set removes duplicates.
        Set<String> all = new LinkedHashSet<>();
        all.add(normalize(creator));
        for (String member : members) all.add(normalize(member));
        for (String member : all) {
            if (!userExists(member)) throw new IllegalArgumentException("Unknown user: " + member);
        }

        try {
            db.setAutoCommit(false); // group row + member rows are saved together or not at all
            try {
                long groupId;
                try (PreparedStatement ps = db.prepareStatement(
                        "INSERT INTO chat_groups(create_id, name, creator, created_at) VALUES (?, ?, ?, ?)",
                        Statement.RETURN_GENERATED_KEYS)) {
                    ps.setString(1, createId);
                    ps.setString(2, name);
                    ps.setString(3, normalize(creator));
                    ps.setLong(4, System.currentTimeMillis());
                    ps.executeUpdate();
                    try (ResultSet keys = ps.getGeneratedKeys()) {
                        keys.next();
                        groupId = keys.getLong(1);
                    }
                }
                try (PreparedStatement ps = db.prepareStatement(
                        "INSERT INTO group_members(group_id, username) VALUES (?, ?)")) {
                    for (String member : all) {
                        ps.setLong(1, groupId);
                        ps.setString(2, member);
                        ps.addBatch();
                    }
                    ps.executeBatch();
                }
                db.commit();
                return new GroupResult(true, new Group(groupId, name, List.copyOf(all)));
            } catch (SQLException | RuntimeException e) {
                db.rollback();
                throw e;
            } finally {
                db.setAutoCommit(true);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Could not create group", e);
        }
    }

    private Long findGroupIdByCreateId(String createId) {
        try (PreparedStatement ps = db.prepareStatement("SELECT group_id FROM chat_groups WHERE create_id = ?")) {
            ps.setString(1, createId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : null;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Could not read group", e);
        }
    }

    @Override
    public synchronized Group getGroup(long groupId) {
        try (PreparedStatement ps = db.prepareStatement("SELECT name FROM chat_groups WHERE group_id = ?")) {
            ps.setLong(1, groupId);
            String name;
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return null;
                name = rs.getString(1);
            }
            // ORDER BY rowid = insertion order, so the creator comes first.
            List<String> members = new ArrayList<>();
            try (PreparedStatement ms = db.prepareStatement(
                    "SELECT username FROM group_members WHERE group_id = ? ORDER BY rowid")) {
                ms.setLong(1, groupId);
                try (ResultSet rs = ms.executeQuery()) {
                    while (rs.next()) members.add(rs.getString(1));
                }
            }
            return new Group(groupId, name, members);
        } catch (SQLException e) {
            throw new IllegalStateException("Could not read group", e);
        }
    }

    @Override
    public synchronized List<Group> getGroupsFor(String username) {
        List<Long> ids = new ArrayList<>();
        try (PreparedStatement ps = db.prepareStatement(
                "SELECT group_id FROM group_members WHERE username = ? ORDER BY group_id")) {
            ps.setString(1, normalize(username));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) ids.add(rs.getLong(1));
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Could not read groups", e);
        }
        List<Group> groups = new ArrayList<>();
        for (long id : ids) groups.add(getGroup(id));
        return groups;
    }

    // -------------------------------------------------------------- helpers

    private static void setNullableString(PreparedStatement ps, int index, String value) throws SQLException {
        if (value == null) ps.setNull(index, Types.VARCHAR);
        else ps.setString(index, value);
    }

    private static void setNullableLong(PreparedStatement ps, int index, Long value) throws SQLException {
        if (value == null) ps.setNull(index, Types.INTEGER);
        else ps.setLong(index, value);
    }

    /** Closes the database connection (called when the server shuts down). */
    @Override
    public synchronized void close() {
        try {
            db.close();
        } catch (SQLException e) {
            System.err.println("Could not close the database: " + e.getMessage());
        }
    }
}
