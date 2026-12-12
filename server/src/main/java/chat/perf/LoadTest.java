package chat.perf;

import chat.ProtocolType;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * Performance tests for the report (Student 4).
 *
 * The chat server must already be running. This program creates simulated users (sender and
 * receiver pairs) in the same process, so the "delivered" time is measured on the same clock as the
 * "sent" time: no clock differences between devices.
 *
 * <h2>What it measures, for Protocol A (JSON) and Protocol B (binary)</h2>
 * <ol>
 *   <li><b>Latency:</b> send -> ack (server stored it) and send -> delivered to the receiver.
 *       One message at a time, so nothing waits in a queue.</li>
 *   <li><b>Throughput:</b> many messages sent as fast as possible; messages acked per second.</li>
 *   <li><b>Message size:</b> average bytes of a sent and of a delivered chat frame.</li>
 *   <li><b>Scalability:</b> latency and throughput with 1, 5, 10, 20 pairs chatting at the same time.</li>
 * </ol>
 * Run it once against the server with the database and once with -Dstore=memory to compare
 * "with vs without database" (the extra-feature comparison). Results are printed and also
 * appended to docs/perf-results.csv.
 *
 * <h2>How to run (server running in another terminal)</h2>
 * <pre>
 * mvn compile exec:java "-Ddb=perf.db"                    (terminal 1: server with a test database)
 * mvn compile exec:java@perf "-Dexec.args=label=sqlite"    (terminal 2: the tests)
 * </pre>
 * Use a separate database (perf.db) so the test users never appear in the real app.
 * Options (all optional): label=name host=localhost port=3001 protocol=both|json|binary
 * messages=200 burst=1000 scale=1,5,10,20 out=docs/perf-results.csv
 */
public class LoadTest {

    private static final String PASSWORD = "perftest1";
    private static final int WARMUP_MESSAGES = 30;
    private static final long TIMEOUT_SECONDS = 15;

    private final String host;
    private final int port;
    private final String runId = randomLetters(5);
    private int userCounter = 0;

    LoadTest(String host, int port) {
        this.host = host;
        this.port = port;
    }

    public static void main(String[] args) throws Exception {
        Map<String, String> options = parseArgs(args);
        String label = options.getOrDefault("label", "run");
        String host = options.getOrDefault("host", "localhost");
        int port = Integer.parseInt(options.getOrDefault("port", "3001"));
        int messages = Integer.parseInt(options.getOrDefault("messages", "200"));
        int burst = Integer.parseInt(options.getOrDefault("burst", "1000"));
        String protocolOption = options.getOrDefault("protocol", "both");
        Path out = Path.of(options.getOrDefault("out", "docs/perf-results.csv"));
        List<Integer> scale = new ArrayList<>();
        for (String n : options.getOrDefault("scale", "1,5,10,20").split(",")) scale.add(Integer.parseInt(n.trim()));

        List<ProtocolType> protocols = switch (protocolOption.toLowerCase()) {
            case "json", "a" -> List.of(ProtocolType.JSON);
            case "binary", "b" -> List.of(ProtocolType.BINARY);
            default -> List.of(ProtocolType.JSON, ProtocolType.BINARY);
        };

        System.out.printf("%nPerformance test \"%s\" against ws://%s:%d%n", label, host, port);
        System.out.printf("latency: %d messages one by one | throughput: %d messages at once | scalability: %s pairs%n%n",
                messages, burst, scale);

        LoadTest test = new LoadTest(host, port);
        List<String[]> rows = new ArrayList<>();
        for (ProtocolType protocol : protocols) {
            rows.addAll(test.runAll(label, protocol, messages, burst, scale));
        }

        printTable(rows);
        appendCsv(out, rows);
        System.out.println("\nResults appended to " + out.toAbsolutePath());
        System.exit(0);
    }

    /** All measurements for one protocol. Returns table rows. */
    private List<String[]> runAll(String label, ProtocolType protocol, int messages, int burst,
                                  List<Integer> scale) throws Exception {
        List<String[]> rows = new ArrayList<>();
        System.out.println("Testing " + protocol + "...");

        // ---- 1 + 3. latency and message size (one pair, one message at a time) ----
        TestClient[] pair = newPair(protocol);
        sequential(pair, WARMUP_MESSAGES); // warm-up: lets Java optimise the code first
        long bytesBefore = pair[0].chatBytesSent.sum();
        long framesBefore = pair[0].chatFramesSent.sum();
        long bytesInBefore = pair[1].chatBytesReceived.sum();
        long framesInBefore = pair[1].chatFramesReceived.sum();
        List<Double>[] latencies = sequential(pair, messages);
        double avgSent = (double) (pair[0].chatBytesSent.sum() - bytesBefore) / (pair[0].chatFramesSent.sum() - framesBefore);
        double avgDelivered = (double) (pair[1].chatBytesReceived.sum() - bytesInBefore)
                / (pair[1].chatFramesReceived.sum() - framesInBefore);

        rows.add(row(label, protocol, "latency send->ack (ms)", stats(latencies[0])));
        rows.add(row(label, protocol, "latency send->delivered (ms)", stats(latencies[1])));
        rows.add(new String[]{label, protocol.name(), "chat frame size sent (bytes)", fmt(avgSent), "", "", "", "", ""});
        rows.add(new String[]{label, protocol.name(), "chat frame size delivered (bytes)", fmt(avgDelivered), "", "", "", "", ""});

        // ---- 2. throughput (one pair, burst) ----
        double perSecond = burst(pair, burst);
        rows.add(new String[]{label, protocol.name(), "throughput (msg/s, 1 pair)", fmt(perSecond), "", "", "", "", ""});
        close(pair);

        // ---- 4. scalability ----
        for (int pairs : scale) {
            double[] result = concurrent(protocol, pairs, Math.max(20, messages / 4));
            rows.add(new String[]{label, protocol.name(), "scalability: " + pairs + " pairs, avg send->ack (ms)",
                    fmt(result[0]), "", "", "", "", ""});
            rows.add(new String[]{label, protocol.name(), "scalability: " + pairs + " pairs, total msg/s",
                    fmt(result[1]), "", "", "", "", ""});
        }
        return rows;
    }

    // ------------------------------------------------------------------------------ the tests

    /** Sends one message at a time and waits for both the ack and the delivery before the next. */
    @SuppressWarnings("unchecked")
    private List<Double>[] sequential(TestClient[] pair, int count) throws Exception {
        TestClient sender = pair[0], receiver = pair[1];
        List<Double> ack = new ArrayList<>(), delivered = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            String id = newMessageId(sender);
            CompletableFuture<Long> ackTime = sender.expectAck(id);
            CompletableFuture<Long> deliveryTime = receiver.expectChat(id);
            long sent = sender.sendChat(id, receiver.username, "Performance test message #" + i);
            ack.add(ms(ackTime.get(TIMEOUT_SECONDS, TimeUnit.SECONDS) - sent));
            delivered.add(ms(deliveryTime.get(TIMEOUT_SECONDS, TimeUnit.SECONDS) - sent));
        }
        return new List[]{ack, delivered};
    }

    /** Sends many messages without waiting, then waits for all acks. Returns messages per second. */
    private double burst(TestClient[] pair, int count) throws Exception {
        TestClient sender = pair[0], receiver = pair[1];
        List<CompletableFuture<Long>> acks = new ArrayList<>();
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            String id = newMessageId(sender);
            ids.add(id);
            acks.add(sender.expectAck(id));
            receiver.expectChat(id);
        }
        long start = System.nanoTime();
        for (int i = 0; i < count; i++) sender.sendChat(ids.get(i), receiver.username, "Burst message #" + i);
        long last = 0;
        for (CompletableFuture<Long> ack : acks) last = Math.max(last, ack.get(TIMEOUT_SECONDS * 4, TimeUnit.SECONDS));
        return count / ((last - start) / 1e9);
    }

    /** Several pairs chat at the same time. Returns {average send->ack ms, total messages per second}. */
    private double[] concurrent(ProtocolType protocol, int pairs, int messagesPerPair) throws Exception {
        List<TestClient[]> all = new ArrayList<>();
        for (int i = 0; i < pairs; i++) all.add(newPair(protocol));

        ExecutorService threads = Executors.newFixedThreadPool(pairs);
        List<Future<List<Double>[]>> results = new ArrayList<>();
        long start = System.nanoTime();
        for (TestClient[] pair : all) results.add(threads.submit(() -> sequential(pair, messagesPerPair)));
        List<Double> ackLatencies = new ArrayList<>();
        for (Future<List<Double>[]> result : results) ackLatencies.addAll(result.get()[0]);
        double seconds = (System.nanoTime() - start) / 1e9;
        threads.shutdown();
        for (TestClient[] pair : all) close(pair);

        double average = ackLatencies.stream().mapToDouble(Double::doubleValue).average().orElse(0);
        return new double[]{average, ackLatencies.size() / seconds};
    }

    // ------------------------------------------------------------------------------ helpers

    /** A sender and a receiver, both registered, both using the given protocol. */
    private TestClient[] newPair(ProtocolType protocol) throws Exception {
        TestClient sender = new TestClient(host, port, protocol, newUsername("s"));
        TestClient receiver = new TestClient(host, port, protocol, newUsername("r"));
        sender.connectAndRegister(PASSWORD);
        receiver.connectAndRegister(PASSWORD);
        return new TestClient[]{sender, receiver};
    }

    /** e.g. perf_k3x9a_s12: unique per run, valid username (3-20 letters, digits or _). */
    private synchronized String newUsername(String role) {
        return "perf_" + runId + "_" + role + (userCounter++);
    }

    /** Same format as the real app: username-timestamp-random. */
    private static String newMessageId(TestClient sender) {
        return sender.username + "-" + System.currentTimeMillis() + "-" + randomLetters(6);
    }

    private static void close(TestClient[] pair) throws InterruptedException {
        for (TestClient client : pair) client.closeBlocking();
    }

    private static double ms(long nanos) {
        return nanos / 1e6;
    }

    /** {average, median, 95th percentile, min, max} */
    private static double[] stats(List<Double> values) {
        List<Double> sorted = new ArrayList<>(values);
        Collections.sort(sorted);
        double average = sorted.stream().mapToDouble(Double::doubleValue).average().orElse(0);
        return new double[]{average, percentile(sorted, 50), percentile(sorted, 95), sorted.get(0), sorted.get(sorted.size() - 1)};
    }

    private static double percentile(List<Double> sorted, int p) {
        int index = (int) Math.ceil(p / 100.0 * sorted.size()) - 1;
        return sorted.get(Math.max(0, Math.min(index, sorted.size() - 1)));
    }

    private static String[] row(String label, ProtocolType protocol, String metric, double[] s) {
        return new String[]{label, protocol.name(), metric, fmt(s[0]), fmt(s[1]), fmt(s[2]), fmt(s[3]), fmt(s[4]), ""};
    }

    private static String fmt(double value) {
        return String.format(Locale.ROOT, "%.2f", value);
    }

    private static final Random RANDOM = new Random();

    private static String randomLetters(int length) {
        String letters = "abcdefghijklmnopqrstuvwxyz0123456789";
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < length; i++) text.append(letters.charAt(RANDOM.nextInt(letters.length())));
        return text.toString();
    }

    private static Map<String, String> parseArgs(String[] args) {
        Map<String, String> options = new HashMap<>();
        for (String arg : args) {
            for (String part : arg.trim().split("\\s+")) {
                int eq = part.indexOf('=');
                if (eq > 0) options.put(part.substring(0, eq).toLowerCase(), part.substring(eq + 1));
            }
        }
        return options;
    }

    // ------------------------------------------------------------------------------ output

    private static final String[] HEADER = {"label", "protocol", "metric", "average", "median", "p95", "min", "max", ""};

    private static void printTable(List<String[]> rows) {
        System.out.println();
        String format = "%-8s %-7s %-44s %9s %9s %9s %9s %9s%n";
        System.out.printf(format, (Object[]) java.util.Arrays.copyOf(HEADER, 8));
        System.out.println("-".repeat(112));
        for (String[] row : rows) System.out.printf(format, (Object[]) java.util.Arrays.copyOf(row, 8));
    }

    private static void appendCsv(Path file, List<String[]> rows) throws IOException {
        if (file.getParent() != null) Files.createDirectories(file.getParent());
        boolean isNew = !Files.exists(file);
        StringBuilder csv = new StringBuilder();
        String time = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"));
        if (isNew) csv.append("time,label,protocol,metric,average,median,p95,min,max\n");
        for (String[] row : rows) {
            csv.append(time);
            for (int i = 0; i < 8; i++) csv.append(',').append(row[i].contains(",") ? "\"" + row[i] + "\"" : row[i]);
            csv.append('\n');
        }
        Files.writeString(file, csv, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    }
}
