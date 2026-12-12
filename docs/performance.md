# Performance evaluation

Three tools:
- **`chat.perf.LoadTest`**: automatic tests run on the laptop (latency, throughput, message size, scalability)
  for Protocol A and B. Results are printed and appended to `docs/perf-results.csv`.
- **Dev console latency button**: real network latency measured from a phone over Wi-Fi.
- **`stats.html`**: live server statistics during the demo (`http://<laptop-ip>:3000/stats.html`).

---

## How to run

### 1. Protocol A vs Protocol B, and scalability (with the database)
Terminal 1: start the server with a **separate test database**, so the many `perf_...` test users
never appear in the real app (`chat.db`). `perf.db` is ignored by Git like every `.db` file:
```
mvn compile exec:java "-Ddb=perf.db"
```
Terminal 2: run the tests:
```
mvn compile exec:java@perf "-Dexec.args=label=sqlite"
```

### 2. With vs without the database (extra feature: persistent storage)
Stop the server (Ctrl + C), then start it **without** the database:
```
mvn compile exec:java "-Dstore=memory"
```
Run the tests again with another label:
```
mvn compile exec:java@perf "-Dexec.args=label=memory"
```
Compare the `sqlite` and `memory` rows in `docs/perf-results.csv`.

Options (all optional, inside `-Dexec.args=...`, separated by spaces):
`label=name`, `protocol=both|json|binary`, `messages=200`, `burst=1000`, `scale=1,5,10,20`, `host=localhost`.

### 3. Network latency from a phone (near vs far from the hotspot)
1. Laptop and phone on the hotspot, server running.
2. Laptop browser: `http://<laptop-ip>:3000/dev-console.html`, register user `rcv1`.
3. Phone: `http://<laptop-ip>:3000/dev-console.html`, register user `snd1`, type `rcv1` in "send to".
4. Press **Latency test (20 messages)** with the phone **next to** the hotspot, then again **far away**
   (another room). Add `?protocol=binary` to the address to measure Protocol B.

---

## What each measurement means

| Metric | How it is measured |
|---|---|
| latency send → ack | Time from sending a chat message until the server's ack arrives (server received and stored it). One message at a time. |
| latency send → delivered | Time from sending until the other user receives it. Both users run in the same program, so the same clock is used (no clock differences). |
| chat frame size | Average bytes of one chat message on the wire: what the sender sends, and what the receiver gets (bigger, because the server adds `from`, `seq`, `serverTime`). |
| throughput | Many messages sent at once; how many the server acks per second. |
| scalability | 1, 5, 10, 20 pairs chatting at the same time: average latency and total messages per second. |
| phone latency | Round trip phone → laptop → phone over the real Wi-Fi, measured on the phone's own clock. |

---

## Results

Measured on the team laptop (server and test program on the same laptop, so these numbers show the
server and protocol cost without Wi-Fi; the phone test below adds the real network).
Raw data: `docs/perf-results.csv`.

### 1. Protocol A (JSON) vs Protocol B (binary), with the database
| Metric | A: JSON | B: Binary | Difference |
|---|---|---|---|
| Chat frame size sent (bytes) | 139.5 | 110.5 | B is **21% smaller** |
| Chat frame size delivered (bytes) | 199.1 | 148.5 | B is **25% smaller** |
| Latency send → delivered, average (ms) | 0.81 | 0.52 | B is 36% faster |
| Throughput, 1 pair (msg/s) | 3,308 | 3,715 | B is 12% higher |
| Throughput without database (msg/s) | 15,285 | 28,231 | B is 85% higher |

- **Why B is smaller:** field names become 1 byte instead of text like `"serverTime"`, and numbers
  (`seq`, timestamps) take 8 bytes instead of up to 13 digits. The saving is bigger on delivered messages
  because the server adds `from`, `seq` and `serverTime`, which B stores more compactly.
- **Why B is faster:** less data to write, send and parse. The difference is largest without the database
  (85%), where encoding is a big part of the work; with the database, the disk write dominates, so the
  protocol matters less (12%).

### 2. With vs without the database (extra feature: persistent storage)
| Metric | SQLite | In memory | Difference |
|---|---|---|---|
| Latency send → ack, Protocol A (ms) | 0.78 | 0.44 | database adds ~0.34 ms |
| Latency send → ack, Protocol B (ms) | 0.53 | 0.32 | database adds ~0.21 ms |
| Throughput, Protocol A (msg/s) | 3,308 | 15,285 | memory is 4.6x faster |
| Throughput, Protocol B (msg/s) | 3,715 | 28,231 | memory is 7.6x faster |

- Every message is written to the SQLite file before the ack is sent, which costs a fraction of a
  millisecond. That is the price of what the database gives us: messages survive a server restart,
  offline users get missed messages at login, and history works on any device.
- Even with the database, the server handles over 3,000 messages per second, far more than a chat needs.

### 3. Scalability (several pairs chatting at the same time, with the database)
| Pairs chatting | A: avg latency (ms) | A: total msg/s | B: avg latency (ms) | B: total msg/s |
|---|---|---|---|---|
| 1 | 1.68 | 526 | 0.25 | 3,585 |
| 5 | 3.63 | 1,269 | 1.46 | 3,296 |
| 10 | 3.49 | 2,666 | 2.66 | 3,389 |
| 20 | 5.58 | 3,080 | 4.88 | 3,430 |

- Latency grows as more users send at once, because the server handles one message at a time
  (to keep the online list and the database consistent) and every message is a database write.
- Total throughput levels off at about 3,000–3,500 msg/s: the database write is the limit
  (without the database, 20 pairs reached 10,844 msg/s on A and 18,289 on B).
- Even with 20 pairs (40 users) sending continuously, latency stays under 6 ms.
- The first A row (1 pair) is slower because it ran first, before Java had optimised the code.

### 4. Network: phone near vs far from the hotspot (dev console latency button)
| Position | Protocol | Average latency (ms) | Max (ms) |
|---|---|---|---|
| Near | A | | |
| Far | A | | |
| Near | B | | |
| Far | B | | |

Note: the laptop's own numbers depend on its hardware; run all tests on the same laptop so they are comparable.
