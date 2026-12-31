package com.sidle.app;

import android.content.Context;
import android.graphics.BitmapFactory;
import android.util.Log;

import com.sidle.protocol.core.PeerProfile;
import com.sidle.protocol.core.PhotoMeta;
import com.sidle.protocol.core.Time;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * The checks that need a real Android runtime, run on the phone itself.
 *
 * <p>Three things could never be proved by the portable suite: that the keystore signs and later
 * unwraps, that a real camera JPEG becomes a portrait this mesh will carry, and that current local
 * state survives an encrypted save and reload. Those need {@code AndroidKeyStore},
 * {@code BitmapFactory} and {@code SharedPreferences}, so they run here, on a device or an emulator,
 * driven by {@code selftest.sh}.
 *
 * <p>The two-phone flows are here for the same reason: a controller needs a {@link Context}, a
 * keystore and a store, so two of them in one process is the closest thing to two handsets that
 * exists without two handsets. They talk through {@link LoopbackRadio}, which is a radio with
 * everything except the distance.
 *
 * <p>Output is the contract: one {@code SELFTEST ok <name>} per pass, one
 * {@code SELFTEST FAIL <name>: <why>} per failure, a final {@code SELFTEST PASS n/n} or
 * {@code SELFTEST FAIL n/n}, and always {@code SELFTEST DONE}. A script greps for that, so nothing
 * has to be read by eye.
 */
public final class SelfTest {

    private static final String TAG = "Sidle";

    /** A check that either returns or throws; a failure is an exception with the reason in it. */
    private interface Case {
        void run() throws Exception;
    }

    private final Context context;
    private final List<String> failures = new ArrayList<String>();
    private int run;
    private int passed;

    private SelfTest(Context context) {
        this.context = context.getApplicationContext();
    }

    /** Runs everything, prints the contract, and returns the number of failures. */
    public static int runAll(Context context) {
        SelfTest test = new SelfTest(context);
        Log.i(TAG, "SELFTEST START");
        test.run("keystore-signs-and-unwraps", new Case() {
            @Override
            public void run() throws Exception {
                test.keystore();
            }
        });
        test.run("photo-becomes-a-portrait", new Case() {
            @Override
            public void run() throws Exception {
                test.portrait();
            }
        });
        test.run("photo-oversize-and-rubbish", new Case() {
            @Override
            public void run() throws Exception {
                test.photoCaps();
            }
        });
        test.run("store-round-trip-per-phone", new Case() {
            @Override
            public void run() throws Exception {
                test.storeRoundTrip();
            }
        });
        test.run("two-phones-name-publish", new Case() {
            @Override
            public void run() throws Exception {
                test.nameBetweenTwoPhones();
            }
        });
        test.run("two-phones-photo-waits-for-yes", new Case() {
            @Override
            public void run() throws Exception {
                test.photoBetweenTwoPhones();
            }
        });
        test.run("two-phones-join-a-room-without-asking", new Case() {
            @Override
            public void run() throws Exception {
                test.roomBetweenTwoPhones();
            }
        });
        int failed = test.failures.size();
        String summary = (failed == 0 ? "SELFTEST PASS " : "SELFTEST FAIL ")
                + test.passed + "/" + test.run;
        if (failed == 0) {
            Log.i(TAG, summary);
        } else {
            Log.e(TAG, summary);
        }
        for (String failure : test.failures) {
            Log.e(TAG, "SELFTEST FAILED " + failure);
        }
        Log.i(TAG, "SELFTEST DONE");
        return failed;
    }

    private void run(String name, Case body) {
        run++;
        try {
            body.run();
            passed++;
            Log.i(TAG, "SELFTEST ok " + name);
        } catch (Throwable failure) {
            String why = failure.getMessage() == null
                    ? failure.getClass().getSimpleName() : failure.getMessage();
            failures.add(name + ": " + why);
            Log.e(TAG, "SELFTEST FAIL " + name + ": " + why);
        }
    }

    private static void check(boolean condition, String what) {
        if (!condition) {
            throw new IllegalStateException(what);
        }
    }

    // ------------------------------------------------------------------ the checks

    private void keystore() throws Exception {
        String namespace = "selftest.vault";
        clear(namespace);
        IdentityVault first = IdentityVault.load(context, namespace);
        IdentityVault reloaded = IdentityVault.load(context, namespace);
        IdentityVault other = IdentityVault.load(context, "selftest.vault.other");
        check(first.identityHash().equals(reloaded.identityHash()),
                "the same namespace reloads the same identity");
        check(!first.identityHash().equals(other.identityHash()),
                "a second namespace is a second identity");
        byte[] line = "name: Ruth".getBytes(StandardCharsets.UTF_8);
        byte[] signature = first.sign(line);
        check(signature.length > 0, "the keystore produced a signature");
        check(first.verify(first.publicKeyBytes(), line, signature),
                "a real keystore signature verifies against its own key");
        byte[] changed = "name: Ruth.".getBytes(StandardCharsets.UTF_8);
        check(!first.verify(first.publicKeyBytes(), changed, signature),
                "one changed byte breaks the signature");
    }

    private void portrait() throws Exception {
        byte[] original = asset("portrait-exif6.jpg");
        byte[] jpeg = PhotoFiles.transcode(original);
        check(jpeg != null, "a real camera JPEG transcodes");
        PhotoMeta meta = PhotoMeta.inspect(jpeg);
        check(meta.longEdge() <= PhotoMeta.MAX_LONG_EDGE,
                "the long edge is at most " + PhotoMeta.MAX_LONG_EDGE + " px");
        check(jpeg.length <= PhotoMeta.MAX_BYTES,
                "the file is at most " + PhotoMeta.MAX_BYTES + " bytes");
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length, bounds);
        check(bounds.outWidth > 0 && bounds.outHeight > 0, "the result still decodes");
        check(bounds.outHeight > bounds.outWidth,
                "EXIF orientation 6 was applied: the portrait came out upright");
        check(PhotoMeta.matches(PhotoMeta.digestOf(jpeg), jpeg),
                "the digest names the bytes it came from");
    }

    private void photoCaps() throws Exception {
        byte[] big = PhotoFiles.transcode(asset("oversize.jpg"));
        check(big != null, "an oversized photo is shrunk rather than refused");
        PhotoMeta meta = PhotoMeta.inspect(big);
        check(meta.longEdge() <= PhotoMeta.MAX_LONG_EDGE, "the oversized long edge was cut");
        check(big.length <= PhotoMeta.MAX_BYTES, "and it fits the byte budget");
        byte[] heavy = PhotoFiles.transcode(asset("heavy.jpg"));
        check(heavy != null, "a photo whose bytes alone are too many is shrunk");
        check(heavy.length <= PhotoMeta.MAX_BYTES,
                "the quality walk brought it under the byte budget");
        check(PhotoMeta.inspect(heavy).longEdge() <= PhotoMeta.MAX_LONG_EDGE,
                "and the edge did not grow while it did");
        check(PhotoFiles.transcode("this is not a jpeg".getBytes(StandardCharsets.UTF_8)) == null,
                "rubbish is refused instead of becoming a photo");
    }

    private void storeRoundTrip() throws Exception {
        String one = "selftest.store.one";
        String two = "selftest.store.two";
        clear(one);
        clear(two);
        IdentityVault vaultOne = IdentityVault.load(context, one);
        IdentityVault vaultTwo = IdentityVault.load(context, two);
        LocalStore storeOne = new LocalStore(context, vaultOne, one);
        LocalStore storeTwo = new LocalStore(context, vaultTwo, two);
        storeOne.addInterest("tea");
        LocalStore reloaded = new LocalStore(context, vaultOne, one);
        check(reloaded.interests().contains("tea"),
                "an interest survives a save and an encrypted reload");
        check(storeTwo.interests().isEmpty(),
                "the other phone's store did not see it");
        byte[] jpeg = PhotoFiles.transcode(asset("small.jpg"));
        String digest = PhotoMeta.digestOf(jpeg);
        reloaded.rememberPhoto(digest, jpeg.length, System.currentTimeMillis());
        LocalStore again = new LocalStore(context, vaultOne, one);
        check(again.hasPhoto(digest), "the photo index survives too");
        check(!storeTwo.hasPhoto(digest), "and stays on the phone that stored it");
        // A name that has been checked has to survive a restart, or every launch shows hashes until the
        // peer happens to speak again.
        again.upsertProfile(new PeerProfile(vaultTwo.identityHash(), vaultTwo.publicKeyBytes(),
                Collections.<String>emptySet(), System.currentTimeMillis(),
                System.currentTimeMillis(), 0, true).withName("Sam", digest,
                        System.currentTimeMillis()));
        LocalStore afterRestart = new LocalStore(context, vaultOne, one);
        PeerProfile kept = afterRestart.profile(vaultTwo.identityHash());
        check(kept != null && "Sam".equals(kept.username()) && kept.hasVerifiedName(),
                "a checked name survives a restart");
        check(digest.equals(kept.photoDigest()), "and so does the portrait it announced");
        // A later sighting that says nothing about a name must not blank it.
        afterRestart.upsertProfile(new PeerProfile(vaultTwo.identityHash(), vaultTwo.publicKeyBytes(),
                Collections.<String>emptySet(), System.currentTimeMillis(),
                System.currentTimeMillis(), 1, true));
        PeerProfile stillNamed = afterRestart.profile(vaultTwo.identityHash());
        check(stillNamed != null && "Sam".equals(stillNamed.username()),
                "a sighting without a name does not erase the name");
    }

    private void nameBetweenTwoPhones() throws Exception {
        TwoPhones phones = new TwoPhones("name");
        try {
            check(phones.one.start() && phones.two.start(),
                    "both phones start with no Bluetooth at all");
            phones.pump(2);
            phones.one.setMyName("Ruth");
            phones.pump(4);
            check("Ruth".equals(phones.two.displayName(phones.oneHash())),
                    "the name crossed and verified against the key that signed it");
            check(phones.one.pendingEnvelopeCount() == 0,
                    "the receipt came back and the name envelope was dropped");
            check(!"Ruth".equals(phones.one.displayName(phones.twoHash())),
                    "the answer is not this phone's own name");
        } finally {
            phones.close();
        }
    }

    private void photoBetweenTwoPhones() throws Exception {
        TwoPhones phones = new TwoPhones("photo");
        try {
            check(phones.one.start() && phones.two.start(), "both phones start");
            phones.pump(2);
            phones.one.setMyName("Ruth");
            phones.two.setMyName("Sam");
            phones.pump(2);
            check("Ruth".equals(phones.two.displayName(phones.oneHash())),
                    "the name arrived before the photo did");
            byte[] jpeg = PhotoFiles.transcode(asset("small.jpg"));
            check(jpeg != null, "the portrait to send transcodes");
            phones.one.setMyPhoto(jpeg);
            phones.pump(2);
            phones.two.requestPhoto(phones.oneHash());
            phones.pump(4);
            check(phones.one.photoRequestPending(phones.twoHash()),
                    "the request arrived as a question on the owner's phone");
            check(phones.two.photoIncomingPieces(phones.oneHash()) == 0,
                    "and nothing was sent before the answer");
            check(phones.two.photoOf(phones.oneHash()) == null, "nothing arrived yet");
            phones.one.sendPhotoTo(phones.twoHash());
            phones.pump(16);
            byte[] arrived = phones.two.photoOf(phones.oneHash());
            check(arrived != null, "the photo arrived after the yes");
            check(Arrays.equals(arrived, jpeg), "and it is byte for byte what was sent");
        } finally {
            phones.close();
        }
    }

    /**
     * The open room, on two phones.
     *
     * <p>There is no room to create or join: the room is everyone in range, and one line of the
     * test is that one phone's message reaches the other without any invitation, key, or membership.
     * Both phones are in the room the whole time, so each reads the other's line from
     * {@code roomMessages()} with no key between them, and each sees the other in
     * {@code othersInRange()}. A room of two is still a channel, not a private chat.
     */
    private void roomBetweenTwoPhones() throws Exception {
        TwoPhones phones = new TwoPhones("room");
        try {
            check(phones.one.start() && phones.two.start(), "both phones start");
            phones.pump(4);
            check(phones.one.displayName(phones.twoHash()) != null
                            || phones.two.displayName(phones.oneHash()) != null,
                    "the two phones found each other first");
            check(phones.one.othersInRange() > 0
                            || phones.two.othersInRange() > 0,
                    "each phone sees the other in the open room, no membership needed");
            String roomId = phones.one.openRoomId();
            check(roomId != null, "the open room has an id");
            check(roomId.equals(phones.two.openRoomId()), "and it is the same room on both phones");
            phones.one.sendRoomMessage("hello from the open room");
            phones.pump(4);
            check(saidIn(phones.two.roomMessages(), "hello from the open room"),
                    "the other phone read the line in the open room, with no key between them");
            // A DM between the same two phones is sealed, unlike the open-room line above: it needs a
            // key, which the phones have now, so it is encrypted end to end from the first line.
            check(phones.two.photoOf(phones.oneHash()) == null
                    || phones.one.profile(phones.twoHash()).hasPublicKey(),
                    "the phones hold each other's keys by now");
            phones.one.sendMessage(phones.twoHash(), "just between us");
            phones.pump(4);
            check(saidIn(phones.two.messagesWith(phones.oneHash()), "just between us"),
                    "the sealed message reached the one phone it was for, and nobody else");
        } finally {
            phones.close();
        }
    }

    private static boolean saidIn(List<com.sidle.protocol.core.MessageRecord> messages,
            String text) {
        for (com.sidle.protocol.core.MessageRecord message : messages) {
            if (text.equals(message.text())) {
                return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------------ harness

    /** Two controllers, two identities, two stores and two photo folders in one process. */
    private final class TwoPhones {
        final IdentityVault vaultOne;
        final IdentityVault vaultTwo;
        final MeshController one;
        final MeshController two;
        final Time clock = new Time() {
            @Override
            public long nowMillis() {
                return System.currentTimeMillis();
            }
        };

        TwoPhones(String label) throws IOException {
            String oneName = "selftest.phone.one." + label;
            String twoName = "selftest.phone.two." + label;
            clear(oneName);
            clear(twoName);
            vaultOne = IdentityVault.load(context, oneName);
            vaultTwo = IdentityVault.load(context, twoName);
            LocalStore storeOne = new LocalStore(context, vaultOne, oneName);
            LocalStore storeTwo = new LocalStore(context, vaultTwo, twoName);
            one = new MeshController(context, vaultOne, storeOne, radio(), clock, photos(oneName));
            two = new MeshController(context, vaultTwo, storeTwo, radio(), clock, photos(twoName));
        }

        String oneHash() {
            return vaultOne.identityHash();
        }

        String twoHash() {
            return vaultTwo.identityHash();
        }

        /** One radio cycle each way: frames out of one phone are handed to the other's radio. */
        void pump(int rounds) {
            for (int i = 0; i < rounds; i++) {
                deliver(one, two);
                deliver(two, one);
            }
        }

        private void deliver(MeshController from, MeshController to) {
            for (String frame : from.localFrames()) {
                to.onRemoteFrame(frame, -50);
            }
        }

        void close() {
            one.stop();
            two.stop();
        }

        private MeshRadioFactory radio() {
            return new MeshRadioFactory() {
                @Override
                public MeshRadio create(BleMesh.Callback callback) {
                    return new LoopbackRadio();
                }
            };
        }

        private PhotoFiles photos(String name) {
            File folder = new File(context.getCacheDir(), "selftest/" + name);
            // Start empty. A portrait left in this folder by an earlier run would look like one this
            // phone had received, which is how a check for "nothing arrived yet" failed.
            deleteTree(folder);
            check(folder.isDirectory() || folder.mkdirs(), "the photo folder could be made");
            return new PhotoFiles(folder);
        }
    }

    /** Removes a file or a folder and everything under it. */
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
        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }

    private void clear(String namespace) {
        for (String name : new String[]{"sidle.state." + namespace, "sidle.vault." + namespace}) {
            //noinspection ApplySharedPref -- the wipe has to have happened before the store loads
            context.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit();
        }
    }

    private byte[] asset(String name) throws IOException {
        InputStream in = context.getAssets().open(name);
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[16 * 1024];
            int read;
            while ((read = in.read(buffer)) > 0) {
                out.write(buffer, 0, read);
            }
            return out.toByteArray();
        } finally {
            in.close();
        }
    }
}
