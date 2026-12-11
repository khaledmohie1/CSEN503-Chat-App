
package chat;

import java.net.InetSocketAddress;

import chat.protocol.ProtocolManager;

public class Main {

    public static void main(String[] args) {

        final int PORT = 8080;

        try {
            // 1. Create storage.
            Store store = new SqliteStore("chat.db");

            // 2. Create connection manager.
            ConnectionManager connectionManager = new ConnectionManager();

            // 3. Create protocol manager (JSON and Binary).
            ProtocolManager protocolManager = new ProtocolManager();

            // 4. Create message service.
            MessageService messageService = new MessageService(
                    store,
                    connectionManager,
                    protocolManager
            );

            // 5. Create message handler.
            MessageHandler messageHandler = new MessageHandler(
                    connectionManager,
                    protocolManager,
                    messageService,
                    store
            );

            // 6. Create WebSocket server.
            ChatServer chatServer = new ChatServer(
                    new InetSocketAddress(PORT),
                    connectionManager,
                    protocolManager,
                    messageHandler
            );

            // 7. Start the server.
            chatServer.start();

            System.out.println("Chat application is running!");
            System.out.println("WebSocket port: " + PORT);

            // Close storage when the application shuts down.
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                try {
                    chatServer.stop();
                    store.close();
                    System.out.println("Chat server stopped.");
                } catch (Exception e) {
                    e.printStackTrace();
                }
            }));

        } catch (Exception e) {
            System.err.println("Could not start chat application.");
            e.printStackTrace();
        }
    }
}
