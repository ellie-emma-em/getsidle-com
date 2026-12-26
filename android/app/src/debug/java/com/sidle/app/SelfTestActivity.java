package com.sidle.app;

import android.app.Activity;
import android.os.Bundle;

/**
 * Runs {@link SelfTest} and draws nothing.
 *
 * <p>Started by {@code selftest.sh} with {@code am start}, it works on a background thread so the
 * main looper stays free for the controllers' tick, and it writes every result to the log under the
 * app's own tag. Debug builds only: this activity is not in the release APK, and neither are the
 * JPEGs it reads.
 */
public final class SelfTestActivity extends Activity {

    private Thread worker;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        worker = new Thread(new Runnable() {
            @Override
            public void run() {
                SelfTest.runAll(SelfTestActivity.this);
            }
        }, "selftest");
        worker.start();
    }

    @Override
    protected void onDestroy() {
        if (worker != null) {
            worker.interrupt();
        }
        super.onDestroy();
    }
}
