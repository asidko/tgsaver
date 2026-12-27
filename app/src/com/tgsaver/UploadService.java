package com.tgsaver;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ClipData;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import android.provider.OpenableColumns;
import android.text.format.Formatter;
import android.webkit.MimeTypeMap;

import org.drinkless.tdlib.TdApi;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.HashMap;
import java.util.HashSet;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Copies shared content to local files and sends it to Saved Messages via TDLib. */
public class UploadService extends Service implements Td.Listener {
    private static final String CH = "upload";
    private static final int NOTIF_PROGRESS = 1, NOTIF_DONE = 2;

    public static void start(Context c, Intent i) {
        if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i); else c.startService(i);
    }

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Object lock = new Object();
    // Everything not yet finished: shares being copied + messages being sent. Service stops at 0.
    private int inFlight, savedCount, failedCount;
    private final HashSet<Long> pending = new HashSet<>();            // temp message ids awaiting upload
    private final HashMap<Integer, long[]> progress = new HashMap<>(); // file id -> {uploaded, total}
    private String lastFailure;
    private int lastStartId;
    private boolean foreground;
    private Td td;
    private NotificationManager nm;
    private PowerManager.WakeLock wake;
    private long lastNotify;

    @Override public IBinder onBind(Intent i) { return null; }

    @Override
    public void onCreate() {
        super.onCreate();
        nm = getSystemService(NotificationManager.class);
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(new NotificationChannel(CH, "Uploads", NotificationManager.IMPORTANCE_LOW));
        }
        td = Td.get(this);
        td.addListener(this);
        wake = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "tgsaver:upload");
        wake.acquire(60 * 60 * 1000L);
    }

    @Override
    public void onDestroy() {
        td.removeListener(this);
        if (wake.isHeld()) wake.release();
        worker.shutdown();
        super.onDestroy();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (!foreground) {
            startForeground(NOTIF_PROGRESS, progressNotif("Preparing…", 0, 0));
            foreground = true;
        }
        lastStartId = startId;
        if (intent == null) { maybeStop(); return START_NOT_STICKY; }
        synchronized (lock) { inFlight++; }
        worker.execute(() -> {
            try { process(intent); }
            catch (Throwable t) { fail(t.toString()); }
            finally { finish(); }
        });
        return START_NOT_STICKY;
    }

    private void process(Intent in) {
        String text = in.getStringExtra("text");
        String subject = in.getStringExtra("subject");
        ClipData clip = in.getClipData();

        long chatId = td.awaitSavedChat(60_000);
        if (chatId == 0) { fail("Not connected / not logged in"); return; }

        String caption = text;
        if (caption != null && subject != null && !caption.contains(subject)) caption = subject + "\n" + caption;

        int n = clip == null ? 0 : clip.getItemCount();
        if (n == 0) {
            if (caption != null) send(chatId, new TdApi.InputMessageText(formatted(caption), null, false));
            return;
        }
        for (int i = 0; i < n; i++) {
            Uri u = clip.getItemAt(i).getUri();
            if (u == null) continue;
            updateNotif("Copying " + (i + 1) + "/" + n + "…", 0, 0);
            File f;
            try { f = "file".equals(u.getScheme()) ? new File(u.getPath()) : copyToCache(u, n == 1 ? in.getStringExtra("mime") : null); }
            catch (Exception e) { fail("Can't read " + u.getLastPathSegment() + ": " + e.getMessage()); continue; }
            String cap = (i == 0 && caption != null && !caption.equals(f.getName())) ? caption : "";
            TdApi.InputDocument doc = new TdApi.InputDocument(new TdApi.InputFileLocal(f.getAbsolutePath()), null, true);
            send(chatId, new TdApi.InputMessageDocument(doc, formatted(cap)));
        }
    }

    private static TdApi.FormattedText formatted(String s) { return new TdApi.FormattedText(s, new TdApi.TextEntity[0]); }

    /** Non-blocking: TDLib returns the temp message first, then UpdateMessageSend{Succeeded,Failed} on the same thread. */
    private void send(long chatId, TdApi.InputMessageContent content) {
        synchronized (lock) { inFlight++; }
        td.send(new TdApi.SendMessage(chatId, null, null, null, null, content), r -> {
            if (r instanceof TdApi.Message) {
                TdApi.Message m = (TdApi.Message) r;
                synchronized (lock) {
                    pending.add(m.id);
                    if (m.content instanceof TdApi.MessageDocument) trackProgress(((TdApi.MessageDocument) m.content).document.document);
                }
            } else {
                fail(r instanceof TdApi.Error ? ((TdApi.Error) r).message : r.toString());
                finish();
            }
        });
    }

    @Override
    public void onUpdate(TdApi.Object o) {
        if (o instanceof TdApi.UpdateMessageSendSucceeded) {
            synchronized (lock) {
                if (!pending.remove(((TdApi.UpdateMessageSendSucceeded) o).oldMessageId)) return;
                savedCount++;
            }
            finish();
        } else if (o instanceof TdApi.UpdateMessageSendFailed) {
            TdApi.UpdateMessageSendFailed u = (TdApi.UpdateMessageSendFailed) o;
            synchronized (lock) { if (!pending.remove(u.oldMessageId)) return; }
            fail(u.error.message);
            finish();
        } else if (o instanceof TdApi.UpdateFile) {
            TdApi.File f = ((TdApi.UpdateFile) o).file;
            long up = 0, total = 0;
            int left;
            synchronized (lock) {
                if (!progress.containsKey(f.id)) return;
                trackProgress(f);
                for (long[] p : progress.values()) { up += p[0]; total += p[1]; }
                left = pending.size();
            }
            long now = System.currentTimeMillis();
            if (now - lastNotify > 500) {
                lastNotify = now;
                updateNotif("Uploading " + left + " file(s) · " + Formatter.formatShortFileSize(this, up)
                        + " / " + Formatter.formatShortFileSize(this, total), up, total);
            }
        }
    }

    private void trackProgress(TdApi.File f) {
        progress.put(f.id, new long[]{f.remote.uploadedSize, Math.max(f.size, f.expectedSize)});
    }

    private void fail(String msg) {
        synchronized (lock) { failedCount++; lastFailure = msg; }
    }

    private void finish() {
        synchronized (lock) { inFlight--; }
        maybeStop();
    }

    // Runs on main, like onStartCommand, so a new share can't slip in between the check and the stop.
    private void maybeStop() { td.runOnMain(this::checkStop); }

    private void checkStop() {
        int saved, failed;
        String why;
        synchronized (lock) {
            if (inFlight > 0) return;
            saved = savedCount; failed = failedCount; why = lastFailure;
            savedCount = 0; failedCount = 0; lastFailure = null;
            progress.clear();
        }
        deleteTree(new File(getCacheDir(), "share"));
        if (saved + failed > 0) {
            String title = failed == 0 ? "Saved to Saved Messages" : "Some items failed";
            String body = saved + " saved" + (failed > 0 ? ", " + failed + " failed: " + why : "");
            nm.notify(NOTIF_DONE, builder().setContentTitle(title).setContentText(body)
                    .setSmallIcon(android.R.drawable.stat_sys_upload_done).setAutoCancel(true).build());
        }
        stopForeground(true);
        foreground = false;
        stopSelfResult(lastStartId);
    }

    private File copyToCache(Uri u, String mime) throws Exception {
        ContentResolver cr = getContentResolver();
        String name = null;
        try (Cursor c = cr.query(u, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst() && !c.isNull(0)) name = c.getString(0);
        } catch (Exception ignored) {}
        if (name == null || name.trim().isEmpty()) {
            String m = cr.getType(u);
            if (m == null) m = mime;
            String ext = m == null ? null : MimeTypeMap.getSingleton().getExtensionFromMimeType(m);
            name = "file_" + System.currentTimeMillis() + (ext != null ? "." + ext : "");
        }
        name = name.replace('/', '_').replace('\0', '_');
        File dir = new File(getCacheDir(), "share/" + UUID.randomUUID());
        if (!dir.mkdirs()) throw new Exception("mkdir failed");
        File out = new File(dir, name);
        try (InputStream is = cr.openInputStream(u); OutputStream os = new FileOutputStream(out)) {
            if (is == null) throw new Exception("no stream");
            byte[] buf = new byte[256 * 1024];
            int r;
            while ((r = is.read(buf)) > 0) os.write(buf, 0, r);
        }
        return out;
    }

    private static void deleteTree(File f) {
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteTree(k);
        f.delete();
    }

    private Notification.Builder builder() {
        Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, CH) : new Notification.Builder(this);
        b.setContentIntent(PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE));
        return b;
    }

    private Notification progressNotif(String text, long up, long total) {
        Notification.Builder b = builder().setContentTitle("Saving to Telegram").setContentText(text)
                .setSmallIcon(android.R.drawable.stat_sys_upload).setOngoing(true).setOnlyAlertOnce(true);
        if (total > 0) b.setProgress(1000, (int) (up * 1000 / total), false);
        else b.setProgress(0, 0, true);
        return b.build();
    }

    private void updateNotif(String text, long up, long total) {
        nm.notify(NOTIF_PROGRESS, progressNotif(text, up, total));
    }
}
