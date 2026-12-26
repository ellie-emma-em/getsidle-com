package com.sidle.protocol.core;

import com.sidle.protocol.extension.Encryption;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.NoSuchElementException;

/** Immutable FIFO of Messages plus pure encrypt/decrypt operations through the injected seam. */
public final class MessageBuffer {
    private static final int MAGIC = 0x464e4d31; // FNM1

    private final Encryption encryption;
    private final List<Message> messages;

    public MessageBuffer(Encryption encryption) {
        this(encryption, Collections.<Message>emptyList());
    }

    private MessageBuffer(Encryption encryption, List<Message> messages) {
        if (encryption == null) {
            throw new NullPointerException("encryption");
        }
        this.encryption = encryption;
        this.messages = Collections.unmodifiableList(new ArrayList<Message>(messages));
    }

    public MessageBuffer enqueue(Message message) {
        if (message == null) {
            throw new NullPointerException("message");
        }
        ArrayList<Message> next = new ArrayList<Message>(messages);
        next.add(message);
        return new MessageBuffer(encryption, next);
    }

    public MessageBuffer dequeue() {
        if (messages.isEmpty()) {
            throw new NoSuchElementException("Message buffer is empty");
        }
        return new MessageBuffer(encryption,
                new ArrayList<Message>(messages.subList(1, messages.size())));
    }

    public MessageBuffer decryptAndEnqueue(byte[] ciphertext) {
        return enqueue(decrypt(ciphertext));
    }

    public byte[] encryptNext(byte[] peerPublicKey) {
        return encrypt(peek(), peerPublicKey);
    }

    public byte[] encrypt(Message message, byte[] peerPublicKey) {
        if (message == null || peerPublicKey == null) {
            throw new NullPointerException("Message and peer public key must not be null");
        }
        byte[] plaintext = serialize(message);
        byte[] encrypted = encryption.encrypt(plaintext, peerPublicKey.clone());
        if (encrypted == null) {
            throw new IllegalStateException("Encryption returned null");
        }
        return encrypted.clone();
    }

    public Message decrypt(byte[] ciphertext) {
        if (ciphertext == null) {
            throw new NullPointerException("ciphertext");
        }
        byte[] plaintext = encryption.decrypt(ciphertext.clone());
        if (plaintext == null) {
            throw new IllegalStateException("Decryption returned null");
        }
        return deserialize(plaintext);
    }

    public Message peek() {
        if (messages.isEmpty()) {
            throw new NoSuchElementException("Message buffer is empty");
        }
        return messages.get(0);
    }

    public List<Message> messages() {
        return messages;
    }

    public int size() {
        return messages.size();
    }

    public boolean isEmpty() {
        return messages.isEmpty();
    }

    private static byte[] serialize(Message message) {
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            DataOutputStream output = new DataOutputStream(bytes);
            byte[] identity = message.identity().identityHash().getBytes(StandardCharsets.UTF_8);
            byte[] body = message.body().getBytes(StandardCharsets.UTF_8);
            output.writeInt(MAGIC);
            writeBytes(output, identity);
            output.writeLong(message.observedAtMillis());
            writeBytes(output, body);
            output.flush();
            return bytes.toByteArray();
        } catch (IOException impossible) {
            throw new IllegalStateException("In-memory message serialization failed", impossible);
        }
    }

    private static Message deserialize(byte[] plaintext) {
        try {
            DataInputStream input = new DataInputStream(new ByteArrayInputStream(plaintext));
            if (input.readInt() != MAGIC) {
                throw new IllegalArgumentException("Unknown Message payload version");
            }
            String identityHash = new String(readBytes(input), StandardCharsets.UTF_8);
            long observedAt = input.readLong();
            String body = new String(readBytes(input), StandardCharsets.UTF_8);
            if (input.read() != -1) {
                throw new IllegalArgumentException("Trailing bytes in Message payload");
            }
            return new Message(Identity.fromIdentityHash(identityHash), observedAt, body);
        } catch (EOFException truncated) {
            throw new IllegalArgumentException("Truncated Message payload", truncated);
        } catch (IOException impossible) {
            throw new IllegalStateException("In-memory message deserialization failed", impossible);
        }
    }

    private static void writeBytes(DataOutputStream output, byte[] value) throws IOException {
        output.writeInt(value.length);
        output.write(value);
    }

    private static byte[] readBytes(DataInputStream input) throws IOException {
        int length = input.readInt();
        if (length < 0 || length > input.available()) {
            throw new IllegalArgumentException("Invalid Message field length");
        }
        byte[] value = new byte[length];
        input.readFully(value);
        return value;
    }
}
