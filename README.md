# CSEN503 Real-Time Chat: Design Document

A real-time messaging system: one laptop runs a **Java server**; team members' phones are **clients** using a
mobile web page, all on the same local Wi-Fi (a phone hotspot). Features: one-to-one and group chat, accounts with
permanent storage, offline sync, two application-layer protocols that interoperate, and live server metrics.

| Member | Main responsibility |
|---|---|
| Student 1: Khaled Mohie | Network setup, message protocol, WebSocket server (acks, duplicates, heartbeat) |
| Student 2: Ahmed Zainhom | Web client UI, group chat |
| Student 3: Martin Joseph | SQLite storage, accounts with bcrypt, offline sync, unit tests |
| Student 4: Mohamed Salah | Protocol B (binary), live metrics, performance tests |

## 1. Network and Link Layer
- **One local network:** laptop and phones join the same Wi-Fi hotspot (802.11). We avoid campus Wi-Fi, which often
  blocks devices from reaching each other (client isolation).
- **Addressing:** the hotspot's DHCP gives each device a private IPv4 address (e.g. `172.20.10.x`). On start, the server
  lists the laptop's IPv4 addresses (`NetworkInterface`), so we know what to open on the phones.
- **Listening on all interfaces:** both servers bind to `0.0.0.0`, not `localhost`, so other devices can connect.
- **No hard-coded IP:** the page builds the server address from the address it was loaded from (`location.hostname`),
  so it keeps working when the laptop's IP changes.
- **Firewall:** Java must be allowed through the laptop's firewall (Windows or macOS); otherwise the phones'
  connections are silently dropped (the page never loads).

## 2. Transport Layer
- **Two TCP ports, one Java program:** port **3000** is an HTTP server (Java's built-in `HttpServer`) that serves the
  web page, the stats page and `/api/stats`; port **3001** is the **WebSocket** server (Java-WebSocket library).
- **Why WebSocket over TCP:** it keeps one connection open in both directions, so the server can push a message
  the moment it arrives (no polling). TCP gives reliable, in-order delivery; WebSocket adds message framing.
- **Many clients at once:** each phone has its own connection; the server tracks `username → set of connections`,
  so one user can be logged in on several devices.
- **Thread safety:** the library calls us from several threads; every message is handled inside one lock, so the
  online list and the database stay consistent.
- **Dead-connection detection (heartbeat):** the server pings each client every 4 s (browsers answer automatically).
  A client silent for about 6 s is disconnected and shown as offline (e.g. airplane mode), so the connection count
  drops within about 10 s.
- **Closed sockets:** a closing or failing connection is removed on its own; errors are logged, never thrown, so other
  clients are not affected. Bad input gets an `error` reply instead of crashing the server.
- **Reconnection:** the client reconnects automatically (after 2 s, when the network returns, or when the page is shown
  again) and logs in again, which also triggers offline sync.

## 3. Application Layer: Two Protocols
Both protocols carry **the same messages** (full specification in `docs/protocol.md`). Only the encoding differs.
Each connection chooses one at connect time: `ws://<ip>:3001/?protocol=json` (A, default) or `?protocol=binary` (B).

**Message format (both protocols)**

- Every message is one object with a `type`: client → server `register`, `login`, `chat`, `group_create`,
  `group_chat`, `logout`; server → client `auth_ok`, `auth_error`, `ack`, `chat`, `group_chat`, `group_created`,
  `history`, `presence`, `error`.
- **`id`** (made by the sender: `username-timestamp-random`) identifies a message; **`seq`** (given by the server when it
  stores the message) orders messages and drives offline sync.
- **No loss:** the sender keeps each message as *pending* until the server's `ack`; with no ack in 3 s it resends the
  same `id` (5 tries while connected); while disconnected, pending messages wait and are resent on reconnect.
- **No duplicates:** the server stores and delivers each `id` once; a repeated `id` only gets its original `ack` again.
  The receiver also ignores ids it has already shown.
- **Offline sync:** each device remembers its highest `seq` (`lastSeq`) and sends it at login; the server replies with
  `history` = every message for that user (one-to-one and group) with a higher `seq`. A new device sends 0 and gets
  the full history.
- **Validation:** username 3–20 letters/digits/`_`, password ≥ 6 characters, text 1–2000 characters, message ≤ 16 KB.
  Text is shown with `textContent`, never as HTML, so messages cannot inject code into the page.

**Protocol A: JSON (text frames).** Readable and easy to debug, e.g.
`{"type":"chat","id":"khaled-1732370000000-a8f3k2","to":"omar","text":"hi"}`.

**Protocol B: custom binary (binary frames).** Header `0x42` + version, then fields: each field name is a **1-byte
code** (22 known names, e.g. `type`=1, `text`=6), each value a 1-byte type tag (string with 2-byte length, 8-byte
integer, list, nested object, ...). Numbers take 8 raw bytes instead of up to 13 digits; there are no quotes or braces.
Implemented twice with identical codes: `BinaryProtocol.java` (server) and `binary-protocol.js` (browser).
Malformed frames get an `INVALID_MESSAGE` error.

**Protocol A fields:** `type`, `id` (sender's unique id), `seq` (server order number), `from`/`to`, `groupId`, `text`,
`sentAt`/`serverTime` (ms), `lastSeq` (sync point), `username`/`password`. Protocol B has the same fields.

**A and B users chat with each other:** the server decodes each frame by its type (text = A, binary = B) into the same
message, runs the same chat logic, and **encodes every outgoing message in the receiver's protocol**. Everyone is in
one online list, so acks, duplicates, groups, presence and sync work identically across protocols.

## 4. Additional Features
**How A and B differ**
- **Frames:** A = text (UTF-8 JSON); B = binary (`0x42` header). The messages and rules (ids, acks, resend, `seq`) are the same.
- **Size:** B uses 1-byte field codes and 8-byte numbers, so chat messages are 21-25% smaller.
- **Readability:** A can be read and typed by hand (easy to debug); B needs the decoder.
- **Speed:** B has less to write and parse (0.52 ms vs 0.81 ms average latency).

**Feature 1: user registration and permanent storage (SQLite)**

- Tables: `users`, `messages`, `chat_groups`, `group_members`. The database file survives server restarts.
- Passwords are hashed with **bcrypt** (cost 10, random salt): never stored in plain text.
- Duplicate protection inside the database: `messages.id` is UNIQUE; `seq` is AUTOINCREMENT (never reused).
- All queries use prepared statements (no SQL injection); WAL mode for faster, crash-safe writes.
- Storage sits behind a `Store` interface (`SqliteStore`, or `MemoryStore` with `-Dstore=memory`), so the server code
  does not depend on the database. **14 JUnit tests** cover accounts, duplicates, ordering, restarts, concurrency, groups.
- **Limits:** one connection, so writes happen one at a time (~3,000 msg/s); a power cut could lose the last few
  messages; no deleting or editing; a new device gets the full history at once.

**Feature 2: group chat**

- `group_create` (name + members): the server checks every member exists, adds the creator, assigns the `groupId`,
  and notifies all members with `group_created`. Group and members are saved in one transaction.
- The create request has its own `id`, so a resent request never creates a second group.
- `group_chat`: only members may send; the message is stored once and delivered to every member's online devices.
  Offline members receive it in `history` at their next login.
- **Limits:** members are fixed at creation (no add, leave or rename); no group admin; group names are not unique.

**Live metrics:** `http://<ip>:3000/stats.html` shows active connections, messages per second, failed deliveries,
and messages and bytes per protocol (A vs B), refreshed every second.

## 5. Performance Evaluation
Method: `chat.perf.LoadTest` runs simulated sender/receiver pairs against the running server on the laptop (same
clock for send and receive, so no clock-sync errors). Latency = one message at a time, after 30 warm-up messages.
Full results and explanations: `docs/performance.md`.

**Metric 1: latency and message size, Protocol A vs B (with database)**

| | A: JSON | B: Binary | |
|---|---|---|---|
| Chat message sent / delivered (bytes) | 139 / 199 | 110 / 148 | B **21–25% smaller** |
| Latency send → delivered, average (ms) | 0.81 | 0.52 | B 36% lower |
| Throughput, 1 pair (msg/s) | 3,308 | 3,715 | B 12% higher |

- B is smaller because field names are 1 byte and numbers are fixed 8-byte binary; the gain is bigger on delivered
  messages, which carry more numbers (`seq`, `serverTime`).

**Metric 2: additional feature, with vs without the database (Protocol A / B)**

| | SQLite | In memory |
|---|---|---|
| Latency send → ack (ms) | 0.78 / 0.53 | 0.44 / 0.32 |
| Throughput (msg/s) | 3,308 / 3,715 | 15,285 / 28,231 |

- Persistence costs about 0.2–0.3 ms per message (a disk write before the ack), in exchange for restart-safe history
  and offline sync. It still sustains over 3,000 msg/s, far above chat needs.

**Metric 3: scalability, pairs chatting at the same time (with database)**

| Pairs | 1 | 5 | 10 | 20 |
|---|---|---|---|---|
| A: avg latency (ms) / total msg/s | 1.68 / 526 | 3.63 / 1,269 | 3.49 / 2,666 | 5.58 / 3,080 |
| B: avg latency (ms) / total msg/s | 0.25 / 3,585 | 1.46 / 3,296 | 2.66 / 3,389 | 4.88 / 3,430 |

- Latency rises with load because messages are processed one at a time and each is a database write; total
  throughput levels off around 3,000–3,500 msg/s (the database write limit). With 40 users, latency stays under 6 ms.

## 6. How to Run
- **Needs:** JDK 17+, Maven, all devices on the same Wi-Fi/hotspot. Run every command from the project root.
- **Start:** `mvn compile exec:java` → open the printed `http://<laptop-ip>:3000` on each phone.
  Options: `-Dstore=memory` (no database), `-Ddb=file.db` (another database file).
- **Other pages:** `/stats.html` (live metrics), `/dev-console.html` (raw protocol tester; add `?protocol=binary`).
- **Tests:** `mvn test` (storage unit tests); `mvn exec:java@perf "-Dexec.args=label=name"` (performance, server running).
- **Code:** `server/src/main/java/chat/` (server; `protocol/`, `metrics/`, `perf/`), `client/` (web app),
  `docs/` (`protocol.md`, `performance.md`).

**Known limitations:** traffic is not encrypted (plain `ws://`/`http://`), acceptable on a private hotspot (production
would use WSS/HTTPS); performance numbers were measured on one laptop, so they exclude Wi-Fi delay.
