
package chat.metrics;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;
import org.java_websocket.WebSocket;


public class ServerMetrics {

    private static final long RATE_WINDOW_NANOS = 5_000_000_000L;

    // Current connections.
    private final AtomicInteger activeConnections = new AtomicInteger(0);

    // Active connections for each protocol.
    private final Map<ProtocolType, AtomicInteger> protocolConnections =
            new ConcurrentHashMap<>();

    // Message counters.
    private final LongAdder messagesReceived = new LongAdder();
    private final LongAdder messagesSent = new LongAdder();

    // Data volume counters.
    private final LongAdder bytesReceived = new LongAdder();
    private final LongAdder bytesSent = new LongAdder();

    // Failed delivery counter.
    private final LongAdder failedDeliveries = new LongAdder();

    // Timestamps of recent outgoing messages.
    private final Deque<Long> recentSentMessages = new ArrayDeque<>();

    private final long startTime = System.nanoTime();

    private final Map<WebSocket, ProtocolType> connectionProtocols = new ConcurrentHashMap<>();

    public ServerMetrics() {
        for (ProtocolType type : ProtocolType.values()) {
            protocolConnections.put(type, new AtomicInteger(0));
        }
    }

    // --------------------------------------------------
    // CONNECTION STATISTICS
    // --------------------------------------------------

    public void connectionOpened(ProtocolType protocol) {

        activeConnections.incrementAndGet();

        if (protocol != null) {
            protocolConnections.get(protocol).incrementAndGet();
        }
    }

    public void connectionClosed(ProtocolType protocol) {

        activeConnections.updateAndGet(
                count -> Math.max(0, count - 1)
        );

        if (protocol != null) {
            protocolConnections.get(protocol).updateAndGet(
                    count -> Math.max(0, count - 1)
            );
        }
    }

    // --------------------------------------------------
    // MESSAGE STATISTICS
    // --------------------------------------------------

    public void recordMessageReceived(int bytes) {

        messagesReceived.increment();

        if (bytes > 0) {
            bytesReceived.add(bytes);
        }
    }

    public void recordMessageSent(int bytes) {

        messagesSent.increment();

        if (bytes > 0) {
            bytesSent.add(bytes);
        }

        synchronized (recentSentMessages) {
            long now = System.nanoTime();

            recentSentMessages.addLast(now);

            removeOldTimestamps(now);
        }
    }

    public void recordFailedDelivery() {
        failedDeliveries.increment();
    }

    // --------------------------------------------------
    // TRANSMISSION RATE
    // --------------------------------------------------

    public double getMessagesPerSecond() {

        synchronized (recentSentMessages) {

            long now = System.nanoTime();

            removeOldTimestamps(now);

            double elapsedSeconds = Math.min(
                    RATE_WINDOW_NANOS / 1_000_000_000.0,
                    (now - startTime) / 1_000_000_000.0
            );

            if (elapsedSeconds <= 0) {
                return 0;
            }

            return recentSentMessages.size() / elapsedSeconds;
        }
    }

    private void removeOldTimestamps(long now) {

        while (!recentSentMessages.isEmpty()) {

            long oldest = recentSentMessages.peekFirst();

            if (now - oldest > RATE_WINDOW_NANOS) {
                recentSentMessages.removeFirst();
            } else {
                break;
            }
        }
    }

    // --------------------------------------------------
    // GET STATISTICS
    // --------------------------------------------------

    public int getActiveConnections() {
        return activeConnections.get();
    }

    public long getMessagesReceived() {
        return messagesReceived.sum();
    }

    public long getMessagesSent() {
        return messagesSent.sum();
    }

    public long getBytesReceived() {
        return bytesReceived.sum();
    }

    public long getBytesSent() {
        return bytesSent.sum();
    }

    public long getFailedDeliveries() {
        return failedDeliveries.sum();
    }

    public int getJsonConnections() {
        return protocolConnections.get(ProtocolType.JSON).get();
    }

    public int getBinaryConnections() {
        return protocolConnections.get(ProtocolType.BINARY).get();
    }

    // --------------------------------------------------
    // COMPLETE STATISTICS SNAPSHOT
    // --------------------------------------------------

    public record Snapshot(
            int activeConnections,
            long messagesReceived,
            long messagesSent,
            long bytesReceived,
            long bytesSent,
            long failedDeliveries,
            int jsonConnections,
            int binaryConnections,
            double messagesPerSecond
    ) {}

    public Snapshot getSnapshot() {

        return new Snapshot(
                getActiveConnections(),
                getMessagesReceived(),
                getMessagesSent(),
                getBytesReceived(),
                getBytesSent(),
                getFailedDeliveries(),
                getJsonConnections(),
                getBinaryConnections(),
                getMessagesPerSecond()
        );
    }
}
