package com.sidle.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;

/**
 * The notification: a service that says what it is doing, and a channel that cannot shout.
 *
 * <p>Nearby is the low-importance channel on purpose — a mesh that pings every ten seconds would be
 * deleted within a day — and the ongoing notification is what Android requires for a foreground
 * service. Both are checkable on the JVM, so a channel renamed by accident or a notification built
 * without its stop action would be caught before it was installed.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public final class NotificationHelperTest {

    private Context app() {
        return org.robolectric.RuntimeEnvironment.getApplication();
    }

    private NotificationManager manager() {
        return (NotificationManager) app().getSystemService(Context.NOTIFICATION_SERVICE);
    }

    @Test
    public void theChannelsExistAndNearbyStaysQuiet() {
        NotificationHelper.createChannels(app());
        NotificationChannel nearby = manager().getNotificationChannel(NotificationHelper.CHANNEL_NEARBY);
        NotificationChannel messages =
                manager().getNotificationChannel(NotificationHelper.CHANNEL_MESSAGES);
        assertNotNull(nearby);
        assertNotNull(messages);
        assertEquals(NotificationManager.IMPORTANCE_LOW, nearby.getImportance());
        assertEquals(NotificationManager.IMPORTANCE_DEFAULT, messages.getImportance());
        assertTrue(messages.canShowBadge());
    }

    @Test
    public void creatingTheChannelsTwiceIsHarmless() {
        NotificationHelper.createChannels(app());
        NotificationHelper.createChannels(app());
        assertEquals(2, Shadows.shadowOf(manager()).getNotificationChannels().size());
    }

    @Test
    public void theOngoingNotificationSaysWhatTheServiceIsDoing() {
        NotificationHelper.createChannels(app());
        Notification notification = NotificationHelper.ongoing(app(), "3 nearby · relaying");
        assertEquals("3 nearby · relaying",
                String.valueOf(notification.extras.getCharSequence(Notification.EXTRA_TEXT)));
        assertEquals(NotificationHelper.CHANNEL_NEARBY, notification.getChannelId());
        assertTrue((notification.flags & Notification.FLAG_ONGOING_EVENT) != 0);
        assertTrue((notification.flags & Notification.FLAG_ONLY_ALERT_ONCE) != 0);
        assertEquals(Notification.CATEGORY_SERVICE, notification.category);
        assertEquals(1, notification.actions.length);
    }

    @Test
    public void aNotificationWithoutAStatusFallsBackToTheDefaultWords() {
        NotificationHelper.createChannels(app());
        Notification notification = NotificationHelper.ongoing(app(), null);
        assertEquals(app().getString(R.string.notification_text),
                String.valueOf(notification.extras.getCharSequence(Notification.EXTRA_TEXT)));
    }
}
