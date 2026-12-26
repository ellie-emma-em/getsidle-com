package com.sidle.app;

import android.app.Application;
import android.content.Context;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Process-wide dependencies. No network services or accounts are created. */
public final class SidleApp extends Application {
    private static final String TAG = "Sidle";
    private static final String CRASH_FILE = "last-crash.txt";
    private static final long MAX_CRASH_BYTES = 16 * 1024L;

    private static SidleApp instance;

    private IdentityVault vault;
    private LocalStore store;
    private MeshController controller;
    private String fatalError;

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        installCrashRecorder();
        try {
            vault = IdentityVault.load(this);
            store = new LocalStore(this, vault);
            controller = new MeshController(this, vault, store);
        } catch (Throwable failure) {
            String message = failure.getMessage() == null
                    ? failure.getClass().getSimpleName() : failure.getMessage();
            Throwable cause = failure.getCause();
            fatalError = cause == null
                    ? message
                    : message + "\n\nUnderlying: " + IdentityVault.describe(cause);
            Log.e(TAG, "Sidle initialization failed", failure);
        }
    }

    /**
     * Keeps the reason the process died. Without it, a crash looks exactly like Nearby mode
     * switching itself off: the activity comes back with the switch off and no explanation.
     */
    private void installCrashRecorder() {
        final Thread.UncaughtExceptionHandler previous =
                Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
            @Override
            public void uncaughtException(Thread thread, Throwable failure) {
                try {
                    Log.e(TAG, "Uncaught exception on " + thread.getName(), failure);
                    recordCrash(thread, failure);
                } catch (Throwable ignored) {
                    // Never mask the original failure.
                }
                if (previous != null) {
                    previous.uncaughtException(thread, failure);
                }
            }
        });
    }

    private void recordCrash(Thread thread, Throwable failure) {
        StringWriter text = new StringWriter();
        PrintWriter printer = new PrintWriter(text);
        printer.println(new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
                .format(new Date()));
        printer.println("Thread: " + thread.getName());
        failure.printStackTrace(printer);
        printer.flush();
        byte[] bytes = text.toString().getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_CRASH_BYTES) {
            return;
        }
        File target = new File(getFilesDir(), CRASH_FILE);
        FileOutputStream out = null;
        try {
            out = new FileOutputStream(target, false);
            out.write(bytes);
        } catch (IOException ignored) {
            // Nothing to do: the log line above still reaches logcat.
        } finally {
            if (out != null) {
                try {
                    out.close();
                } catch (IOException ignored) {
                }
            }
        }
    }

    /** Last recorded crash, or null. Shown in the diagnostics card so it needs no adb. */
    public static String readCrashLog(Context context) {
        if (context == null) {
            return null;
        }
        File file = new File(context.getApplicationContext().getFilesDir(), CRASH_FILE);
        if (!file.isFile() || file.length() == 0L) {
            return null;
        }
        InputStream in = null;
        try {
            in = new FileInputStream(file);
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            byte[] chunk = new byte[4096];
            int read;
            while ((read = in.read(chunk)) > 0) {
                buffer.write(chunk, 0, read);
            }
            String text = buffer.toString("UTF-8");
            return text.length() > 4000 ? text.substring(0, 4000) : text;
        } catch (IOException unreadable) {
            return null;
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (IOException ignored) {
                }
            }
        }
    }

    public static void clearCrashLog(Context context) {
        if (context == null) {
            return;
        }
        File file = new File(context.getApplicationContext().getFilesDir(), CRASH_FILE);
        if (file.isFile()) {
            //noinspection ResultOfMethodCallIgnored
            file.delete();
        }
    }

    public static SidleApp get(Context context) {
        return (SidleApp) context.getApplicationContext();
    }

    public IdentityVault vault() {
        return vault;
    }

    public LocalStore store() {
        return store;
    }

    public MeshController controller() {
        return controller;
    }

    public String fatalError() {
        return fatalError;
    }
}
