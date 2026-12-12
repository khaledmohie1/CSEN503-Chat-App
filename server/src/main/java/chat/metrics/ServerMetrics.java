package chat.metrics;

import chat.ProtocolType;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;

/**
 * Live server statistics for monitoring and for the performance report (Student 4).
 * Shown at http://laptop-ip:3000/stats.html (data from /api/stats).
 *
 * Counted separately per protocol, so Protocol A (JSON) and Protocol B (binary) can be compared:
 * average bytes per message is the main size comparison between the two.
 *
 * All counters are thread-safe (atomic), because several WebSocket threads update them at once.
 */
public class ServerMetrics {

    /** Messages per second are measured over the last 5 seconds. */
    private static final long RATE_WINDOW_NANOS = 5_000_000_000L;

    private final long startTime = System.nanoTime();
    private final AtomicInteger activeConnections = new AtomicInteger();
    private final LongAdder failedDeliveries = new LongAdder();
    private final Map<ProtocolType, ProtocolCounters> perProtocol = new EnumMap<>(ProtocolType.class);
    private final Deque<Long> recentSentMessages = new ArrayDeque<>();

    /** Counters for one protocol. */
    private static final class ProtocolCounters {
        final AtomicInteger connections = new AtomicInteger();
        final LongAdder messagesReceived = new LongAdder();
        final LongAdder messagesSent = new LongAdder();
        final LongAdder bytesReceived = new LongAdder();
        final LongAdder bytesSent = new LongAdder();
    }

    public ServerMetrics() {
        for (ProtocolType type : ProtocolType.values()) perProtocol.put(type, new ProtocolCounters());
    }

    // ---------------------------------------------------------------------------- connections

    public void connectionOpened(ProtocolType protocol) {
        activeConnections.incrementAndGet();
        perProtocol.get(protocol).connections.incrementAndGet();
    }

    public void connectionClosed(ProtocolType protocol) {
        activeConnections.updateAndGet(count -> Math.max(0, count - 1));
        if (protocol != null) perProtocol.get(protocol).connections.updateAndGet(count -> Math.max(0, count - 1));
    }

    // ------------------------------------------------------------------------------- messages

    public void recordMessageReceived(ProtocolType protocol, int bytes) {
        ProtocolCounters counters = perProtocol.get(protocol);
        counters.messagesReceived.increment();
        counters.bytesReceived.add(bytes);
    }

    public void recordMessageSent(ProtocolType protocol, int bytes) {
        ProtocolCounters counters = perProtocol.get(protocol);
        counters.messagesSent.increment();
        counters.bytesSent.add(bytes);
        synchronized (recentSentMessages) {
            long now = System.nanoTime();
            recentSentMessages.addLast(now);
            removeOldTimestamps(now);
        }
    }

    /** A message could not be sent because the connection had just closed. */
    public void recordFailedDelivery() {
        failedDeliveries.increment();
    }

    /** Messages sent per second, averaged over the last 5 seconds. */
    public double messagesPerSecond() {
        synchronized (recentSentMessages) {
            long now = System.nanoTime();
            removeOldTimestamps(now);
            double seconds = Math.min(RATE_WINDOW_NANOS, now - startTime) / 1e9;
            return seconds <= 0 ? 0 : recentSentMessages.size() / seconds;
        }
    }

    private void removeOldTimestamps(long now) {
        while (!recentSentMessages.isEmpty() && now - recentSentMessages.peekFirst() > RATE_WINDOW_NANOS) {
            recentSentMessages.removeFirst();
        }
    }

    // ------------------------------------------------------------------------------- snapshot

    /** All statistics at this moment, as a map that Gson turns into JSON for /api/stats. */
    public Map<String, Object> snapshot() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("uptimeSeconds", (System.nanoTime() - startTime) / 1_000_000_000L);
        result.put("activeConnections", activeConnections.get());
        result.put("messagesPerSecond", Math.round(messagesPerSecond() * 100) / 100.0);
        result.put("failedDeliveries", failedDeliveries.sum());

        Map<String, Object> protocols = new LinkedHashMap<>();
        for (Map.Entry<ProtocolType, ProtocolCounters> entry : perProtocol.entrySet()) {
            ProtocolCounters c = entry.getValue();
            long received = c.messagesReceived.sum();
            long sent = c.messagesSent.sum();
            long bytesIn = c.bytesReceived.sum();
            long bytesOut = c.bytesSent.sum();
            Map<String, Object> stats = new LinkedHashMap<>();
            stats.put("connections", c.connections.get());
            stats.put("messagesReceived", received);
            stats.put("messagesSent", sent);
            stats.put("bytesReceived", bytesIn);
            stats.put("bytesSent", bytesOut);
            stats.put("avgBytesPerMessage", received + sent == 0 ? 0 : Math.round((double) (bytesIn + bytesOut) / (received + sent)));
            protocols.put(entry.getKey().name(), stats);
        }
        result.put("protocols", protocols);
        return result;
    }
}
