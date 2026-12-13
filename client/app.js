/* =====================================
   1. Application state
===================================== */

let socket = null;
let currentUser = null;
let selectedChat = null;
let reconnectTimer = null;
let authCredentials = null;

const conversations = new Map();
const receivedMessageIds = new Set();
const pendingMessages = new Map();
const groupsById = new Map();

// username -> true (online) / false (offline). Kept up to date by "presence" messages.
const contacts = new Map();

let lastSeq = 0;

// Protocol A ("json") or Protocol B ("binary"), chosen on the login screen.
let selectedProtocol = loadProtocolChoice();

const ACK_TIMEOUT = 3000;
const MAX_RETRIES = 5;


/* =====================================
   2. Connect to Java WebSocket server
===================================== */

function connectToServer() {

    if (
        socket &&
        (socket.readyState === WebSocket.OPEN ||
         socket.readyState === WebSocket.CONNECTING)
    ) {
        return;
    }

    // The protocol is chosen in the address; the server remembers it for this connection.
    const serverURL = `ws://${location.hostname}:3001/?protocol=${selectedProtocol}`;

    console.log("Connecting to:", serverURL);

    socket = new WebSocket(serverURL);

    // Protocol B messages arrive as binary frames; receive them as ArrayBuffers.
    socket.binaryType = "arraybuffer";

    socket.onopen = function () {

        console.log("Connected to the chat server!");

        if (authCredentials) {

            sendToServer({
                type: "login",
                username: authCredentials.username,
                password: authCredentials.password,
                lastSeq: lastSeq
            });
        }
    };

    socket.onmessage = function (event) {

        try {

            // Text frame = Protocol A (JSON), binary frame = Protocol B.
            const message = typeof event.data === "string"
                ? JSON.parse(event.data)
                : BinaryProtocol.decode(event.data);

            console.log("Message received:", message);

            handleServerMessage(message);

        } catch (error) {

            console.error("Invalid message received:", error);

        }
    };

    socket.onerror = function (error) {
        console.error("WebSocket error:", error);
    };

    socket.onclose = function () {

        console.log("Disconnected from server.");

        if (!reconnectTimer) {

            reconnectTimer = setTimeout(function () {

                reconnectTimer = null;

                connectToServer();

            }, 2000);
        }
    };
}


/* =====================================
   3. Start application
===================================== */

document.addEventListener("DOMContentLoaded", function () {

    setupProtocolChoice();

    connectToServer();

    setupAuthenticationForms();

    setupMessageForm();

    setupGroupCreation();
    setupLogout();
    setupReconnectHooks();
});


/* =====================================
   4. Send data to Java server
===================================== */

function sendToServer(data) {

    if (!socket || socket.readyState !== WebSocket.OPEN) {

        console.error("Cannot send: WebSocket is not connected.");

        return false;
    }

    if (selectedProtocol === "binary") {
        socket.send(BinaryProtocol.encode(data));
    } else {
        socket.send(JSON.stringify(data));
    }

    console.log("Message sent:", data);

    return true;
}


/* =====================================
   5. Handle server responses
===================================== */

function handleServerMessage(message) {

    switch (message.type) {

        case "auth_ok":
            handleAuthenticationSuccess(message);
            break;

        case "auth_error":
            handleAuthenticationError(message);
            break;

        case "presence":
            updateContactPresence(message);
            break;

        case "ack":
            handleAcknowledgment(message);
            break;

        case "chat":
            handleIncomingChat(message);
            break;

        case "group_chat":
            handleIncomingGroupChat(message);
            break;

        case "group_created":
            handleGroupCreated(message);
            break;

        case "history":
            handleMessageHistory(message);
            break;

        case "error":
    console.error("Server error:", message.message);

    if (message.refId) {
        console.error("Related request ID:", message.refId);
    }

    showNotification(
        message.message || "Something went wrong. Please try again.",
        "Request failed"
    );

    break;

        default:
            console.log("Unhandled message type:", message.type);

    }
}


/* =====================================
   6. Handle message history
===================================== */

function handleMessageHistory(message) {

    const historyMessages = message.messages || [];

    historyMessages.forEach(function (chatMessage) {

        if (receivedMessageIds.has(chatMessage.id)) {
            return;
        }

        receivedMessageIds.add(chatMessage.id);

        lastSeq = Math.max(
            lastSeq,
            Number(chatMessage.seq) || 0
        );

        let key;

        // Group message
        if (
            chatMessage.type === "group_chat" ||
            chatMessage.groupId != null
        ) {

            key = "group:" + chatMessage.groupId;

        }

        // Individual message
        else {

            const otherUser = chatMessage.from === currentUser
                ? chatMessage.to
                : chatMessage.from;

            key = "chat:" + otherUser;
        }

        if (!conversations.has(key)) {
            conversations.set(key, []);
        }

        conversations.get(key).push(chatMessage);

    });

    // Sort every conversation by server sequence number.
    conversations.forEach(function (messages) {

        messages.sort(bySeq);

    });

    renderConversation();

    console.log("Message history loaded:", historyMessages.length);
}


/* =====================================
   7. Successful authentication
===================================== */

function handleAuthenticationSuccess(message) {

    currentUser = message.username;

    document.getElementById("auth-screen").hidden = true;

    document.getElementById("chat-screen").hidden = false;

    document.getElementById("current-username").textContent =
        currentUser;

    document.getElementById("current-protocol").textContent =
        selectedProtocol === "binary" ? "Protocol B" : "Protocol A";

    renderContacts(message.users || []);

    renderGroups(message.groups || []);

    console.log("Logged in successfully as:", currentUser);

    resendPendingMessages();
}


/* =====================================
   8. Authentication errors
===================================== */

function handleAuthenticationError(message) {

    const errorText =
        message.reason || "Authentication failed.";

    document.getElementById("login-error").textContent =
        errorText;

    document.getElementById("register-error").textContent =
        errorText;
}


/* =====================================
   9. Login and registration forms
===================================== */

function setupAuthenticationForms() {

    const loginForm = document.getElementById("login-form");

    loginForm.addEventListener("submit", function (event) {

        event.preventDefault();

        const username = document
            .getElementById("login-username")
            .value.trim();

        const password = document
            .getElementById("login-password")
            .value;

        authCredentials = {
            username: username,
            password: password
        };

        document.getElementById("login-error").textContent = "";

        document.getElementById("register-error").textContent = "";

        sendToServer({
            type: "login",
            username: username,
            password: password,
            lastSeq: lastSeq
        });

    });


    const registerForm = document.getElementById("register-form");

    registerForm.addEventListener("submit", function (event) {

        event.preventDefault();

        const username = document
            .getElementById("register-username")
            .value.trim();

        const password = document
            .getElementById("register-password")
            .value;

        authCredentials = {
            username: username,
            password: password
        };

        document.getElementById("login-error").textContent = "";

        document.getElementById("register-error").textContent = "";

        sendToServer({
            type: "register",
            username: username,
            password: password
        });

    });

}


/* =====================================
   10. Display contacts
===================================== */

// Called once at login with the full user list from auth_ok.
function renderContacts(users) {

    contacts.clear();

    users.forEach(function (user) {
        contacts.set(user.username, user.online);
    });

    drawContacts();

}

// Draws the contact list from the contacts map (also after every presence update).
function drawContacts() {

    const contactsList =
        document.getElementById("contacts-list");

    contactsList.replaceChildren();

    const users = [...contacts.keys()].sort().map(function (username) {
        return { username: username, online: contacts.get(username) };
    });

    users.forEach(function (user) {

        const contactButton = document.createElement("button");

        contactButton.className = "contact-button";

        contactButton.textContent =
            user.username +
            (user.online ? " (Online)" : " (Offline)");

        contactButton.style.display = "block";
        contactButton.style.width = "100%";
        contactButton.style.marginBottom = "8px";

        contactButton.addEventListener("click", function () {

            selectedChat = {
                type: "chat",
                username: user.username
            };

            document.getElementById("conversation-title").textContent =
                "Chat with " + user.username;

            enableMessageComposer();

            renderConversation();

        });

        contactsList.appendChild(contactButton);

    });

}


/* =====================================
   11. Display groups
===================================== */

function renderGroups(groups) {

    groupsById.clear();

    groups.forEach(function (group) {

        groupsById.set(String(group.groupId), group);

    });

    const groupsList =
        document.getElementById("groups-list");

    groupsList.replaceChildren();

    groupsById.forEach(function (group) {

        const groupButton = document.createElement("button");

        groupButton.textContent = group.name;

        groupButton.style.display = "block";
        groupButton.style.width = "100%";
        groupButton.style.marginBottom = "8px";

        groupButton.addEventListener("click", function () {

            selectedChat = {
                type: "group",
                groupId: group.groupId
            };

            document.getElementById("conversation-title").textContent =
                group.name;

            enableMessageComposer();

            renderConversation();

        });

        groupsList.appendChild(groupButton);

    });

}


/* =====================================
   12. Handle newly created groups
===================================== */

function handleGroupCreated(message) {

    const group = {
        groupId: message.groupId,
        name: message.name,
        members: message.members || []
    };

    groupsById.set(String(group.groupId), group);

    renderGroups(Array.from(groupsById.values()));

    console.log("Group created or received:", group.name);

}


/* =====================================
   13. Create a group
===================================== */

function setupGroupCreation() {

    const createGroupButton =
        document.getElementById("create-group-button");

    createGroupButton.addEventListener("click", function () {

        if (!currentUser) {
            alert("Please log in first.");
            return;
        }

        const groupName = prompt("Enter the group name:");

        if (groupName === null) {
            return;
        }

        if (groupName.trim().length === 0) {
            alert("Group name cannot be empty.");
            return;
        }

        const membersInput = prompt(
            "Enter member usernames separated by commas:"
        );

        if (membersInput === null) {
            return;
        }

        const members = membersInput
            .split(",")
            .map(function (username) {
                return username.trim().toLowerCase();
            })
            .filter(function (username) {
                return username.length > 0;
            });

        // Remove duplicate usernames.
        const uniqueMembers = [...new Set(members)];

        if (uniqueMembers.length === 0) {
            alert("Enter at least one other group member.");
            return;
        }

        // The server automatically adds the creator.
        const request = {
            type: "group_create",
            id: createMessageId(),
            name: groupName.trim(),
            members: uniqueMembers
        };

        const sent = sendToServer(request);

        if (!sent) {
            alert("Not connected to the server. Please try again.");
        }

    });

}


/* =====================================
   14. Update contact presence
===================================== */

function updateContactPresence(message) {

    console.log(
        message.username,
        message.online ? "is online" : "is offline"
    );

    // Ignore our own presence (we never list ourselves).
    if (message.username === currentUser) {
        return;
    }

    // Updates the label, and also adds users who registered after we logged in.
    contacts.set(message.username, message.online);

    drawContacts();

}


/* =====================================
   15. Generate unique message ID
===================================== */

function createMessageId() {

    const randomPart = Math.random()
        .toString(36)
        .substring(2, 8);

    return currentUser + "-" +
        Date.now() + "-" + randomPart;

}


/* =====================================
   16. Display a message
===================================== */

function displayMessage(message, isMine) {

    const container =
        document.getElementById("messages-container");

    const messageElement = document.createElement("div");

    messageElement.textContent =
        message.from + ": " + message.text;

    messageElement.style.whiteSpace = "pre-wrap";     // keep line breaks and tabs exactly as typed
    messageElement.style.overflowWrap = "anywhere";   // very long words wrap instead of overflowing
    messageElement.style.padding = "10px";
    messageElement.style.borderRadius = "8px";
    messageElement.style.maxWidth = "80%";

    if (isMine) {

        messageElement.style.backgroundColor = "#dbeafe";
        messageElement.style.alignSelf = "flex-end";

    } else {

        messageElement.style.backgroundColor = "white";
        messageElement.style.alignSelf = "flex-start";

    }

    container.appendChild(messageElement);

    container.scrollTop = container.scrollHeight;

}


/* =====================================
   17. Get conversation key
===================================== */

function getConversationKey(chat) {

    if (chat.type === "group") {
        return "group:" + chat.groupId;
    }

    return "chat:" + chat.username;

}


/* =====================================
   18. Enable message composer
===================================== */

function enableMessageComposer() {

    document.getElementById("message-input").disabled = false;

    document.getElementById("send-button").disabled = false;

}


/* =====================================
   19. Render selected conversation
===================================== */

function renderConversation() {

    const container =
        document.getElementById("messages-container");

    container.replaceChildren();

    if (!selectedChat) {
        return;
    }

    const key = getConversationKey(selectedChat);

    const messages = conversations.get(key) || [];

    messages.forEach(function (message) {

        displayMessage(
            message,
            message.from === currentUser
        );

    });

}


/* =====================================
   20. Send individual message
===================================== */

function sendIndividualMessage(text) {

    if (!selectedChat || selectedChat.type !== "chat") {

        alert("Please select a contact first.");

        return;
    }

    const message = {

        type: "chat",
        id: createMessageId(),
        to: selectedChat.username,
        text: text,
        sentAt: Date.now()

    };

    queueOutgoingMessage(message, getConversationKey(selectedChat));

}


/* =====================================
   21. Send group message
===================================== */

function sendGroupMessage(text) {

    if (!selectedChat || selectedChat.type !== "group") {

        alert("Please select a group first.");

        return;
    }

    const message = {

        type: "group_chat",
        id: createMessageId(),
        groupId: selectedChat.groupId,
        text: text,
        sentAt: Date.now()

    };

    queueOutgoingMessage(message, getConversationKey(selectedChat));

}


/* =====================================
   22. Add outgoing message locally
===================================== */

function queueOutgoingMessage(message, key) {

    if (!conversations.has(key)) {
        conversations.set(key, []);
    }

    const localMessage = {
        ...message,
        from: currentUser
    };

    conversations.get(key).push(localMessage);

    receivedMessageIds.add(message.id);

    pendingMessages.set(message.id, {

        message: message,
        conversationKey: key,
        attempts: 0,
        timer: null,
        failed: false

    });

    transmitPendingMessage(message.id);

    renderConversation();

}


/* =====================================
   23. Message form
===================================== */

function setupMessageForm() {

    const messageForm =
        document.getElementById("message-form");

    messageForm.addEventListener("submit", function (event) {

        event.preventDefault();

        const input =
            document.getElementById("message-input");

        const text = input.value.trim();

        if (text.length === 0) {
            return;
        }

        if (text.length > 2000) {
            alert("Message cannot exceed 2000 characters.");
            return;
        }

        if (!selectedChat) {
            alert("Please select a contact or group first.");
            return;
        }

        if (selectedChat.type === "group") {

            sendGroupMessage(text);

        } else {

            sendIndividualMessage(text);

        }

        input.value = "";

    });

    // Computer keyboards: Enter sends, Shift+Enter adds a new line.
    // Phones: Enter adds a new line and the Send button sends.
    const isPhone = /Android|iPhone|iPad|iPod|Mobi/i.test(navigator.userAgent);

    document.getElementById("message-input").addEventListener("keydown", function (event) {

        if (event.key === "Enter" && !event.shiftKey && !isPhone) {

            event.preventDefault();

            messageForm.dispatchEvent(new Event("submit", { cancelable: true }));
        }
    });

}


/* =====================================
   24. Handle server ACK
===================================== */

function handleAcknowledgment(message) {

    lastSeq = Math.max(
        lastSeq,
        Number(message.seq) || 0
    );

    // Give our own copy of the message its server seq, so the conversation keeps the real order
    // (before this fix our own messages had no seq and were sorted above everything received).
    conversations.forEach(function (list) {
        list.forEach(function (m) {
            if (m.id === message.id) {
                m.seq = message.seq;
                m.serverTime = message.serverTime;
            }
        });
        list.sort(bySeq);
    });
    renderConversation();

    const pending = pendingMessages.get(message.id);

    if (!pending) {

        console.log(
            "ACK received for a message that is not pending:",
            message.id
        );

        return;
    }

    if (pending.timer) {
        clearTimeout(pending.timer);
    }

    pendingMessages.delete(message.id);

    console.log(
        "Message successfully stored by server:",
        message.id
    );

    console.log(
        "Assigned sequence number:",
        message.seq
    );

}


/* =====================================
   25. Handle incoming individual chat
===================================== */

function handleIncomingChat(message) {

    if (receivedMessageIds.has(message.id)) {

        console.log("Duplicate message ignored:", message.id);

        return;
    }

    receivedMessageIds.add(message.id);

    lastSeq = Math.max(
        lastSeq,
        Number(message.seq) || 0
    );

    const otherUser = message.from === currentUser
        ? message.to
        : message.from;

    const key = "chat:" + otherUser;

    if (!conversations.has(key)) {
        conversations.set(key, []);
    }

    conversations.get(key).push(message);

    conversations.get(key).sort(bySeq);

    if (
        selectedChat &&
        selectedChat.type === "chat" &&
        selectedChat.username === otherUser
    ) {
        renderConversation();
    }

    console.log("New message received from:", message.from);

}


/* =====================================
   26. Handle incoming group chat
===================================== */

function handleIncomingGroupChat(message) {

    if (receivedMessageIds.has(message.id)) {

        console.log("Duplicate group message ignored:", message.id);

        return;
    }

    receivedMessageIds.add(message.id);

    lastSeq = Math.max(
        lastSeq,
        Number(message.seq) || 0
    );

    const key = "group:" + message.groupId;

    if (!conversations.has(key)) {
        conversations.set(key, []);
    }

    conversations.get(key).push(message);

    conversations.get(key).sort(bySeq);

    if (
        selectedChat &&
        selectedChat.type === "group" &&
        String(selectedChat.groupId) === String(message.groupId)
    ) {
        renderConversation();
    }

    console.log(
        "New group message received from:",
        message.from
    );

}


/* =====================================
   27. Transmit pending messages
===================================== */

function transmitPendingMessage(messageId) {

    const pending = pendingMessages.get(messageId);

    if (!pending) {
        return;
    }

    if (!socket || socket.readyState !== WebSocket.OPEN) {

        console.log(
            "Message is waiting for reconnection:",
            messageId
        );

        return;
    }

    if (pending.attempts >= MAX_RETRIES) {

        pending.failed = true;

        console.log(
            "Message delivery failed after 5 attempts:",
            messageId
        );

        return;
    }

    const sent = sendToServer(pending.message);

    if (!sent) {
        return;
    }

    pending.attempts++;

    console.log(
        "Message attempt:",
        pending.attempts,
        "for",
        messageId
    );

    pending.timer = setTimeout(function () {

        transmitPendingMessage(messageId);

    }, ACK_TIMEOUT);

}


/* =====================================
   28. Resend pending messages
===================================== */

function resendPendingMessages() {

    pendingMessages.forEach(function (pending, messageId) {

        if (pending.timer) {
            clearTimeout(pending.timer);
        }

        pending.attempts = 0;
        pending.failed = false;
        pending.timer = null;

        transmitPendingMessage(messageId);

    });

}
function setupLogout() {
    const logoutButton = document.getElementById("logout-button");

    if (!logoutButton) return;

    logoutButton.addEventListener("click", function () {
        if (socket && socket.readyState === WebSocket.OPEN) {
            sendToServer({ type: "logout" });
        }

        currentUser = null;
        selectedChat = null;
        authCredentials = null;

        conversations.clear();
        receivedMessageIds.clear();
        pendingMessages.clear();

        // A different user may log in next on this page: start from a clean state.
        lastSeq = 0;
        contacts.clear();
        groupsById.clear();
        document.getElementById("contacts-list").replaceChildren();
        document.getElementById("groups-list").replaceChildren();
        document.getElementById("messages-container").replaceChildren();
        document.getElementById("conversation-title").textContent = "Select a contact or group";
        document.getElementById("message-input").disabled = true;
        document.getElementById("send-button").disabled = true;

        document.getElementById("chat-screen").hidden = true;
document.getElementById("auth-screen").hidden = false;
    });
}
function showNotification(message, title = "Something went wrong") {

    // Remove an existing notification
    const oldNotification = document.querySelector(".notification");

    if (oldNotification) {
        oldNotification.remove();
    }

    // Create notification container
    const notification = document.createElement("div");
    notification.className = "notification";

    // Create title
    const notificationTitle = document.createElement("div");
    notificationTitle.className = "notification-title";
    notificationTitle.textContent = title;

    // Create message
    const notificationMessage = document.createElement("div");
    notificationMessage.className = "notification-message";
    notificationMessage.textContent = message;

    // Add elements
    notification.appendChild(notificationTitle);
    notification.appendChild(notificationMessage);

    document.body.appendChild(notification);

    // Automatically remove after 4 seconds
    setTimeout(function () {
        notification.remove();
    }, 4000);
}


/* =====================================
   Protocol choice (Student 4)
===================================== */

function loadProtocolChoice() {

    try {
        return localStorage.getItem("chatProtocol") === "binary" ? "binary" : "json";
    } catch (error) {
        return "json";
    }
}

function setupProtocolChoice() {

    const select = document.getElementById("protocol-select");

    select.value = selectedProtocol;

    select.addEventListener("change", function () {

        selectedProtocol = select.value;

        try {
            localStorage.setItem("chatProtocol", selectedProtocol);
        } catch (error) {
            // Storage unavailable: the choice still applies until the page is reloaded.
        }

        // Reconnect so the server knows the new protocol.
        if (socket) {
            socket.onclose = null;
            socket.close();
            socket = null;
        }

        connectToServer();
    });
}


/* =====================================
   Message order
===================================== */

// Orders messages by the server's seq number.
// A message that has no seq yet (our own, not acknowledged yet) is the newest, so it goes last.
function bySeq(a, b) {

    const x = Number(a.seq) || Infinity;
    const y = Number(b.seq) || Infinity;

    return x === y ? 0 : (x < y ? -1 : 1);
}


/* =====================================
   Reconnect after airplane mode, Wi-Fi changes or a locked screen
===================================== */

// Phones do not always tell the page that its connection died. When the network comes back
// or the page becomes visible again, open a fresh connection. The login that follows sends
// lastSeq, so the server replies with every message that was missed, and pending messages
// are resent (the server ignores duplicates by id).
function forceReconnect() {

    if (socket) {
        socket.onclose = null;   // we reconnect ourselves: do not start the retry timer as well
        try { socket.close(); } catch (error) { /* already closed */ }
        socket = null;
    }

    clearTimeout(reconnectTimer);
    reconnectTimer = null;

    connectToServer();
}

function setupReconnectHooks() {

    window.addEventListener("online", forceReconnect);

    document.addEventListener("visibilitychange", function () {

        if (!document.hidden) {
            forceReconnect();
        }
    });
}
