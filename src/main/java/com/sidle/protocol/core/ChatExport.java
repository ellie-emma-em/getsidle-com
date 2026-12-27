package com.sidle.protocol.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Turns local history into JSON, without a JSON library and without knowing where history lives.
 *
 * <p>The export is deliberately the simplest possible shape, because it is a promise to the user
 * rather than a protocol: an array of rooms, each with the conversation id that actually identifies
 * it (a group id or a peer hash, never a display name), and an array of messages carrying the sender
 * hash, the instant, the body, the delivery state and a {@code hidden} flag.
 *
 * <p>Hidden messages are part of the history — they arrived, they are stored, the user simply asked
 * not to see them in that room — so by default they are exported with {@code "hidden": true}. The
 * caller may pass {@code includeHidden = false} to leave them out; nothing is ever silently dropped.
 *
 * <p>Nothing in the file needs a key. A room has none at any size, and a direct message is stored
 * after its envelope was opened, so an export is readable by whoever holds the file and no one else:
 * it is written to storage the user chooses, never uploaded, and never leaves the phone except by
 * the user's own action.
 */
public final class ChatExport {
    /** Shape version, so an importer can refuse something it does not understand. */
    public static final int FORMAT = 3;

    private ChatExport() {
    }

    /** One exported message. Immutable, plain data. */
    public static final class Message {
        private final String id;
        private final String senderHash;
        private final long sentAtMillis;
        private final String body;
        private final boolean hidden;
        private final String state;

        public Message(String id, String senderHash, long sentAtMillis, String body,
                boolean hidden, String state) {
            if (id == null || senderHash == null || body == null || state == null) {
                throw new NullPointerException("Message fields must not be null");
            }
            if (sentAtMillis < 0L) {
                throw new IllegalArgumentException("Timestamp must be non-negative");
            }
            this.id = id;
            this.senderHash = senderHash;
            this.sentAtMillis = sentAtMillis;
            this.body = body;
            this.hidden = hidden;
            this.state = state;
        }

        public String id() {
            return id;
        }

        public String senderHash() {
            return senderHash;
        }

        public long sentAtMillis() {
            return sentAtMillis;
        }

        public String body() {
            return body;
        }

        public boolean isHidden() {
            return hidden;
        }

        public String state() {
            return state;
        }
    }

    /** One exported conversation. */
    public static final class Chat {
        private final String id;
        private final String kind;
        private final String title;
        private final List<Message> messages;

        public Chat(String id, String kind, String title, List<Message> messages) {
            if (id == null || kind == null || title == null || messages == null) {
                throw new NullPointerException("Chat fields must not be null");
            }
            this.id = id;
            this.kind = kind;
            this.title = title;
            this.messages = Collections.unmodifiableList(new ArrayList<Message>(messages));
        }

        public String id() {
            return id;
        }

        public String kind() {
            return kind;
        }

        public String title() {
            return title;
        }

        public List<Message> messages() {
            return messages;
        }
    }

    /** Serialises chats, keeping hidden messages unless told otherwise. */
    public static String toJson(List<Chat> chats, boolean includeHidden) {
        if (chats == null) {
            throw new NullPointerException("Chats must not be null");
        }
        StringBuilder json = new StringBuilder(4096);
        json.append("{\n  \"format\": ").append(FORMAT).append(",\n");
        json.append("  \"chats\": [");
        boolean firstChat = true;
        for (Chat chat : chats) {
            if (!firstChat) {
                json.append(',');
            }
            firstChat = false;
            json.append("\n    {\n");
            json.append("      \"id\": ").append(quote(chat.id())).append(",\n");
            json.append("      \"kind\": ").append(quote(chat.kind())).append(",\n");
            json.append("      \"title\": ").append(quote(chat.title())).append(",\n");
            json.append("      \"messages\": [");
            boolean firstMessage = true;
            for (Message message : chat.messages()) {
                if (message.isHidden() && !includeHidden) {
                    continue;
                }
                if (!firstMessage) {
                    json.append(',');
                }
                firstMessage = false;
                json.append("\n        {\n");
                json.append("          \"id\": ").append(quote(message.id())).append(",\n");
                json.append("          \"sender\": ").append(quote(message.senderHash())).append(",\n");
                json.append("          \"sentAt\": ").append(message.sentAtMillis()).append(",\n");
                json.append("          \"state\": ").append(quote(message.state())).append(",\n");
                json.append("          \"hidden\": ").append(message.isHidden()).append(",\n");
                json.append("          \"body\": ").append(quote(message.body())).append("\n");
                json.append("        }");
            }
            if (!firstMessage) {
                json.append("\n      ");
            }
            json.append("]\n    }");
        }
        if (!firstChat) {
            json.append("\n  ");
        }
        json.append("]\n}\n");
        return json.toString();
    }

    /** JSON string literal with the escapes a reader expects, including control characters. */
    static String quote(String value) {
        StringBuilder out = new StringBuilder(value.length() + 2);
        out.append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"':
                    out.append("\\\"");
                    break;
                case '\\':
                    out.append("\\\\");
                    break;
                case '\b':
                    out.append("\\b");
                    break;
                case '\f':
                    out.append("\\f");
                    break;
                case '\n':
                    out.append("\\n");
                    break;
                case '\r':
                    out.append("\\r");
                    break;
                case '\t':
                    out.append("\\t");
                    break;
                default:
                    if (c < 0x20) {
                        out.append(String.format("\\u%04x", Integer.valueOf(c)));
                    } else {
                        out.append(c);
                    }
            }
        }
        out.append('"');
        return out.toString();
    }
}
