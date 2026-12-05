package com.agy.root;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.util.Log;

import com.agy.ui.RootConfirmActivity;

import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * User-confirmation gate for dangerous root commands.
 *
 * {@link #request(Context, String, String)} is called on a gateway worker
 * thread: it posts a high-priority notification, opens
 * {@link RootConfirmActivity} showing the full command, and blocks until
 * the user decides or {@link #TIMEOUT_MS} elapses. Requests are serialized
 * on a lock so the user never faces two dialogs at once; each request's
 * 60-second window starts when it is actually presented.
 *
 * The gateway server dispatches each connection on its own pooled thread,
 * so blocking here does not stall other gateway commands.
 */
public final class RootConfirm {

    private static final String TAG = "RootConfirm";
    private static final String CHANNEL_ID = "agy_root_confirm";
    private static final int NOTIFICATION_ID = 7720;

    public static final long TIMEOUT_MS = 60_000L;

    public static final int ALLOWED = 1;
    public static final int REJECTED = 2;
    public static final int TIMED_OUT = 3;

    private static final Object LOCK = new Object();
    private static Pending pending;

    /** One in-flight confirmation, read by RootConfirmActivity. */
    public static final class Pending {
        public final String id;
        public final String cmd;
        public final String reason;
        public final long deadlineMs;
        final CountDownLatch latch = new CountDownLatch(1);
        volatile boolean decided;
        volatile boolean allowed;

        Pending(String id, String cmd, String reason) {
            this.id = id;
            this.cmd = cmd;
            this.reason = reason;
            this.deadlineMs = System.currentTimeMillis() + TIMEOUT_MS;
        }
    }

    private RootConfirm() {
    }

    /**
     * Blocks until the user allows, rejects, or the timeout passes.
     * Returns {@link #ALLOWED}, {@link #REJECTED}, or {@link #TIMED_OUT}.
     */
    public static int request(Context context, String cmd, String reason) {
        Context ctx = context.getApplicationContext();
        synchronized (LOCK) {
            Pending p = new Pending(UUID.randomUUID().toString(), cmd, reason);
            pending = p;
            try {
                postNotification(ctx, p);
                launchActivity(ctx, p);
                boolean decided = p.latch.await(TIMEOUT_MS, TimeUnit.MILLISECONDS);
                if (!decided) {
                    return TIMED_OUT;
                }
                return p.allowed ? ALLOWED : REJECTED;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return REJECTED;
            } finally {
                cancelNotification(ctx);
                if (pending == p) {
                    pending = null;
                }
            }
        }
    }

    /** Called by RootConfirmActivity when the user taps a button. */
    public static void resolve(String id, boolean allowed) {
        Pending p = pending;
        if (p != null && p.id.equals(id) && !p.decided) {
            p.allowed = allowed;
            p.decided = true;
            p.latch.countDown();
        }
    }

    /** The pending request with this id, or null when it already ended. */
    public static Pending pendingFor(String id) {
        Pending p = pending;
        return (p != null && p.id.equals(id)) ? p : null;
    }

    // ------------------------------------------------------------------

    private static Intent confirmIntent(Context ctx, Pending p) {
        Intent intent = new Intent(ctx, RootConfirmActivity.class);
        intent.putExtra(RootConfirmActivity.EXTRA_REQUEST_ID, p.id);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_CLEAR_TOP
                | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        return intent;
    }

    private static void launchActivity(Context ctx, Pending p) {
        try {
            ctx.startActivity(confirmIntent(ctx, p));
        } catch (Exception e) {
            // Background activity starts can be refused; the notification's
            // full-screen intent is the fallback path.
            Log.w(TAG, "confirm activity launch refused: " + e.getMessage());
        }
    }

    private static void postNotification(Context ctx, Pending p) {
        try {
            NotificationManager nm = (NotificationManager)
                    ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) {
                return;
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                NotificationChannel channel = new NotificationChannel(
                        CHANNEL_ID, "Root 危险命令确认",
                        NotificationManager.IMPORTANCE_HIGH);
                channel.setDescription("Root 模式下危险命令执行前的用户确认");
                nm.createNotificationChannel(channel);
            }
            PendingIntent pi = PendingIntent.getActivity(
                    ctx, 7721, confirmIntent(ctx, p),
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            Notification.Builder builder = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    ? new Notification.Builder(ctx, CHANNEL_ID)
                    : new Notification.Builder(ctx);
            Notification notification = builder
                    .setSmallIcon(android.R.drawable.ic_dialog_alert)
                    .setContentTitle("危险命令待确认")
                    .setContentText(p.reason + " — 点击查看并决定是否执行")
                    .setStyle(new Notification.BigTextStyle()
                            .bigText(p.reason + "\n\n" + p.cmd))
                    .setContentIntent(pi)
                    .setFullScreenIntent(pi, true)
                    .setOngoing(true)
                    .setAutoCancel(false)
                    .setCategory(Notification.CATEGORY_CALL)
                    .setPriority(Notification.PRIORITY_MAX)
                    .build();
            nm.notify(NOTIFICATION_ID, notification);
        } catch (Exception e) {
            Log.w(TAG, "confirm notification failed: " + e.getMessage());
        }
    }

    private static void cancelNotification(Context ctx) {
        try {
            NotificationManager nm = (NotificationManager)
                    ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                nm.cancel(NOTIFICATION_ID);
            }
        } catch (Exception ignored) {
        }
    }
}
