/* =====================================
   Protocol B: binary encoding (Student 4)

   The same messages as Protocol A (JSON), written in a compact binary format.
   Must match server/src/main/java/chat/protocol/BinaryProtocol.java exactly:
   the same field codes, the same value tags, big-endian numbers.

   frame  = 0x42 ('B')  version 1  object
   object = count (1 byte) then count x (key value)
   key    = field code (1 byte, from FIELDS) | 0 followed by a string
   value  = tag (1 byte): 0 null, 1 string (2-byte length + UTF-8), 2 int (8 bytes),
            3 double (8 bytes), 4 true, 5 false, 6 list (2-byte count + values), 7 object
===================================== */

(function (global) {

    const MAGIC = 0x42;
    const VERSION = 1;

    // Code = position + 1. Never reorder: the server uses the same list.
    const FIELDS = [
        "type", "id", "seq", "from", "to", "text", "sentAt", "serverTime", "groupId",
        "username", "password", "lastSeq", "name", "members", "users", "groups",
        "messages", "online", "code", "message", "refId", "reason"
    ];

    const TAG = { NULL: 0, STRING: 1, INT: 2, DOUBLE: 3, TRUE: 4, FALSE: 5, LIST: 6, OBJECT: 7 };

    const encoder = new TextEncoder();
    const decoder = new TextDecoder();


    /* ---------- encode: JavaScript object -> bytes ---------- */

    function encode(message) {
        const bytes = [];
        bytes.push(MAGIC, VERSION);
        writeObject(bytes, message);
        return new Uint8Array(bytes);
    }

    function writeObject(bytes, object) {
        const keys = Object.keys(object).filter(function (key) {
            return object[key] !== undefined;
        });
        bytes.push(keys.length);
        keys.forEach(function (key) {
            const code = FIELDS.indexOf(key) + 1;
            if (code > 0) {
                bytes.push(code);
            } else {
                bytes.push(0);
                writeString(bytes, key);
            }
            writeValue(bytes, object[key]);
        });
    }

    function writeValue(bytes, value) {
        if (value === null || value === undefined) {
            bytes.push(TAG.NULL);
        } else if (typeof value === "string") {
            bytes.push(TAG.STRING);
            writeString(bytes, value);
        } else if (typeof value === "boolean") {
            bytes.push(value ? TAG.TRUE : TAG.FALSE);
        } else if (typeof value === "number") {
            const view = new DataView(new ArrayBuffer(8));
            if (Number.isInteger(value)) {
                bytes.push(TAG.INT);
                view.setBigInt64(0, BigInt(value));
            } else {
                bytes.push(TAG.DOUBLE);
                view.setFloat64(0, value);
            }
            for (let i = 0; i < 8; i++) bytes.push(view.getUint8(i));
        } else if (Array.isArray(value)) {
            bytes.push(TAG.LIST, (value.length >> 8) & 0xff, value.length & 0xff);
            value.forEach(function (item) { writeValue(bytes, item); });
        } else {
            bytes.push(TAG.OBJECT);
            writeObject(bytes, value);
        }
    }

    function writeString(bytes, text) {
        const utf8 = encoder.encode(text);
        bytes.push((utf8.length >> 8) & 0xff, utf8.length & 0xff);
        for (let i = 0; i < utf8.length; i++) bytes.push(utf8[i]);
    }


    /* ---------- decode: bytes -> JavaScript object ---------- */

    function decode(buffer) {
        // Accepts an ArrayBuffer (browser WebSocket) or a typed array such as Uint8Array.
        const view = buffer instanceof ArrayBuffer
            ? new DataView(buffer)
            : new DataView(buffer.buffer, buffer.byteOffset, buffer.byteLength);
        const reader = { view: view, pos: 0 };

        if (readByte(reader) !== MAGIC) throw new Error("Not a Protocol B frame");
        if (readByte(reader) !== VERSION) throw new Error("Unsupported Protocol B version");

        return readObject(reader);
    }

    function readByte(reader) {
        return reader.view.getUint8(reader.pos++);
    }

    function readUint16(reader) {
        const value = reader.view.getUint16(reader.pos);
        reader.pos += 2;
        return value;
    }

    function readObject(reader) {
        const object = {};
        const count = readByte(reader);
        for (let i = 0; i < count; i++) {
            const code = readByte(reader);
            const key = code === 0 ? readString(reader) : FIELDS[code - 1];
            if (key === undefined) throw new Error("Unknown field code " + code);
            object[key] = readValue(reader);
        }
        return object;
    }

    function readValue(reader) {
        const tag = readByte(reader);
        switch (tag) {
            case TAG.NULL: return null;
            case TAG.STRING: return readString(reader);
            case TAG.INT: {
                const value = Number(reader.view.getBigInt64(reader.pos));
                reader.pos += 8;
                return value;
            }
            case TAG.DOUBLE: {
                const value = reader.view.getFloat64(reader.pos);
                reader.pos += 8;
                return value;
            }
            case TAG.TRUE: return true;
            case TAG.FALSE: return false;
            case TAG.LIST: {
                const size = readUint16(reader);
                const list = [];
                for (let i = 0; i < size; i++) list.push(readValue(reader));
                return list;
            }
            case TAG.OBJECT: return readObject(reader);
            default: throw new Error("Unknown value tag " + tag);
        }
    }

    function readString(reader) {
        const length = readUint16(reader);
        const bytes = new Uint8Array(reader.view.buffer, reader.view.byteOffset + reader.pos, length);
        reader.pos += length;
        return decoder.decode(bytes);
    }


    const BinaryProtocol = { encode: encode, decode: decode };

    // Browser: window.BinaryProtocol. Node (for tests): require("./binary-protocol.js").
    if (typeof module !== "undefined" && module.exports) {
        module.exports = BinaryProtocol;
    } else {
        global.BinaryProtocol = BinaryProtocol;
    }

})(typeof window !== "undefined" ? window : this);
