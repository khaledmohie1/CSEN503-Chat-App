package chat;

import java.util.List;

public record AppRequest(
        String type,
        String id,
        String username,
        String password,
        String to,
        String text,
        Long sentAt,
        Long lastSeq,
        Long groupId,
        String name,
        List<String> members,
        ProtocolType protocolUsed
) {}