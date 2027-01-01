package com.tgsaver;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import org.drinkless.tdlib.Client;
import org.drinkless.tdlib.TdApi;

import java.io.File;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

/** Single TDLib client shared by the whole app. */
public final class Td {
    public interface Listener { void onUpdate(TdApi.Object update); }

    private static final String PREFS = "tg";
    private static Td instance;

    public static synchronized Td get(Context ctx) {
        if (instance == null) instance = new Td(ctx.getApplicationContext());
        return instance;
    }

    /** Cheap check (no TDLib start): has the user logged in before? */
    public static boolean isConfigured(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong("my_id", 0) != 0;
    }

    private final Context ctx;
    private final SharedPreferences prefs;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();
    private Client client;
    public volatile TdApi.AuthorizationState authState;
    public volatile TdApi.User me;
    public volatile Sent sent;
    /** Completes with the Saved Messages chat id once logged in; replaced when auth leaves Ready. */
    private volatile CompletableFuture<Long> savedChat = new CompletableFuture<>();

    private Td(Context ctx) {
        this.ctx = ctx;
        this.prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        try { Client.execute(new TdApi.SetLogVerbosityLevel(1)); } catch (Throwable ignored) {}
        client = Client.create(this::handle, null, null);
    }

    public boolean hasApiKeys() { return prefs.getInt("api_id", 0) != 0 && !prefs.getString("api_hash", "").isEmpty(); }

    public void setApiKeys(int id, String hash) {
        prefs.edit().putInt("api_id", id).putString("api_hash", hash.trim()).apply();
        if (authState instanceof TdApi.AuthorizationStateWaitTdlibParameters) sendParameters();
    }

    /** Forget API keys and restart TDLib so new ones take effect. */
    public void resetApiKeys() {
        prefs.edit().remove("api_id").remove("api_hash").apply();
        send(new TdApi.Close(), null);
    }

    public void addListener(Listener l) { listeners.add(l); }
    public void removeListener(Listener l) { listeners.remove(l); }

    public void send(TdApi.Function<?> f, Client.ResultHandler h) {
        client.send(f, h == null ? r -> { if (r instanceof TdApi.Error) dispatch(r); } : h);
    }

    private void dispatch(TdApi.Object o) {
        for (Listener l : listeners) l.onUpdate(o);
    }

    private void sendParameters() {
        File dir = new File(ctx.getFilesDir(), "tdlib");
        TdApi.SetTdlibParameters p = new TdApi.SetTdlibParameters();
        p.databaseDirectory = dir.getAbsolutePath();
        p.filesDirectory = new File(dir, "files").getAbsolutePath();
        p.databaseEncryptionKey = new byte[0];
        p.useChatInfoDatabase = true;
        p.apiId = prefs.getInt("api_id", 0);
        p.apiHash = prefs.getString("api_hash", "");
        p.systemLanguageCode = Locale.getDefault().getLanguage();
        p.deviceModel = Build.MANUFACTURER + " " + Build.MODEL;
        p.systemVersion = "Android " + Build.VERSION.RELEASE;
        p.applicationVersion = "1.0";
        send(p, null);
    }

    private void handle(TdApi.Object o) {
        if (o instanceof TdApi.UpdateAuthorizationState) {
            TdApi.AuthorizationState s = ((TdApi.UpdateAuthorizationState) o).authorizationState;
            authState = s;
            if (!(s instanceof TdApi.AuthorizationStateReady) && savedChat.isDone()) savedChat = new CompletableFuture<>();
            if (s instanceof TdApi.AuthorizationStateWaitTdlibParameters) {
                if (hasApiKeys()) sendParameters();
            } else if (s instanceof TdApi.AuthorizationStateReady) {
                send(new TdApi.GetMe(), r -> {
                    if (!(r instanceof TdApi.User)) { dispatch(r); return; }
                    me = (TdApi.User) r;
                    prefs.edit().putLong("my_id", me.id).apply();
                    sent = new Sent(ctx, me.id);
                    // Saved Messages = private chat with yourself; make sure TDLib knows it.
                    send(new TdApi.CreatePrivateChat(me.id, false), c -> {
                        if (c instanceof TdApi.Chat) savedChat.complete(((TdApi.Chat) c).id);
                        dispatch(c);
                    });
                });
            } else if (s instanceof TdApi.AuthorizationStateClosed) {
                me = null;
                prefs.edit().remove("my_id").apply(); // set again on next Ready
                client = Client.create(this::handle, null, null);
            }
        }
        dispatch(o);
    }

    /** Saved Messages chat id if already known, else 0 (non-blocking). */
    public long savedChatIdNow() { return isReady() ? savedChat.getNow(0L) : 0; }

    public boolean isReady() { return savedChat.isDone() && !savedChat.isCompletedExceptionally(); }

    /** Blocks (background thread only) until logged in; returns Saved Messages chat id or 0. */
    public long awaitSavedChat(long timeoutMs) {
        try { return savedChat.get(timeoutMs, TimeUnit.MILLISECONDS); }
        catch (Exception e) { return 0; }
    }

    public void runOnMain(Runnable r) { main.post(r); }
}
