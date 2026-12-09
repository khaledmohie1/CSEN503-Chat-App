package chat;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;

/**
 * Opens the SQLite database file and creates the tables if they do not exist yet.
 * Kept separate from {@link SqliteStore} so the schema lives in one obvious place.
 *
 * Tables:
 * <ul>
 *   <li>users: username (case-insensitive, unique) and the bcrypt hash of the password</li>
 *   <li>messages: one row per message. seq is the server's counter (AUTOINCREMENT, never reused),
 *       id is the client's message id and is UNIQUE, which is what stops duplicates</li>
 *   <li>chat_groups and group_members: group chats and who belongs to them</li>
 * </ul>
 * Column names sender/recipient are used instead of from/to because those are SQL keywords.
 */
final class Database {

    private Database() {
    }

    private static final List<String> SCHEMA = List.of(
            """
            CREATE TABLE IF NOT EXISTS users (
              username      TEXT PRIMARY KEY COLLATE NOCASE,
              password_hash TEXT NOT NULL,
              created_at    INTEGER NOT NULL
            )""",
            """
            CREATE TABLE IF NOT EXISTS chat_groups (
              group_id   INTEGER PRIMARY KEY AUTOINCREMENT,
              create_id  TEXT NOT NULL UNIQUE,
              name       TEXT NOT NULL,
              creator    TEXT NOT NULL REFERENCES users(username),
              created_at INTEGER NOT NULL
            )""",
            """
            CREATE TABLE IF NOT EXISTS group_members (
              group_id INTEGER NOT NULL REFERENCES chat_groups(group_id),
              username TEXT NOT NULL REFERENCES users(username),
              PRIMARY KEY (group_id, username)
            )""",
            """
            CREATE TABLE IF NOT EXISTS messages (
              seq         INTEGER PRIMARY KEY AUTOINCREMENT,
              id          TEXT NOT NULL UNIQUE,
              type        TEXT NOT NULL,
              sender      TEXT NOT NULL REFERENCES users(username),
              recipient   TEXT REFERENCES users(username),
              group_id    INTEGER REFERENCES chat_groups(group_id),
              text        TEXT NOT NULL,
              sent_at     INTEGER,
              server_time INTEGER NOT NULL
            )""",
            "CREATE INDEX IF NOT EXISTS idx_messages_recipient ON messages(recipient, seq)",
            "CREATE INDEX IF NOT EXISTS idx_messages_sender ON messages(sender, seq)",
            "CREATE INDEX IF NOT EXISTS idx_messages_group ON messages(group_id, seq)",
            "CREATE INDEX IF NOT EXISTS idx_members_user ON group_members(username)");

    /** Opens (and creates, if needed) the database file and makes sure the tables exist. */
    static Connection open(String file) throws SQLException {
        Connection connection = DriverManager.getConnection("jdbc:sqlite:" + file);
        try (Statement statement = connection.createStatement()) {
            // WAL: writes go to a log file first, which is faster and survives a crash of the program.
            statement.execute("PRAGMA journal_mode = WAL");
            // With WAL, NORMAL still survives a program crash; only a power cut could lose the last commit.
            statement.execute("PRAGMA synchronous = NORMAL");
            // SQLite does not enforce foreign keys unless asked to (for every connection).
            statement.execute("PRAGMA foreign_keys = ON");
            statement.execute("PRAGMA busy_timeout = 5000");
            for (String ddl : SCHEMA) statement.execute(ddl);
        } catch (SQLException e) {
            connection.close();
            throw e;
        }
        return connection;
    }
}
