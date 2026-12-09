package chat;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests for {@link SqliteStore}, each one on a fresh temporary database file.
 * Run with: mvn test
 */
class SqliteStoreTest {

    @TempDir
    Path dir;

    private Path dbFile;
    private SqliteStore store;

    @BeforeEach
    void openStore() throws Exception {
        dbFile = dir.resolve("test.db");
        store = new SqliteStore(dbFile.toString());
        for (String name : List.of("khaled", "omar", "sara", "ali")) {
            assertTrue(store.createUser(name, "password1"));
        }
    }

    @AfterEach
    void closeStore() {
        store.close();
    }

    // ---------------------------------------------------------------- users

    @Test
    void usernamesAreUniqueAndCaseInsensitive() {
        assertFalse(store.createUser("KHALED", "otherpass"));
        assertTrue(store.userExists("Khaled"));
        assertFalse(store.userExists("nobody"));
        assertEquals(List.of("ali", "khaled", "omar", "sara"), store.listUsernames());
    }

    @Test
    void passwordsAreChecked() {
        assertTrue(store.checkPassword("khaled", "password1"));
        assertTrue(store.checkPassword("KHALED", "password1"));
        assertFalse(store.checkPassword("khaled", "wrongpass"));
        assertFalse(store.checkPassword("nobody", "password1"));
    }

    @Test
    void veryLongPasswordsWork() {
        String longPassword = "x".repeat(200);
        assertTrue(store.createUser("longpass", longPassword));
        assertTrue(store.checkPassword("longpass", longPassword));
        assertFalse(store.checkPassword("longpass", "y".repeat(200)));
    }

    @Test
    void passwordIsStoredAsBcryptHashNotPlainText() throws Exception {
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + dbFile);
             Statement st = c.createStatement();
             ResultSet rs = st.executeQuery("SELECT password_hash FROM users WHERE username = 'khaled'")) {
            assertTrue(rs.next());
            String stored = rs.getString(1);
            assertNotEquals("password1", stored);
            assertTrue(stored.startsWith("$2"), "expected a bcrypt hash but got: " + stored);
        }
    }

    @Test
    void samePasswordGivesDifferentHashes() throws Exception {
        // random salt: omar and sara both have "password1" but their hashes must differ
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + dbFile);
             Statement st = c.createStatement();
             ResultSet rs = st.executeQuery(
                     "SELECT COUNT(DISTINCT password_hash) FROM users WHERE username IN ('omar','sara')")) {
            assertTrue(rs.next());
            assertEquals(2, rs.getInt(1));
        }
    }

    // ------------------------------------------------------------- messages

    @Test
    void saveAssignsIncreasingSeq() {
        Store.SaveResult a = store.saveMessage("chat", "m1", "khaled", "omar", "hi", 100L);
        Store.SaveResult b = store.saveMessage("chat", "m2", "omar", "khaled", "hello", null);
        assertTrue(a.isNew());
        assertTrue(b.isNew());
        assertTrue(b.message().seq() > a.message().seq());
        assertEquals("khaled", a.message().from());
        assertEquals("omar", a.message().to());
        assertNull(a.message().groupId());
        assertEquals(100L, a.message().sentAt());
        assertNull(b.message().sentAt());
    }

    @Test
    void duplicateIdIsStoredOnlyOnceAndReturnsTheOriginal() {
        Store.SaveResult first = store.saveMessage("chat", "m1", "khaled", "omar", "hi", 100L);
        Store.SaveResult again = store.saveMessage("chat", "m1", "khaled", "omar", "hi", 100L);
        assertTrue(first.isNew());
        assertFalse(again.isNew());
        assertEquals(first.message(), again.message()); // same seq and serverTime
        assertEquals(1, store.getMessagesFor("omar", 0).size());
        // a rejected duplicate must not use up a seq number
        long next = store.saveMessage("chat", "m2", "khaled", "omar", "next", null).message().seq();
        assertEquals(first.message().seq() + 1, next);
    }

    @Test
    void historyContainsOnlyMyMessagesAfterLastSeq() {
        long s1 = store.saveMessage("chat", "m1", "khaled", "omar", "one", null).message().seq();
        store.saveMessage("chat", "m2", "omar", "khaled", "two", null);
        store.saveMessage("chat", "m3", "sara", "ali", "private between sara and ali", null);
        store.saveMessage("chat", "m4", "khaled", "omar", "four", null);

        List<ChatMessage> all = store.getMessagesFor("omar", 0);
        assertEquals(List.of("m1", "m2", "m4"), ids(all));                       // not m3, in order
        assertEquals(List.of("m2", "m4"), ids(store.getMessagesFor("omar", s1))); // only missed ones
        assertEquals(List.of("m3"), ids(store.getMessagesFor("ali", 0)));
        assertTrue(store.getMessagesFor("omar", 999).isEmpty());
    }

    @Test
    void dataSurvivesARestart() throws Exception {
        store.saveMessage("chat", "m1", "khaled", "omar", "still here", null);
        store.close();

        store = new SqliteStore(dbFile.toString()); // "restart": open the same file again
        assertTrue(store.checkPassword("khaled", "password1"));
        assertEquals(List.of("m1"), ids(store.getMessagesFor("omar", 0)));
        // seq keeps counting from where it stopped
        long next = store.saveMessage("chat", "m2", "omar", "khaled", "x", null).message().seq();
        assertTrue(next > store.getMessagesFor("omar", 0).get(0).seq());
    }

    @Test
    void concurrentSavesGetUniqueSeqNumbers() throws Exception {
        int threads = 4, perThread = 50;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<List<Long>>> futures = new ArrayList<>();
        for (int t = 0; t < threads; t++) {
            int thread = t;
            futures.add(pool.submit(() -> {
                start.await();
                List<Long> seqs = new ArrayList<>();
                for (int i = 0; i < perThread; i++) {
                    seqs.add(store.saveMessage("chat", "t" + thread + "-" + i, "khaled", "omar", "x", null)
                            .message().seq());
                }
                return seqs;
            }));
        }
        start.countDown();
        Set<Long> unique = new HashSet<>();
        for (Future<List<Long>> f : futures) unique.addAll(f.get());
        pool.shutdown();
        assertEquals(threads * perThread, unique.size());
        assertEquals(threads * perThread, store.getMessagesFor("omar", 0).size());
    }

    // --------------------------------------------------------------- groups

    @Test
    void groupIsCreatedWithCreatorFirstAndOnlyOnce() {
        Store.GroupResult first = store.createGroup("g-1", "khaled", "Team", List.of("omar", "sara", "OMAR"));
        assertTrue(first.isNew());
        assertEquals(List.of("khaled", "omar", "sara"), first.group().members());
        assertEquals("Team", first.group().name());

        Store.GroupResult again = store.createGroup("g-1", "khaled", "Team", List.of("omar", "sara"));
        assertFalse(again.isNew());
        assertEquals(first.group().groupId(), again.group().groupId());
        assertEquals(1, store.getGroupsFor("khaled").size());
    }

    @Test
    void groupWithUnknownMemberIsRejectedAndLeavesNothingBehind() {
        assertThrows(IllegalArgumentException.class,
                () -> store.createGroup("g-2", "khaled", "Bad", List.of("omar", "ghost")));
        assertTrue(store.getGroupsFor("khaled").isEmpty());
    }

    @Test
    void groupsAreListedPerUser() {
        Store.Group g = store.createGroup("g-1", "khaled", "Team", List.of("omar", "sara")).group();
        assertEquals(List.of(g), store.getGroupsFor("sara"));
        assertTrue(store.getGroupsFor("ali").isEmpty());
        assertEquals(g, store.getGroup(g.groupId()));
        assertNull(store.getGroup(9999));
    }

    @Test
    void groupMessagesReachMembersOnlyAndAreDeduplicated() {
        long groupId = store.createGroup("g-1", "khaled", "Team", List.of("omar", "sara")).group().groupId();

        Store.SaveResult first = store.saveGroupMessage("gm1", "khaled", groupId, "meeting at 5", 5L);
        Store.SaveResult again = store.saveGroupMessage("gm1", "khaled", groupId, "meeting at 5", 5L);
        assertTrue(first.isNew());
        assertFalse(again.isNew());
        assertEquals("group_chat", first.message().type());
        assertEquals(groupId, first.message().groupId());
        assertNull(first.message().to());

        assertEquals(List.of("gm1"), ids(store.getMessagesFor("omar", 0)));   // member: offline sync works
        assertEquals(List.of("gm1"), ids(store.getMessagesFor("khaled", 0))); // sender sees it too
        assertTrue(store.getMessagesFor("ali", 0).isEmpty());                 // not a member
    }

    private static List<String> ids(List<ChatMessage> messages) {
        List<String> ids = new ArrayList<>();
        for (ChatMessage m : messages) ids.add(m.id());
        return ids;
    }
}
