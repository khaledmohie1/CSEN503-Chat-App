package chat.protocol;

import chat.ProtocolType;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.nio.charset.StandardCharsets;

/**
 * Protocol A: every message is one JSON object, written as UTF-8 text.
 * Example: {"type":"chat","id":"khaled-1732370000000-a8f3k2","to":"omar","text":"hi"}
 */
public class JsonProtocol implements Protocol {

    @Override
    public ProtocolType getProtocolType() {
        return ProtocolType.JSON;
    }

    @Override
    public byte[] encode(JsonObject message) {
        return message.toString().getBytes(StandardCharsets.UTF_8);
    }

    @Override
    public JsonObject decode(byte[] data) {
        // Throws JsonSyntaxException if the text is not valid JSON.
        JsonElement parsed = JsonParser.parseString(new String(data, StandardCharsets.UTF_8));
        if (!parsed.isJsonObject()) {
            throw new IllegalArgumentException("Message must be a JSON object with a \"type\" field");
        }
        return parsed.getAsJsonObject();
    }
}
