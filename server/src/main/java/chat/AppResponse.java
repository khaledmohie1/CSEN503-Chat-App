package chat;

public record AppResponse(
        String type,
        String requestId,
        boolean success,
        String message,
        String username,
        Long lastSeq,
        Object data,
        ProtocolType protocolUsed
) {}