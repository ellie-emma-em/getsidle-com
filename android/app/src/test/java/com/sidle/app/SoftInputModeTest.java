package com.sidle.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/**
 * The manifest is the only place the keyboard can be asked for as an inset.
 *
 * <p>The bug this pins: the message field stayed below the keyboard while typing, because a window drawn
 * edge to edge is not resized for it and no activity had asked for `adjustResize`, so the keyboard was
 * reported to nobody. `SafeArea` already moves the content when it hears about the keyboard; this test
 * makes sure it is told.
 */
public final class SoftInputModeTest {

    private static String manifest() throws IOException {
        File file = new File("src/main/AndroidManifest.xml");
        if (!file.isFile()) {
            file = new File("app/src/main/AndroidManifest.xml");
        }
        assertTrue("manifest not found from " + new File(".").getAbsolutePath(), file.isFile());
        InputStream in = new FileInputStream(file);
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            int read = in.read(buffer);
            while (read > 0) {
                out.write(buffer, 0, read);
                read = in.read(buffer);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        } finally {
            in.close();
        }
    }

    private static String activity(String manifest, String name) {
        int start = manifest.indexOf("android:name=\".", 0);
        while (start >= 0) {
            int end = manifest.indexOf("/>", start);
            int close = manifest.indexOf("</activity>", start);
            if (end < 0) {
                end = close;
            }
            if (end < 0) {
                return "";
            }
            String block = manifest.substring(start, end);
            if (block.contains("android:name=\"" + name + "\"")) {
                return block;
            }
            start = manifest.indexOf("android:name=\".", end);
        }
        return "";
    }

    @Test
    public void everyActivityThatHasATextFieldAsksForResize() throws IOException {
        String manifest = manifest();
        assertTrue("MainActivity must ask for adjustResize",
                activity(manifest, ".MainActivity").contains("adjustResize"));
        assertTrue("ChatActivity must ask for adjustResize",
                activity(manifest, ".ChatActivity").contains("adjustResize"));
    }

    @Test
    public void theKeyboardIsTheOnlyReasonForTheFlag() throws IOException {
        String manifest = manifest();
        int from = 0;
        int count = 0;
        while (true) {
            int at = manifest.indexOf("windowSoftInputMode=", from);
            if (at < 0) {
                break;
            }
            count++;
            from = at + 1;
        }
        assertEquals("two activities, two declarations", 2, count);
    }
}
