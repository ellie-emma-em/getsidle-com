package com.sidle.app;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import android.content.Context;

import com.sidle.protocol.core.Cell;
import com.sidle.protocol.core.FloodPolicy;
import com.sidle.protocol.core.PhotoChunk;
import com.sidle.protocol.core.PhotoMeta;
import com.sidle.protocol.core.PhotoRequest;
import com.sidle.protocol.core.Time;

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

/** Portrait consent, announced digests, transfer expiry and user-visible piece counts. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public final class PhotoConsentTest {

    @Test
    public void anOwnerCannotSendWithoutARequest() throws Exception {
        Phones phones = new Phones("unsolicited");
        try {
            phones.announcePhoto();
            assertThrows(IllegalStateException.class,
                    () -> phones.one.sendPhotoTo(phones.twoHash()));
            phones.pump(4);
            assertNull(phones.two.photoOf(phones.oneHash()));
            assertFalse(phones.storeTwo.hasPhoto(phones.photoDigest));
        } finally {
            phones.close();
        }
    }

    @Test
    public void aRequestedPhotoReportsPiecesAndThenArrives() throws Exception {
        Phones phones = new Phones("requested");
        try {
            phones.announcePhoto();
            phones.two.requestPhoto(phones.oneHash());
            phones.pump(4);
            assertTrue(phones.one.photoRequestPending(phones.twoHash()));

            phones.one.sendPhotoTo(phones.twoHash());
            phones.pump(1);
            int arrived = phones.two.photoIncomingPieces(phones.oneHash());
            int total = phones.two.photoIncomingTotal(phones.oneHash());
            assertTrue("the first radio round leaves a partial transfer", arrived > 0);
            assertTrue("the count is pieces, not a percentage", arrived < total);
            assertEquals(PhotoChunk.plan(phones.photo).size(), total);

            phones.pump(24);
            assertArrayEquals(phones.photo, phones.two.photoOf(phones.oneHash()));
            assertEquals(0, phones.two.photoIncomingTotal(phones.oneHash()));
        } finally {
            phones.close();
        }
    }

    @Test
    public void unrequestedAndWrongDigestPiecesAreNotStored() throws Exception {
        Phones phones = new Phones("digest-policy");
        try {
            phones.announcePhoto();
            phones.sendRawPhoto(phones.photo);
            assertFalse("no request means no accepted transfer",
                    phones.storeTwo.hasPhoto(phones.photoDigest));
            assertEquals(0, phones.two.photoIncomingTotal(phones.oneHash()));

            phones.two.requestPhoto(phones.oneHash());
            phones.pump(4);
            byte[] other = jpeg(320, 300, 11_000, 0x51);
            String otherDigest = PhotoMeta.digestOf(other);
            phones.sendRawPhoto(other);
            assertFalse("a different digest cannot complete under the requested name",
                    phones.storeTwo.hasPhoto(otherDigest));

            phones.one.sendPhotoTo(phones.twoHash());
            phones.pump(24);
            assertArrayEquals("a wrong-digest attempt does not poison the real request",
                    phones.photo, phones.two.photoOf(phones.oneHash()));
        } finally {
            phones.close();
        }
    }

    @Test
    public void anExpiredRequestCannotBeAnsweredOrReceivePieces() throws Exception {
        Phones phones = new Phones("expired-request");
        try {
            phones.announcePhoto();
            phones.two.requestPhoto(phones.oneHash());
            phones.pump(4);
            phones.clock.now += PhotoRequest.EXPIRY_MILLIS;

            assertFalse(phones.one.photoRequestPending(phones.twoHash()));
            assertThrows(IllegalStateException.class,
                    () -> phones.one.sendPhotoTo(phones.twoHash()));
            phones.sendRawPhoto(phones.photo);
            assertFalse(phones.storeTwo.hasPhoto(phones.photoDigest));
            assertNull(phones.two.photoOf(phones.oneHash()));
        } finally {
            phones.close();
        }
    }

    private static final class Phones {
        final Context context = RuntimeEnvironment.getApplication();
        final String label;
        final MutableClock clock = new MutableClock();
        final IdentityVault vaultOne = phone();
        final IdentityVault vaultTwo = phone();
        final LocalStore storeOne;
        final LocalStore storeTwo;
        final MeshController one;
        final MeshController two;
        final byte[] photo = jpeg(400, 400, 18_000, 0x20);
        final String photoDigest = PhotoMeta.digestOf(photo);
        final File photoRoot;

        Phones(String label) throws Exception {
            this.label = label;
            clear(label + ".one");
            clear(label + ".two");
            storeOne = new LocalStore(context, vaultOne, label + ".one");
            storeTwo = new LocalStore(context, vaultTwo, label + ".two");
            photoRoot = new File(context.getCacheDir(), "photo-consent/" + label);
            deleteTree(photoRoot);
            one = new MeshController(context, vaultOne, storeOne, radios(), clock,
                    new PhotoFiles(new File(photoRoot, "one")));
            two = new MeshController(context, vaultTwo, storeTwo, radios(), clock,
                    new PhotoFiles(new File(photoRoot, "two")));
            assertTrue(one.start());
            assertTrue(two.start());
        }

        void announcePhoto() throws Exception {
            pump(4);
            one.setMyName("Owner");
            two.setMyName("Requester");
            clock.now++;
            one.setMyPhoto(photo);
            pump(6);
            assertEquals(photoDigest, storeTwo.profile(oneHash()).photoDigest());
        }

        String oneHash() {
            return vaultOne.identityHash();
        }

        String twoHash() {
            return vaultTwo.identityHash();
        }

        void pump(int rounds) {
            for (int i = 0; i < rounds; i++) {
                deliver(one, two);
                deliver(two, one);
            }
        }

        void sendRawPhoto(byte[] bytes) throws Exception {
            for (PhotoChunk piece : PhotoChunk.plan(bytes)) {
                String wire = CryptoBox.seal(piece.encode(), vaultTwo.publicKeyBytes(), vaultTwo.kemPublicKeyBytes(),
                        vaultOne, clock.nowMillis()).toWire();
                two.onRemoteFrame("E|" + FloodPolicy.MAX_HOPS + "|" + wire, -50);
            }
        }

        private void deliver(MeshController from, MeshController to) {
            for (String frame : from.localFrames()) {
                to.onRemoteFrame(frame, -50);
            }
        }

        private MeshRadioFactory radios() {
            return callback -> new LoopbackRadio();
        }

        private void clear(String namespace) {
            for (String name : new String[]{"sidle.state." + namespace, "sidle.vault." + namespace}) {
                context.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit();
            }
        }

        void close() {
            one.stop();
            two.stop();
            deleteTree(photoRoot);
            clear(label + ".one");
            clear(label + ".two");
        }
    }

    private static final class MutableClock implements Time {
        long now = 1_700_000_000_000L;

        @Override
        public long nowMillis() {
            return now;
        }
    }

    /** Minimal radio seam; frames are handed between controllers explicitly by the harness. */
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

    private static IdentityVault phone() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
            generator.initialize(new ECGenParameterSpec("secp256r1"));
            return new IdentityVault(generator.generateKeyPair());
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
    }

    /** A minimal JPEG accepted by PhotoMeta: SOI, APP0, a baseline frame header, then filler. */
    private static byte[] jpeg(int width, int height, int bytes, int filler) {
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
            out.write(filler);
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
}
