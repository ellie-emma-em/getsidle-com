package com.sidle.app;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.content.Context;

import com.sidle.protocol.core.Cell;
import com.sidle.protocol.core.Envelope;
import com.sidle.protocol.core.FloodPolicy;
import com.sidle.protocol.core.GroupId;
import com.sidle.protocol.core.MessageRecord;
import com.sidle.protocol.core.PhotoMeta;
import com.sidle.protocol.core.RoomDirectory;
import com.sidle.protocol.core.RoomFrame;
import com.sidle.protocol.core.RoomRecord;
import com.sidle.protocol.core.Time;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.security.KeyPairGenerator;
import java.security.spec.ECGenParameterSpec;
import java.util.ArrayList;
import java.util.List;

/**
 * Two phones in one process, talking through a radio that has everything except the distance.
 *
 * <p>These are the flows that used to need two handsets side by side to check at all: a name that
 * crosses both ways, a portrait that waits for the owner to say yes, and a room that is announced,
 * heard and walked into. Here each phone is a real {@link MeshController} with a real {@link LocalStore}
 * and a real identity, and the radio is a loopback, so a regression in the wiring fails the build
 * instead of a manual run on a desk. A private chat is included for the same reason: it is the one
 * flow where the words must not appear on the wire at all.
 *
 * <p>What this cannot show is a real radio: signal strength, pairing, timing and the BLE stack are
 * hardware, and no amount of pumping a loopback proves them.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public final class TwoPhoneScenariosTest {

    private Context context;
    private String namespace;

    @Before
    public void freshPhones() {
        context = RuntimeEnvironment.getApplication();
        namespace = "two-phone-" + getClass().getSimpleName() + "-" + System.nanoTime();
    }

    @After
    public void forgetEverything() {
        clear(namespace);
    }

    @Test
    public void aNameCrossesAndTheReceiptComesBack() {
        Phones phones = new Phones();
        try {
            phones.pump(2);
            phones.one.setMyName("Ruth");
            phones.pump(6);

            assertEquals("Ruth", phones.two.displayName(phones.oneHash()));
            assertTrue(phones.two.profile(phones.oneHash()).hasVerifiedName());
            assertEquals("the answer arrived, so nothing is still being offered",
                    0, phones.one.pendingEnvelopeCount());
            assertFalse("two phones do not become each other",
                    "Ruth".equals(phones.one.displayName(phones.twoHash())));
        } finally {
            phones.close();
        }
    }

    @Test
    public void aPortraitWaitsForTheOwnerToSayYes() {
        Phones phones = new Phones();
        try {
            phones.pump(2);
            phones.one.setMyName("Ruth");
            phones.two.setMyName("Sam");
            phones.pump(2);
            assertEquals("the name arrives before the photo does",
                    "Ruth", phones.two.displayName(phones.oneHash()));

            byte[] jpeg = jpeg(320, 240, 9_000);
            phones.one.setMyPhoto(jpeg);
            phones.pump(2);

            phones.two.requestPhoto(phones.oneHash());
            phones.pump(4);
            assertTrue("the request is a question on the owner's phone",
                    phones.one.photoRequestPending(phones.twoHash()));
            assertEquals("nothing is sent before the answer",
                    0, phones.two.photoIncomingPieces(phones.oneHash()));
            assertNull(phones.two.photoOf(phones.oneHash()));

            phones.one.sendPhotoTo(phones.twoHash());
            phones.pump(24);
            byte[] arrived = phones.two.photoOf(phones.oneHash());
            assertNotNull("the photo arrives after the yes", arrived);
            assertArrayEquals("and it is byte for byte what was published", jpeg, arrived);
        } finally {
            phones.close();
        }
    }

    @Test
    public void aPhotoPublishedInTheSameInstantAsANameStillArrives() {
        Phones phones = new Phones();
        try {
            phones.pump(2);
            // A name and then a photo, with the clock standing still: both profiles carry the same
            // instant unless the stamp is made to move forwards, and a reader that only believes a
            // newer profile would then never see the photo.
            phones.one.setMyName("Ruth");
            byte[] jpeg = jpeg(200, 150, 4_000);
            phones.one.setMyPhoto(jpeg);
            phones.pump(6);

            assertEquals("Ruth", phones.two.displayName(phones.oneHash()));
            assertEquals(PhotoMeta.inspect(jpeg).digest(),
                    phones.two.profile(phones.oneHash()).photoDigest());
        } finally {
            phones.close();
        }
    }

    @Test
    public void aRoomIsAnnouncedHeardAndWalkedInto() {
        Phones phones = new Phones();
        try {
            phones.pump(4);
            String roomId = phones.one.createRoom("Testroom");
            phones.pump(4);

            List<RoomDirectory.Entry> offered = phones.two.availableRooms();
            assertEquals("one room was heard", 1, offered.size());
            assertEquals("Testroom", offered.get(0).name());
            assertEquals(roomId, offered.get(0).id());
            assertEquals(phones.oneHash(), offered.get(0).fromId());
            assertNull("the phone that heard it was never asked, and holds nothing yet",
                    phones.two.room(roomId));

            phones.two.joinRoom(roomId, offered.get(0).name(), offered.get(0).fromId());
            phones.pump(4);
            assertNotNull(phones.two.room(roomId));
            assertEquals(2, phones.one.room(roomId).joinedIds().size());
            assertFalse("a room of two is still a channel", phones.two.room(roomId).chat().isDirect());
            assertTrue("a room this phone is in is not offered to it again",
                    phones.two.availableRooms().isEmpty());

            phones.two.sendRoomMessage(roomId, "hello from the outside");
            phones.pump(4);
            assertTrue("the founder read what the joiner said",
                    saidIn(phones.one.roomMessages(roomId), "hello from the outside"));

            phones.two.leaveRoom(roomId);
            phones.pump(3);
            assertFalse(phones.two.room(roomId).isMember(phones.twoHash()));
            assertEquals("the departure was told to the room it left",
                    1, phones.one.room(roomId).joinedIds().size());
            assertTrue("a room this phone knows is not offered to it twice",
                    phones.two.availableRooms().isEmpty());

            phones.two.joinRoom(roomId, phones.two.room(roomId).title(), null);
            phones.pump(4);
            assertTrue(phones.two.room(roomId).isMember(phones.twoHash()));
            assertEquals(2, phones.one.room(roomId).joinedIds().size());
        } finally {
            phones.close();
        }
    }

    @Test
    public void aPrivateChatIsSealedOnTheWireAndReadByThePersonInvited() {
        Phones phones = new Phones();
        try {
            phones.pump(2);
            phones.one.setMyName("Ruth");
            phones.two.setMyName("Sam");
            phones.pump(4);

            String chatId = phones.one.createPrivateChat("Just us", phones.twoHash());
            phones.pump(4);
            assertNotNull("the invitation arrived as a room awaiting an answer",
                    phones.two.room(chatId));
            assertTrue(phones.two.room(chatId).awaitingAnswer(phones.twoHash()));

            phones.two.acceptInvite(chatId);
            phones.pump(4);
            assertEquals("both people are in it", 2, phones.one.room(chatId).joinedIds().size());

            phones.one.sendRoomMessage(chatId, "the words nobody else may read");
            List<String> onTheWire = phones.one.localFrames();
            for (String frame : onTheWire) {
                assertFalse("a private body must never appear on the wire: " + frame,
                        frame.contains("nobody else may read"));
            }
            phones.deliver(phones.one, phones.two);
            phones.pump(4);
            assertTrue(saidIn(phones.two.roomMessages(chatId), "the words nobody else may read"));
        } finally {
            phones.close();
        }
    }

    @Test
    public void aPrivateRevocationReachesTheRemovedPerson() {
        Phones phones = new Phones();
        try {
            phones.pump(4);
            String chatId = phones.one.createPrivateChat("Just us", phones.twoHash());
            phones.pump(4);
            phones.two.acceptInvite(chatId);
            phones.pump(4);
            assertTrue(phones.two.room(chatId).isMember(phones.twoHash()));

            phones.one.revokeFromRoom(chatId, phones.twoHash());
            phones.pump(4);

            assertFalse("the removed person must learn that this room incarnation ended",
                    phones.two.room(chatId).isMember(phones.twoHash()));
            assertFalse("the remover's ledger is terminal too",
                    phones.one.room(chatId).isMember(phones.twoHash()));
        } finally {
            phones.close();
        }
    }

    @Test
    public void aPrivateJoinAssertionCannotSubstituteForTheInviteesAcceptance() throws Exception {
        Phones phones = new Phones();
        try {
            phones.pump(4);
            String chatId = phones.one.createPrivateChat("Just us", phones.twoHash());
            phones.pump(4);
            assertTrue(phones.two.room(chatId).awaitingAnswer(phones.twoHash()));

            String assertion = RoomFrame.join(GroupId.of(chatId),
                    phones.vaultTwo.identity(), phones.clock.nowMillis()).encode();
            Envelope envelope = CryptoBox.seal(assertion, phones.vaultTwo.publicKeyBytes(),
                    phones.vaultTwo.kemPublicKeyBytes(), phones.vaultOne,
                    phones.clock.nowMillis());
            phones.two.onRemoteFrame("E|" + FloodPolicy.MAX_HOPS + "|" + envelope.toWire(), -50);

            assertTrue("only the invitee's own ACCEPT can join them to a private chat",
                    phones.two.room(chatId).awaitingAnswer(phones.twoHash()));
            assertFalse(phones.two.room(chatId).isMember(phones.twoHash()));
        } finally {
            phones.close();
        }
    }

    @Test
    public void anUnqueuedAcceptanceDoesNotPretendThePrivateHandshakeCompleted() throws Exception {
        Phones phones = new Phones();
        try {
            phones.pump(4);
            String chatId = phones.one.createPrivateChat("Just us", phones.twoHash());
            phones.pump(2);
            assertTrue("the invitation arrived", phones.two.room(chatId).awaitingAnswer(
                    phones.twoHash()));
            // Simulate losing the inviter's last usable profile after the invitation arrived. The
            // store then cannot seal an ACCEPT, which is the fail-closed path under test.
            java.lang.reflect.Field field = LocalStore.class.getDeclaredField("profiles");
            field.setAccessible(true);
            ((java.util.Map<?, ?>) field.get(phones.storeTwo)).remove(phones.oneHash());
            try {
                phones.two.acceptInvite(chatId);
                fail("an acceptance that could not be queued must not join the local ledger");
            } catch (IllegalStateException expected) {
                // The invitation remains available to retry after meeting the inviter again.
            }
            RoomRecord pending = phones.two.room(chatId);
            assertTrue("the invite is still pending", pending.awaitingAnswer(phones.twoHash()));
            assertFalse("an unsent acceptance is not membership", pending.isMember(phones.twoHash()));
        } finally {
            phones.close();
        }
    }

    /** Two controllers, two identities, two stores and two photo folders in one process. */
    private final class Phones {
        final IdentityVault vaultOne;
        final IdentityVault vaultTwo;
        final MeshController one;
        final MeshController two;
        final LocalStore storeTwo;
        final MutableClock clock = new MutableClock();

        Phones() {
            clear(namespace);
            vaultOne = phone();
            vaultTwo = phone();
            LocalStore storeOne = new LocalStore(context, vaultOne, namespace);
            storeTwo = new LocalStore(context, vaultTwo, namespace);
            one = new MeshController(context, vaultOne, storeOne,
                    callback -> new LoopbackRadio(), clock, photos("one"));
            two = new MeshController(context, vaultTwo, storeTwo,
                    callback -> new LoopbackRadio(), clock, photos("two"));
            assertTrue("both phones start with no Bluetooth at all", one.start() && two.start());
        }

        String oneHash() {
            return vaultOne.identityHash();
        }

        String twoHash() {
            return vaultTwo.identityHash();
        }

        /**
         * One radio cycle each way, a second apart: what one phone offers is handed to the other.
         *
         * <p>The second matters. A room line is deliberately held for a moment before it is offered,
         * so a frozen clock would keep every announcement and every message in the outbox for ever and
         * the test would be measuring nothing.
         */
        void pump(int rounds) {
            for (int i = 0; i < rounds; i++) {
                clock.advance(1_000L);
                deliver(one, two);
                deliver(two, one);
            }
        }

        void deliver(MeshController from, MeshController to) {
            for (String frame : from.localFrames()) {
                to.onRemoteFrame(frame, -50);
            }
        }

        void close() {
            one.stop();
            two.stop();
        }

        private PhotoFiles photos(String label) {
            File folder = new File(context.getCacheDir(), namespace + "/" + label);
            deleteTree(folder);
            if (!folder.isDirectory() && !folder.mkdirs()) {
                fail("the photo folder could be made");
            }
            return new PhotoFiles(folder);
        }
    }

    private static boolean saidIn(List<MessageRecord> messages, String text) {
        for (MessageRecord message : messages) {
            if (text.equals(message.text())) {
                return true;
            }
        }
        return false;
    }

    private static final class MutableClock implements Time {
        private long now = 1_700_000_000_000L;

        void advance(long millis) {
            now += millis;
        }

        @Override
        public long nowMillis() {
            return now;
        }
    }

    /** A radio with everything except the distance: cells go nowhere, frames are handed over by hand. */
    private static final class LoopbackRadio implements MeshRadio {
        private final List<Cell> relays = new ArrayList<Cell>();
        private boolean running;

        @Override
        public boolean start(byte[] identityHash) {
            running = true;
            return true;
        }

        @Override
        public void stop() {
            running = false;
        }

        @Override
        public void requestSync() {
        }

        @Override
        public int relayQueueSize() {
            return relays.size();
        }

        @Override
        public List<Cell> takeRelays(int maximum) {
            int count = Math.min(Math.max(0, maximum), relays.size());
            List<Cell> taken = new ArrayList<Cell>(relays.subList(0, count));
            relays.subList(0, count).clear();
            return taken;
        }

        @Override
        public void requeueRelays(List<Cell> cells) {
            if (cells != null) {
                relays.addAll(cells);
            }
        }

        @Override
        public void onReceive(Object frame) {
        }

        @Override
        public void onSend(Object frame) {
            if (frame instanceof Cell) {
                relays.add((Cell) frame);
            }
        }

        @Override
        public boolean isAvailable() {
            return running;
        }
    }

    /** A minimal JPEG: SOI, an APP0 segment, a baseline frame header with these edges, then filler. */
    private static byte[] jpeg(int width, int height, int bytes) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(0xff);
        out.write(0xd8);
        out.write(0xff);
        out.write(0xe0);
        out.write(0x00);
        out.write(0x10);
        for (int i = 0; i < 14; i++) {
            out.write(0);
        }
        out.write(0xff);
        out.write(0xc0);
        out.write(0x00);
        out.write(0x11);
        out.write(0x08);
        out.write((height >> 8) & 0xff);
        out.write(height & 0xff);
        out.write((width >> 8) & 0xff);
        out.write(width & 0xff);
        out.write(0x03);
        for (int i = 0; i < 9; i++) {
            out.write(0);
        }
        for (int i = out.size(); i < bytes; i++) {
            out.write(0x20);
        }
        return out.toByteArray();
    }

    private static void deleteTree(File file) {
        if (file == null || !file.exists()) {
            return;
        }
        File[] children = file.listFiles();
        if (children != null) {
            for (File child : children) {
                deleteTree(child);
            }
        }
        file.delete();
    }

    private static IdentityVault phone() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
            generator.initialize(new ECGenParameterSpec("secp256r1"));
            return new IdentityVault(generator.generateKeyPair());
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
    }

    private static void clear(String namespace) {
        for (String name : new String[]{"sidle.state." + namespace, "sidle.vault." + namespace}) {
            context().getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit();
        }
    }

    private static Context context() {
        return RuntimeEnvironment.getApplication();
    }
}
