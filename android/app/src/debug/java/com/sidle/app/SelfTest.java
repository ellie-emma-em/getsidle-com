package com.sidle.app;

import android.content.Context;
import android.graphics.BitmapFactory;
import android.util.Base64;
import android.util.Log;

import com.sidle.protocol.core.PeerProfile;
import com.sidle.protocol.core.PhotoMeta;
import com.sidle.protocol.core.Time;

import org.json.JSONArray;
import org.json.JSONObject;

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
 * unwraps, that a real camera JPEG becomes a portrait this mesh will carry, and that the store
 * written by an older release still reads. Those need {@code AndroidKeyStore}, {@code BitmapFactory}
 * and {@code SharedPreferences}, so they run here, on a device or an emulator, driven by
 * {@code selftest.sh}.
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
        test.run("store-reads-an-old-blob", new Case() {
            @Override
            public void run() throws Exception {
                test.storeLegacy();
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
                        System.currentTimeMillis(), true));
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

    private void storeLegacy() throws Exception {
        String namespace = "selftest.store.legacy";
        clear(namespace);
        IdentityVault vault = IdentityVault.load(context, namespace);
        JSONObject old = new JSONObject();
        old.put("version", 5);
        old.put("interests", new JSONArray().put("tea"));
        byte[] payload = vault.encryptLocal(old.toString().getBytes(StandardCharsets.UTF_8));
        check(context.getSharedPreferences("sidle.state." + namespace, Context.MODE_PRIVATE)
                        .edit()
                        .putString("state.blob", Base64.encodeToString(payload, Base64.NO_WRAP))
                        .commit(),
                "the older blob was written");
        LocalStore store = new LocalStore(context, vault, namespace);
        check(store.interests().contains("tea"), "a blob without the newer keys still reads");
        check(store.photoCount() == 0 && store.groups().isEmpty(),
                "the lists an older release did not write start empty");
        store.addInterest("coffee");
        LocalStore reloaded = new LocalStore(context, vault, namespace);
        check(reloaded.interests().contains("coffee") && reloaded.interests().contains("tea"),
                "the next save keeps the old data and adds the new");
        String saved = new String(vault.decryptLocal(Base64.decode(
                context.getSharedPreferences("sidle.state." + namespace, Context.MODE_PRIVATE)
                        .getString("state.blob", ""), Base64.NO_WRAP)),
                StandardCharsets.UTF_8);
        JSONObject rewritten = new JSONObject(saved);
        check(rewritten.optInt("version", -1) == 7,
                "and stamps the current version, found " + rewritten.optInt("version", -1));
        check(rewritten.has("photos") && rewritten.has("affinity"),
                "and writes the lists this release added");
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
     * A room is announced, heard, and walked into.
     *
     * <p>This is the whole shape of a room on two phones: one makes it and says so to whoever is in
     * range, the other sees a line in a list it did not get invited to, joins without asking anybody,
     * and the room counts two. Then the joiner speaks and the founder reads it, unsealed, because a
     * room is a channel at any number of people. Nothing here is sealed: if it were, the second
     * phone would have needed a key it was never given.
     */
    private void roomBetweenTwoPhones() throws Exception {
        TwoPhones phones = new TwoPhones("room");
        try {
            check(phones.one.start() && phones.two.start(), "both phones start");
            phones.pump(4);
            check(phones.one.displayName(phones.twoHash()) != null
                            || phones.two.displayName(phones.oneHash()) != null,
                    "the two phones found each other first");
            String roomId = phones.one.createRoom("Testroom");
            phones.pump(4);
            List<com.sidle.protocol.core.RoomDirectory.Entry> offered =
                    phones.two.availableRooms();
            check(offered.size() == 1, "one room was heard, saw " + offered.size());
            check("Testroom".equals(offered.get(0).name()),
                    "and it is the room that was made, saw " + offered.get(0).name());
            check(roomId.equals(offered.get(0).id()), "under the id it was made with");
            check(phones.oneHash().equals(offered.get(0).fromId()),
                    "announced by the phone that holds it");
            check(phones.two.room(roomId) == null,
                    "the phone that heard it does not hold it yet, and was never asked");
            phones.two.joinRoom(offered.get(0).id(), offered.get(0).name(), offered.get(0).fromId());
            phones.pump(4);
            check(phones.two.room(roomId) != null, "the joiner holds the room now");
            check(phones.one.room(roomId).joinedIds().size() == 2,
                    "the founder counts two, saw " + phones.one.room(roomId).joinedIds().size());
            check(!phones.two.room(roomId).chat().sealed(),
                    "a room of two is still a channel, not a private chat");
            check(!phones.one.room(roomId).chat().sealed(),
                    "on both sides of the same room");
            check(phones.two.availableRooms().isEmpty(),
                    "and a room this phone is in is no longer offered to it");
            phones.two.sendRoomMessage(roomId, "hello from the outside");
            phones.pump(4);
            check(saidIn(phones.one.roomMessages(roomId), "hello from the outside"),
                    "the founder read what the joiner said, with no key between them");
            // Leaving is as free as joining: no permission, and the room keeps going. A departure is
            // told to the room it leaves -- unlike a block, which is never announced -- so the founder
            // stops counting a phone that is no longer there.
            phones.two.leaveRoom(roomId);
            phones.pump(3);
            check(!phones.two.room(roomId).isMember(phones.twoHash()),
                    "the phone that left is out of it");
            check(phones.one.room(roomId).joinedIds().size() == 1,
                    "and the founder was told, so the count came back to one");
            check(phones.one.room(roomId).isMember(phones.oneHash()),
                    "the room still exists with the phone that made it");
            // The room this phone left is still in its own list, so it is not offered again in range:
            // it walks back in from the room it kept, in one tap, and nobody is asked either way.
            check(phones.two.availableRooms().isEmpty(),
                    "a room this phone already knows is not offered to it twice");
            phones.two.joinRoom(roomId, phones.two.room(roomId).title(), null);
            phones.pump(4);
            check(phones.two.room(roomId).isMember(phones.twoHash()), "the phone is back in it");
            check(phones.one.room(roomId).joinedIds().size() == 2,
                    "and the founder counts two again");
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
