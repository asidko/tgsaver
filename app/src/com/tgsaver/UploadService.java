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
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Copies shared content to local files and sends it to Saved Messages via TDLib. */
public class UploadService extends Service implements Td.Listener {
    private static final String CH = "upload";
    static final String EXTRA_ALBUM = "album";
    private static final int NOTIF_PROGRESS = 1, NOTIF_DONE = 2;

    public static void start(Context c, Intent i) {
        if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i); else c.startService(i);
    }

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Object lock = new Object();
    // Everything not yet finished: shares being copied + messages being sent. Service stops at 0.
    private int inFlight, savedCount, failedCount, skippedCount;
    private final HashMap<Long, String> pending = new HashMap<>();    // temp message ids awaiting upload
    private final HashSet<String> sending = new HashSet<>();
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
            finally { finish(1); }
        });
        return START_NOT_STICKY;
    }

    private void process(Intent in) throws IOException {
        String text = in.getStringExtra("text");
        String subject = in.getStringExtra("subject");
        ClipData clip = in.getClipData();

        long chatId = td.awaitSavedChat(60_000);
        if (chatId == 0) { fail("Not connected / not logged in"); return; }

        String caption = text;
        if (caption != null && subject != null && !caption.contains(subject)) caption = subject + "\n" + caption;

        int n = clip == null ? 0 : clip.getItemCount();
        if (n == 0) {
            if (caption == null) return;
            String key = Sent.key(caption);
            if (claim(key)) send(chatId, new Item(key, new TdApi.InputMessageText(formatted(caption), null, false)));
            return;
        }
        boolean album = in.getBooleanExtra(EXTRA_ALBUM, false);
        List<Item> group = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            Uri u = clip.getItemAt(i).getUri();
            if (u == null) continue;
            updateNotif("Copying " + (i + 1) + "/" + n + "…", 0, 0);
            File f;
            String cap, key;
            try {
                f = "file".equals(u.getScheme()) ? new File(u.getPath()) : copyToCache(u, n == 1 ? in.getStringExtra("mime") : null);
                cap = (i == 0 && caption != null && !caption.equals(f.getName())) ? caption : "";
                key = Sent.key(f, cap);
            } catch (Exception e) { fail("Can't read " + u.getLastPathSegment() + ": " + e.getMessage()); continue; }
            if (!claim(key)) continue;
            TdApi.InputDocument doc = new TdApi.InputDocument(new TdApi.InputFileLocal(f.getAbsolutePath()), null, true);
            Item item = new Item(key, new TdApi.InputMessageDocument(doc, formatted(cap)));
            if (album) group.add(item); else send(chatId, item);
        }
        if (!group.isEmpty()) send(chatId, group.toArray(new Item[0]));
    }

    private static final class Item {
        final String key;
        final TdApi.InputMessageContent content;

        Item(String key, TdApi.InputMessageContent content) { this.key = key; this.content = content; }
    }

    private boolean claim(String key) {
        synchronized (lock) {
            if (!td.sent.containsKey(key) && sending.add(key)) return true;
            skippedCount++;
            return false;
        }
    }

    private static TdApi.FormattedText formatted(String s) { return new TdApi.FormattedText(s, new TdApi.TextEntity[0]); }

    /** Non-blocking: TDLib returns the temp message first, then UpdateMessageSend{Succeeded,Failed} on the same thread. */
    private void send(long chatId, Item... items) {
        synchronized (lock) { inFlight += items.length; }
        td.send(request(chatId, items), r -> {
            if (r instanceof TdApi.Message) {
                track((TdApi.Message) r, items[0]);
            } else if (r instanceof TdApi.Messages) {
                TdApi.Message[] messages = ((TdApi.Messages) r).messages;
                for (int i = 0; i < items.length; i++) track(messages[i], items[i]);
            } else if (items.length > 1) {
                for (Item item : items) send(chatId, item);
                finish(items.length);
            } else {
                failItem(items[0].key, r instanceof TdApi.Error ? ((TdApi.Error) r).message : r.toString());
            }
        });
    }

    private static TdApi.Function<?> request(long chatId, Item[] items) {
        if (items.length == 1) return new TdApi.SendMessage(chatId, null, null, null, null, items[0].content);
        TdApi.InputMessageContent[] contents = new TdApi.InputMessageContent[items.length];
        for (int i = 0; i < items.length; i++) contents[i] = items[i].content;
        return new TdApi.SendMessageAlbum(chatId, null, null, null, contents);
    }

    private void track(TdApi.Message m, Item item) {
        synchronized (lock) {
            pending.put(m.id, item.key);
            if (m.content instanceof TdApi.MessageDocument) trackProgress(((TdApi.MessageDocument) m.content).document.document);
        }
    }

    private String takePending(long messageId) {
        synchronized (lock) { return pending.remove(messageId); }
    }

    @Override
    public void onUpdate(TdApi.Object o) {
        if (o instanceof TdApi.UpdateMessageSendSucceeded) {
            String key = takePending(((TdApi.UpdateMessageSendSucceeded) o).oldMessageId);
            if (key == null) return;
            synchronized (lock) {
                td.sent.add(key);
                sending.remove(key);
                savedCount++;
            }
            finish(1);
        } else if (o instanceof TdApi.UpdateMessageSendFailed) {
            TdApi.UpdateMessageSendFailed u = (TdApi.UpdateMessageSendFailed) o;
            String key = takePending(u.oldMessageId);
            if (key != null) failItem(key, u.error.message);
        } else if (o instanceof TdApi.UpdateDeleteMessages) {
            TdApi.UpdateDeleteMessages u = (TdApi.UpdateDeleteMessages) o;
            if (u.fromCache || u.chatId != td.savedChatIdNow()) return;
            for (long id : u.messageIds) {
                String key = takePending(id);
                if (key != null) failItem(key, "Cancelled");
            }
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

    private void failItem(String key, String msg) {
        synchronized (lock) { sending.remove(key); }
        fail(msg);
        finish(1);
    }

    private void finish(int n) {
        synchronized (lock) { inFlight -= n; }
        maybeStop();
    }

    // Runs on main, like onStartCommand, so a new share can't slip in between the check and the stop.
    private void maybeStop() { td.runOnMain(this::checkStop); }

    private void checkStop() {
        int saved, failed, skipped;
        String why;
        synchronized (lock) {
            if (inFlight > 0) return;
            saved = savedCount; failed = failedCount; skipped = skippedCount; why = lastFailure;
            savedCount = 0; failedCount = 0; skippedCount = 0; lastFailure = null;
            progress.clear();
            sending.clear();
        }
        deleteTree(new File(getCacheDir(), "share"));
        if (saved + failed + skipped > 0) {
            String title = failed > 0 ? "Some items failed" : saved > 0 ? "Saved to Saved Messages" : "Already sent";
            String body = saved + " saved" + (skipped > 0 ? ", " + skipped + " duplicate" + (skipped > 1 ? "s" : "") + " skipped" : "")
                    + (failed > 0 ? ", " + failed + " failed: " + why : "");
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
