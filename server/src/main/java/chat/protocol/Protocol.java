package chat.protocol;

import chat.AppRequest;
import chat.AppResponse;
import chat.ChatMessage;
import chat.ProtocolType;

public interface Protocol {

    ProtocolType getProtocolType();

    byte[] encodeRequest(AppRequest request);

    AppRequest decodeRequest(byte[] data);

    byte[] encodeResponse(AppResponse response);

    AppResponse decodeResponse(byte[] data);

    byte[] encodeChatMessage(ChatMessage message);

    ChatMessage decodeChatMessage(byte[] data);
}