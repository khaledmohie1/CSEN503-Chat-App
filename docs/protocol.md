# Message Protocol (Protocol A: JSON over WebSocket)

This document is the contract between the server and the clients.
Every member builds on it. **Changes go through Student 1** and must be updated here.

---

## 1. Basics

- **Server:** written in Java. The web page is served over HTTP on port **3000**
  (`http://<laptop-ip>:3000`), and the chat WebSocket runs on port **3001** (`ws://<laptop-ip>:3001`).
  Clients build the WebSocket address from the page's own address: `ws://${location.hostname}:3001`.
- **Encoding:** every message is one JSON object, sent as one WebSocket text frame.
- **Framing:** handled by WebSocket. One frame = one message, so no extra delimiters are needed.
- **Every message has a `type` field.** The other fields depend on the type.
- **Connection health:** the server sends WebSocket-level ping frames every 4 seconds.
  Browsers answer automatically. A client that has not answered for about 6 seconds is disconnected,
  so a cut-off phone leaves the online list within about 10 seconds.
  These pings are not JSON messages and need no client code.

---

## 2. IDs: how we prevent loss and duplication

Each chat message has two identifiers:

| Field | Created by | Purpose |
|---|---|---|
| `id` | Sender's client | Unique message id. Used to detect duplicates and match acks. |
| `seq` | Server | Increasing number given when the server stores the message. Used for ordering and for catching up on missed messages at login. |

**`id` format:** `<username>-<timestamp ms>-<random 6 chars>`, e.g. `khaled-1732370000000-a8f3k2`.

> Do not use `crypto.randomUUID()` in the client: browsers only allow it on HTTPS,
> and our phones load the page over plain HTTP.

### Rules
1. **Sender** keeps every sent chat message in a "pending" list until the server sends an `ack` for its `id`.
2. **No ack within 3 seconds while connected:** the sender resends the same message (same `id`). After 5 tries it is marked "failed" in the UI.
3. **While disconnected:** pending messages wait (no tries are counted). On reconnect, the sender resends everything still pending, and the try counter starts again.
4. **Server** checks the `id`.
   - **New `id`:** it stores the message with the next `seq`, sends the `ack`, and delivers it.
   - **Already stored:** it does **not** store or forward it again; it only re-sends the `ack` with the original `seq`.
5. **Receiver** ignores any message whose `id` it has already shown.
6. **Offline sync:** each client remembers the highest `seq` it has received (`lastSeq`) and sends it on login. The server replies with every message for that user with a higher `seq`.

---

## 3. Client → Server messages

### `register`
Create a new account. On success the user is also logged in.
```json
{ "type": "register", "username": "khaled", "password": "secret123" }
```

### `login`
```json
{ "type": "login", "username": "khaled", "password": "secret123", "lastSeq": 42 }
```
`lastSeq` is the highest `seq` this device has (0 on a new device). The server answers with `auth_ok` and then a `history` message.

### `chat` (one-to-one)
```json
{ "type": "chat", "id": "khaled-1732370000000-a8f3k2", "to": "omar", "text": "hi", "sentAt": 1732370000000 }
```

### `group_create`
```json
{ "type": "group_create", "id": "khaled-1732370004000-q7w2e9", "name": "Project team", "members": ["omar", "sara", "ali"] }
```
The creator is added automatically. The server gives the group its `groupId`.
If the same `id` arrives twice, the group is created only once.

### `group_chat`
```json
{ "type": "group_chat", "id": "khaled-1732370005000-p2m9x1", "groupId": 3, "text": "meeting at 5", "sentAt": 1732370005000 }
```

### `logout`
```json
{ "type": "logout" }
```

---

## 4. Server → Client messages

### `auth_ok`
```json
{ "type": "auth_ok", "username": "khaled",
  "users":  [ { "username": "omar", "online": true }, { "username": "sara", "online": false } ],
  "groups": [ { "groupId": 3, "name": "Project team", "members": ["khaled", "omar", "sara", "ali"] } ] }
```

### `auth_error`
```json
{ "type": "auth_error", "reason": "Wrong username or password" }
```

### `ack`
Confirms the server has stored the sender's message.
```json
{ "type": "ack", "id": "khaled-1732370000000-a8f3k2", "seq": 58, "serverTime": 1732370000120 }
```

### `chat`
Delivered to the recipient, and also to the sender's other devices.
```json
{ "type": "chat", "id": "khaled-1732370000000-a8f3k2", "seq": 58,
  "from": "khaled", "to": "omar", "text": "hi",
  "sentAt": 1732370000000, "serverTime": 1732370000120 }
```

### `group_chat`
Delivered to every member of the group.
```json
{ "type": "group_chat", "id": "khaled-1732370005000-p2m9x1", "seq": 59,
  "from": "khaled", "groupId": 3, "text": "meeting at 5",
  "sentAt": 1732370005000, "serverTime": 1732370005090 }
```

### `group_created`
Sent to every member when a group is created.
```json
{ "type": "group_created", "groupId": 3, "name": "Project team", "members": ["khaled", "omar", "sara", "ali"] }
```

### `history`
Missed messages, sent after `login`, ordered by `seq`.
```json
{ "type": "history", "messages": [ { "type": "chat", "id": "...", "seq": 43, "...": "..." } ] }
```

### `presence`
Sent to everyone when a user comes online or goes offline.
```json
{ "type": "presence", "username": "omar", "online": false }
```

### `error`
```json
{ "type": "error", "code": "INVALID_MESSAGE", "message": "Missing field: to", "refId": "khaled-1732370000000-a8f3k2" }
```
`refId` is included when the error is about a specific message.

| Code | Meaning |
|---|---|
| `INVALID_JSON` | The frame was not valid JSON |
| `INVALID_MESSAGE` | Unknown `type` or a missing/invalid field |
| `NOT_LOGGED_IN` | Message sent before `login`/`register` |
| `UNKNOWN_USER` | Recipient does not exist |
| `UNKNOWN_GROUP` | Group does not exist or sender is not a member |
| `USERNAME_TAKEN` | Registration with an existing username |

---

## 5. Validation rules

- **Username:** 3–20 characters, letters, digits and `_` only. Case-insensitive.
- **Password:** at least 6 characters. Stored hashed (bcrypt), never in plain text.
- **Text:** 1–2000 characters. The client must display it as text, never as HTML (prevents injected code).
- **Message size:** maximum 16 KB. Larger messages get an `error` reply.
- Any message except `register`/`login` sent before logging in gets `NOT_LOGGED_IN`.
- Invalid messages get an `error` reply. They never crash the server or affect other clients.

---

## 6. Example: Khaled sends "hi" to Omar

```
Khaled's phone                     Server                          Omar's phone
     | chat {id: k-1, to: omar} ---->|                                   |
     |                               | stores it, seq = 58               |
     |<---- ack {id: k-1, seq: 58} --|                                   |
     |                               |-- chat {id: k-1, seq: 58} ------->|
```

**If Omar is offline:** the message is stored. When Omar logs in with `lastSeq: 57`,
the server sends it inside `history`.

**If the ack is lost:** Khaled's phone resends `k-1` after 3 seconds. The server sees `k-1`
is already stored, so it only re-sends the ack. Omar never gets a duplicate.

---

## 7. Protocol B (compact binary, Student 4)

Protocol B carries **the same messages** as Protocol A (every type and field above), written in a compact
binary format instead of JSON text. It uses the same WebSocket server (port 3001).

### Choosing a protocol
- The client picks its protocol in the WebSocket address:
  `ws://<laptop-ip>:3001/?protocol=json` (Protocol A, the default) or `?protocol=binary` (Protocol B).
- Protocol A messages are **text frames**; Protocol B messages are **binary frames**.

### A and B users can chat with each other
- The server decodes each incoming frame with the sender's protocol, so both become the same message.
- It encodes each outgoing message with the **receiver's** protocol.
- Everyone is in the same online list. Acks, `id`/`seq`, duplicates, groups, presence and offline sync
  work exactly as in sections 2–6, whatever protocol each user chose.

### Binary format (all numbers big-endian)
```
frame  = 0x42 ('B')  version (1)  object
object = count (1 byte), then count x (key value)
key    = field code (1 byte, table below)  |  0 followed by a string (any other field name)
value  = tag (1 byte) + data:
           0 null     1 string (2-byte length + UTF-8)   2 integer (8 bytes)   3 decimal (8 bytes)
           4 true     5 false   6 list (2-byte count + values)   7 object
```

| Code | Field | Code | Field | Code | Field | Code | Field |
|---|---|---|---|---|---|---|---|
| 1 | `type` | 7 | `sentAt` | 13 | `name` | 19 | `code` |
| 2 | `id` | 8 | `serverTime` | 14 | `members` | 20 | `message` |
| 3 | `seq` | 9 | `groupId` | 15 | `users` | 21 | `refId` |
| 4 | `from` | 10 | `username` | 16 | `groups` | 22 | `reason` |
| 5 | `to` | 11 | `password` | 17 | `messages` | | |
| 6 | `text` | 12 | `lastSeq` | 18 | `online` | | |

**Why it is smaller:** field names become 1 byte, numbers are 8 raw bytes instead of up to 13 digits,
and there are no quotes, commas or braces. Example: a delivered `chat` message is 149 bytes in JSON and
96 bytes in Protocol B.

The codes are defined in `BinaryProtocol.java` (server) and `client/binary-protocol.js` (browser); both must
always match. A malformed binary frame gets an `INVALID_MESSAGE` error and never crashes the server.

### Live statistics
`http://<laptop-ip>:3000/stats.html` shows connections, messages per second and bytes, counted separately
for Protocol A and B (data from `GET /api/stats`).

---

## 8. Known limitations

- Traffic is not encrypted (plain `ws://` and `http://`), so passwords cross the hotspot in clear text.
  Acceptable on a private hotspot for this course. Would need HTTPS/WSS in production.
