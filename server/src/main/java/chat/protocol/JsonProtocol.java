package chat.protocol;

import chat.AppRequest;
import chat.AppResponse;
import chat.ChatMessage;
import chat.ProtocolType;

import com.google.gson.Gson;
import java.nio.charset.StandardCharsets;

public class JsonProtocol implements Protocol {

    private final Gson gson = new Gson();

    @Override
    public ProtocolType getProtocolType() {
        return ProtocolType.JSON;
    }

    @Override
    public byte[] encodeRequest(AppRequest request) {
        return gson.toJson(request).getBytes(StandardCharsets.UTF_8);
    }

    @Override
    public AppRequest decodeRequest(byte[] data) {
        String json = new String(data, StandardCharsets.UTF_8);
        return gson.fromJson(json, AppRequest.class);
    }

    @Override
    public byte[] encodeResponse(AppResponse response) {
        return gson.toJson(response).getBytes(StandardCharsets.UTF_8);
    }

    @Override
    public AppResponse decodeResponse(byte[] data) {
        String json = new String(data, StandardCharsets.UTF_8);
        return gson.fromJson(json, AppResponse.class);
    }

    @Override
    public byte[] encodeChatMessage(ChatMessage message) {
        return gson.toJson(message).getBytes(StandardCharsets.UTF_8);
    }

    @Override
    public ChatMessage decodeChatMessage(byte[] data) {
        String json = new String(data, StandardCharsets.UTF_8);
        return gson.fromJson(json, ChatMessage.class);
    }
}