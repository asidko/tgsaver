package com.tgsaver;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.TypedArray;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.Settings;
import android.text.Html;
import android.text.InputType;
import android.text.TextUtils;
import android.text.format.DateUtils;
import android.text.format.Formatter;
import android.text.method.LinkMovementMethod;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.drinkless.tdlib.TdApi;

import java.io.File;

/** Login flow + quick-send home screen. Colors come from the system light/dark theme. */
public class MainActivity extends Activity implements Td.Listener {
    private static final int PICK = 7;

    private Td td;
    private LinearLayout root;
    private int ink, paper, grey, line; // from theme
    private LinearLayout recentBox;
    private final Runnable reloadRecent = this::loadRecent;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        td = Td.get(this);
        TypedArray a = obtainStyledAttributes(new int[]{android.R.attr.textColorPrimary,
                android.R.attr.colorBackground, android.R.attr.textColorSecondary});
        ink = a.getColor(0, 0xFF000000);
        paper = a.getColor(1, 0xFFFFFFFF);
        grey = a.getColor(2, 0xFF666666);
        a.recycle();
        line = (grey & 0x00FFFFFF) | 0x66000000;

        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(paper);
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(28), dp(28), dp(28), dp(28));
        sv.addView(root);
        setContentView(sv);
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 1);
    }

    @Override protected void onResume() { super.onResume(); td.addListener(this); render(); }
    @Override protected void onPause() { td.removeListener(this); super.onPause(); }

    @Override
    public void onWindowFocusChanged(boolean focus) {
        super.onWindowFocusChanged(focus);
        if (focus && td.isReady()) render(); // clipboard is only readable while focused
    }

    @Override
    public void onUpdate(TdApi.Object o) {
        if (o instanceof TdApi.UpdateAuthorizationState || o instanceof TdApi.Chat) runOnUiThread(this::render);
        else if (touchesSaved(o)) runOnUiThread(() -> { // debounce bursts of updates
            root.removeCallbacks(reloadRecent);
            root.postDelayed(reloadRecent, 400);
        });
        else if (o instanceof TdApi.Error) runOnUiThread(() -> toast(((TdApi.Error) o).message));
    }

    // ---------------------------------------------------------------- screens

    private void render() {
        root.removeAllViews();
        recentBox = null;
        TdApi.AuthorizationState s = td.authState;

        if (!td.hasApiKeys()) {
            header("TG Saver", "Step 1 of 2 · Telegram API keys");
            text(Html.fromHtml("Open <a href=\"https://my.telegram.org/apps\">my.telegram.org/apps</a>, log in, create any app (platform: Android) and copy the two values here.", 0));
            EditText id = field("api_id", InputType.TYPE_CLASS_NUMBER);
            EditText hash = field("api_hash", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
            primary("Continue", v -> {
                try {
                    td.setApiKeys(Integer.parseInt(id.getText().toString().trim()), hash.getText().toString());
                    render();
                } catch (NumberFormatException e) { toast("api_id must be a number"); }
            });
        } else if (s == null || s instanceof TdApi.AuthorizationStateWaitTdlibParameters) {
            header("TG Saver", "Connecting…");
        } else if (s instanceof TdApi.AuthorizationStateWaitPhoneNumber) {
            header("Log in", "Step 2 of 2 · your Telegram account");
            EditText ph = field("Phone number, e.g. +380…", InputType.TYPE_CLASS_PHONE);
            primary("Send code", v -> td.send(new TdApi.SetAuthenticationPhoneNumber(ph.getText().toString().trim(), null), null));
            link("Change API keys", v -> td.resetApiKeys());
        } else if (s instanceof TdApi.AuthorizationStateWaitCode) {
            header("Enter code", "Telegram sent it to your other device or by SMS");
            EditText c = field("Code", InputType.TYPE_CLASS_NUMBER);
            primary("Log in", v -> td.send(new TdApi.CheckAuthenticationCode(c.getText().toString().trim()), null));
        } else if (s instanceof TdApi.AuthorizationStateWaitPassword) {
            String hint = ((TdApi.AuthorizationStateWaitPassword) s).passwordHint;
            header("Password", "Two-step verification" + (TextUtils.isEmpty(hint) ? "" : " · hint: " + hint));
            EditText pw = field("Password", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
            primary("Log in", v -> td.send(new TdApi.CheckAuthenticationPassword(pw.getText().toString()), null));
        } else if (s instanceof TdApi.AuthorizationStateReady) {
            home();
        } else if (s instanceof TdApi.AuthorizationStateLoggingOut || s instanceof TdApi.AuthorizationStateClosing || s instanceof TdApi.AuthorizationStateClosed) {
            header("TG Saver", "Logging out…");
        } else {
            header("TG Saver", "This login step isn't supported");
            text("Finish account setup in the official Telegram app, then try again.");
            primary("Restart login", v -> td.send(new TdApi.LogOut(), null));
        }
    }

    private void home() {
        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(0, 0, 0, dp(20));
        top.addView(tv("TG Saver", 32, ink, true), new LinearLayout.LayoutParams(0, -2, 1));
        TextView more = tv("⋮", 30, ink, true);
        more.setGravity(Gravity.CENTER);
        more.setOnClickListener(this::showMenu);
        top.addView(more, new LinearLayout.LayoutParams(dp(56), dp(56)));
        root.addView(top);

        primary("Browse files & send", v -> startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE).setType("*/*").putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true), PICK));

        section("Quick send");
        CharSequence clip = clipboardPreview();
        card("Clipboard", clip == null ? "Empty" : clip, null, clip == null ? null : v -> sendClipboard());

        if (!hasFilesAccess()) {
            card("Last download & screenshot", "Tap to allow file access (one time)", null, v -> startActivity(
                    new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:" + getPackageName()))));
        } else {
            File dl = newest(publicDir(Environment.DIRECTORY_DOWNLOADS));
            File shot = newest(new File(publicDir(Environment.DIRECTORY_PICTURES), "Screenshots"),
                    new File(publicDir(Environment.DIRECTORY_DCIM), "Screenshots"));
            card("Last download", describe(dl), null, dl == null ? null : v -> sendFiles(Uri.fromFile(dl)));
            card("Last screenshot", describe(shot), thumb(shot), shot == null ? null : v -> sendFiles(Uri.fromFile(shot)));
        }

        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(0, dp(28), 0, dp(10));
        TextView title = sectionView("Recent in Saved Messages");
        title.setPadding(0, 0, 0, 0);
        head.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        TextView refresh = tv("↻ Refresh", 15, ink, true);
        refresh.setPadding(dp(14), dp(8), dp(14), dp(8));
        refresh.setBackground(box(paper, line, dp(18)));
        refresh.setOnClickListener(v -> render());
        head.addView(refresh);
        root.addView(head);
        recentBox = new LinearLayout(this);
        recentBox.setOrientation(LinearLayout.VERTICAL);
        recentBox.addView(tv("Loading…", 15, grey, false));
        root.addView(recentBox);
        loadRecent();

    }

    private void showMenu(View anchor) {
        TdApi.User me = td.me;
        android.widget.PopupMenu pm = new android.widget.PopupMenu(this, anchor);
        if (me != null) {
            String who = (me.firstName + " " + me.lastName).trim();
            pm.getMenu().add(who + (me.phoneNumber.isEmpty() ? "" : "  ·  +" + me.phoneNumber)).setEnabled(false);
        }
        pm.getMenu().add(0, 1, 0, "Refresh");
        pm.getMenu().add(0, 2, 0, "Log out");
        pm.setOnMenuItemClickListener(i -> {
            if (i.getItemId() == 1) render();
            else if (i.getItemId() == 2) confirmLogout();
            return true;
        });
        pm.show();
    }

    private void confirmLogout() {
        new android.app.AlertDialog.Builder(this).setMessage("Log out of Telegram in TG Saver?")
                .setPositiveButton("Log out", (d, w) -> td.send(new TdApi.LogOut(), null))
                .setNegativeButton("Cancel", null).show();
    }

    // ---------------------------------------------------------------- actions

    private CharSequence clipboardPreview() {
        ClipData c = getSystemService(ClipboardManager.class).getPrimaryClip();
        if (c == null || c.getItemCount() == 0) return null;
        ClipData.Item it = c.getItemAt(0);
        if (it.getUri() != null) return "File: " + it.getUri().getLastPathSegment();
        CharSequence t = it.coerceToText(this);
        return TextUtils.isEmpty(t) ? null : t;
    }

    private void sendClipboard() {
        ClipData c = getSystemService(ClipboardManager.class).getPrimaryClip();
        if (c == null || c.getItemCount() == 0) { toast("Clipboard is empty"); return; }
        ClipData.Item it = c.getItemAt(0);
        if (it.getUri() != null) { sendFiles(it.getUri()); return; }
        UploadService.start(this, new Intent(this, UploadService.class).putExtra("text", it.coerceToText(this).toString()));
        toast("Saving clipboard…");
    }

    private void sendFiles(Uri... uris) {
        ClipData clip = ClipData.newRawUri("", uris[0]);
        for (int i = 1; i < uris.length; i++) clip.addItem(new ClipData.Item(uris[i]));
        Intent svc = new Intent(this, UploadService.class);
        svc.setClipData(clip);
        svc.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        UploadService.start(this, svc);
        toast(uris.length == 1 ? "Saving…" : "Saving " + uris.length + " files…");
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        if (req != PICK || res != RESULT_OK || data == null) return;
        ClipData c = data.getClipData();
        if (c != null) {
            Uri[] us = new Uri[c.getItemCount()];
            for (int i = 0; i < us.length; i++) us[i] = c.getItemAt(i).getUri();
            sendFiles(us);
        } else if (data.getData() != null) sendFiles(data.getData());
    }

    // ---------------------------------------------------------------- recent messages

    private static final int RECENT = 5;

    private boolean touchesSaved(TdApi.Object o) {
        long saved = td.savedChatIdNow();
        if (saved == 0) return false;
        if (o instanceof TdApi.UpdateNewMessage) return ((TdApi.UpdateNewMessage) o).message.chatId == saved;
        if (o instanceof TdApi.UpdateDeleteMessages) return ((TdApi.UpdateDeleteMessages) o).chatId == saved && ((TdApi.UpdateDeleteMessages) o).isPermanent;
        if (o instanceof TdApi.UpdateMessageSendSucceeded) return ((TdApi.UpdateMessageSendSucceeded) o).message.chatId == saved;
        if (o instanceof TdApi.UpdateMessageSendFailed) return ((TdApi.UpdateMessageSendFailed) o).message.chatId == saved;
        return false;
    }

    private void loadRecent() {
        long chat = td.savedChatIdNow();
        if (chat == 0 || recentBox == null) return;
        fetchHistory(chat, 0, new java.util.ArrayList<>(), 0);
    }

    /** TDLib may return fewer messages than asked (esp. first call), so page until we have RECENT. */
    private void fetchHistory(long chat, long from, java.util.ArrayList<TdApi.Message> acc, int tries) {
        td.send(new TdApi.GetChatHistory(chat, from, 0, RECENT + 1, false), r -> {
            long last = from;
            if (r instanceof TdApi.Messages) for (TdApi.Message m : ((TdApi.Messages) r).messages) {
                boolean dup = false;
                for (TdApi.Message a : acc) if (a.id == m.id) { dup = true; break; }
                if (!dup && acc.size() < RECENT) acc.add(m);
                last = m.id;
            }
            if (acc.size() < RECENT && last != from && tries < 5) fetchHistory(chat, last, acc, tries + 1);
            else runOnUiThread(() -> showRecent(acc));
        });
    }

    private void showRecent(java.util.List<TdApi.Message> msgs) {
        if (recentBox == null) return;
        recentBox.removeAllViews();
        if (msgs.isEmpty()) { recentBox.addView(tv("No messages yet", 15, grey, false)); return; }
        for (TdApi.Message m : msgs) recentBox.addView(messageRow(m));
    }

    private View messageRow(TdApi.Message m) {
        String title, kind;
        TdApi.Minithumbnail mini = null;
        TdApi.MessageContent c = m.content;
        if (c instanceof TdApi.MessageText) { title = ((TdApi.MessageText) c).text.text; kind = "Text"; }
        else if (c instanceof TdApi.MessageDocument) {
            TdApi.Document d = ((TdApi.MessageDocument) c).document;
            title = d.fileName; mini = d.minithumbnail;
            kind = "File · " + Formatter.formatShortFileSize(this, Math.max(d.document.size, d.document.expectedSize));
        } else if (c instanceof TdApi.MessagePhoto) {
            TdApi.MessagePhoto p = (TdApi.MessagePhoto) c;
            title = p.caption.text.isEmpty() ? "Photo" : p.caption.text; mini = p.photo.minithumbnail; kind = "Photo";
        } else if (c instanceof TdApi.MessageVideo) {
            TdApi.MessageVideo v = (TdApi.MessageVideo) c;
            title = v.caption.text.isEmpty() ? v.video.fileName : v.caption.text; mini = v.video.minithumbnail; kind = "Video";
        } else if (c instanceof TdApi.MessageAudio) {
            TdApi.Audio a = ((TdApi.MessageAudio) c).audio;
            title = a.title.isEmpty() ? a.fileName : a.performer + " – " + a.title; kind = "Audio";
        } else if (c instanceof TdApi.MessageVoiceNote) { title = "Voice message"; kind = "Voice"; }
        else { title = c.getClass().getSimpleName().replace("Message", ""); kind = "Other"; }

        String when = m.sendingState instanceof TdApi.MessageSendingStatePending ? "Uploading…"
                : m.sendingState instanceof TdApi.MessageSendingStateFailed ? "Failed"
                : DateUtils.getRelativeTimeSpanString(m.date * 1000L).toString();

        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(10), 0, dp(10));
        View icon;
        if (mini != null && mini.data != null && mini.data.length > 0) {
            ImageView iv = new ImageView(this);
            iv.setImageBitmap(BitmapFactory.decodeByteArray(mini.data, 0, mini.data.length));
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            iv.setBackground(box(paper, line, dp(8)));
            iv.setClipToOutline(true);
            icon = iv;
        } else {
            TextView t = tv(kind.equals("Text") ? "T" : kind.substring(0, 1), 18, ink, true);
            t.setGravity(Gravity.CENTER);
            t.setBackground(box(paper, line, dp(8)));
            icon = t;
        }
        LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(dp(48), dp(48));
        ip.rightMargin = dp(14);
        row.addView(icon, ip);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        TextView t1 = tv(title.isEmpty() ? kind : title, 16, ink, false);
        t1.setMaxLines(2);
        t1.setEllipsize(TextUtils.TruncateAt.END);
        col.addView(t1);
        col.addView(tv(kind + " · " + when, 13, grey, false));
        row.addView(col, new LinearLayout.LayoutParams(0, -2, 1));

        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.addView(row);
        View sep = new View(this);
        sep.setBackgroundColor(line);
        wrap.addView(sep, new LinearLayout.LayoutParams(-1, 1));
        return wrap;
    }

    // ---------------------------------------------------------------- files

    private boolean hasFilesAccess() { return Build.VERSION.SDK_INT < 30 || Environment.isExternalStorageManager(); }

    private static File publicDir(String type) { return Environment.getExternalStoragePublicDirectory(type); }

    /** Newest regular, non-hidden file across the given folders. */
    private static File newest(File... dirs) {
        File best = null;
        for (File d : dirs) {
            File[] fs = d.listFiles();
            if (fs == null) continue;
            for (File f : fs)
                if (f.isFile() && !f.getName().startsWith(".") && (best == null || f.lastModified() > best.lastModified())) best = f;
        }
        return best;
    }

    private CharSequence describe(File f) {
        if (f == null) return "Nothing here";
        return f.getName() + "\n" + Formatter.formatShortFileSize(this, f.length()) + " · "
                + DateUtils.getRelativeTimeSpanString(f.lastModified());
    }

    private static Bitmap thumb(File f) {
        if (f == null) return null;
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inSampleSize = 8;
        return BitmapFactory.decodeFile(f.getAbsolutePath(), o);
    }

    // ---------------------------------------------------------------- views

    private int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density); }

    private GradientDrawable box(int fill, int stroke, int radius) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setCornerRadius(radius);
        if (stroke != 0) g.setStroke(dp(1) + 1, stroke);
        return g;
    }

    private TextView tv(CharSequence t, float size, int color, boolean bold) {
        TextView v = new TextView(this);
        v.setText(t);
        v.setTextSize(size);
        v.setTextColor(color);
        v.setLinkTextColor(ink);
        if (bold) v.setTypeface(Typeface.DEFAULT_BOLD);
        return v;
    }

    private void header(String title, String sub) {
        root.addView(tv(title, 32, ink, true));
        TextView s = tv(sub, 17, grey, false);
        s.setPadding(0, dp(4), 0, dp(24));
        root.addView(s);
    }

    private void section(String t) { root.addView(sectionView(t)); }

    private TextView sectionView(String t) {
        TextView v = tv(t.toUpperCase(), 14, grey, true);
        v.setLetterSpacing(0.1f);
        v.setPadding(0, dp(28), 0, dp(10));
        return v;
    }

    private void text(CharSequence t) {
        TextView v = tv(t, 17, ink, false);
        v.setMovementMethod(LinkMovementMethod.getInstance());
        v.setLineSpacing(0, 1.2f);
        v.setPadding(0, dp(4), 0, dp(12));
        root.addView(v);
    }

    private EditText field(String hint, int type) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setInputType(type);
        e.setSingleLine(true);
        e.setTextSize(20);
        e.setTextColor(ink);
        e.setHintTextColor(grey);
        e.setPadding(dp(16), dp(14), dp(16), dp(14));
        e.setBackground(box(paper, ink, dp(10)));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = dp(14);
        root.addView(e, lp);
        e.requestFocus();
        return e;
    }

    private void primary(String label, View.OnClickListener l) {
        TextView b = tv(label, 21, ink, true);
        b.setGravity(Gravity.CENTER);
        GradientDrawable bg = box((ink & 0x00FFFFFF) | 0x10000000, ink, dp(14));
        bg.setStroke(dp(2), ink);
        b.setBackground(bg);
        b.setMinHeight(dp(76));
        b.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(8);
        root.addView(b, lp);
    }

    private void card(String title, CharSequence sub, Bitmap img, View.OnClickListener l) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.HORIZONTAL);
        c.setGravity(Gravity.CENTER_VERTICAL);
        c.setPadding(dp(18), dp(16), dp(18), dp(16));
        c.setBackground(box(paper, l == null ? line : ink, dp(14)));
        c.setMinimumHeight(dp(84));

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.addView(tv(title, 19, l == null ? grey : ink, true));
        TextView s = tv(sub, 15, grey, false);
        s.setMaxLines(2);
        s.setEllipsize(TextUtils.TruncateAt.END);
        s.setPadding(0, dp(4), 0, 0);
        col.addView(s);
        c.addView(col, new LinearLayout.LayoutParams(0, -2, 1));

        if (img != null) {
            ImageView iv = new ImageView(this);
            iv.setImageBitmap(img);
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            iv.setBackground(box(paper, line, dp(6)));
            iv.setClipToOutline(true);
            LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(dp(64), dp(84));
            ip.leftMargin = dp(12);
            c.addView(iv, ip);
        }
        if (l != null) {
            TextView arrow = tv("Send ›", 17, ink, true);
            arrow.setPadding(dp(14), 0, 0, 0);
            c.addView(arrow);
            c.setOnClickListener(l);
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = dp(12);
        root.addView(c, lp);
    }

    private void link(String label, View.OnClickListener l) {
        TextView v = tv(label, 16, grey, false);
        v.setPaintFlags(v.getPaintFlags() | Paint.UNDERLINE_TEXT_FLAG);
        v.setGravity(Gravity.CENTER);
        v.setPadding(0, dp(24), 0, dp(8));
        v.setOnClickListener(l);
        root.addView(v, new LinearLayout.LayoutParams(-1, -2));
    }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }
}
