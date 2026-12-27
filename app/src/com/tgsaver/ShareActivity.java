package com.tgsaver;

import android.app.Activity;
import android.content.ClipData;
import android.content.Intent;
import android.os.Bundle;
import android.widget.Toast;

/** Invisible activity: receives the share and hands it to UploadService. */
public class ShareActivity extends Activity {
    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Intent in = getIntent();
        if (!Td.isConfigured(this)) {
            Toast.makeText(this, "Log in to TG Saver first", Toast.LENGTH_LONG).show();
            startActivity(new Intent(this, MainActivity.class));
            finish();
            return;
        }
        // Android mirrors EXTRA_STREAM(s) into ClipData for SEND / SEND_MULTIPLE.
        ClipData clip = in.getClipData();
        CharSequence text = in.getCharSequenceExtra(Intent.EXTRA_TEXT);
        boolean hasFiles = clip != null && clip.getItemCount() > 0 && clip.getItemAt(0).getUri() != null;
        if (!hasFiles && (text == null || text.length() == 0)) {
            Toast.makeText(this, "Nothing to save", Toast.LENGTH_SHORT).show();
            finish();
            return;
        }

        Intent svc = new Intent(this, UploadService.class)
                .putExtra("subject", in.getStringExtra(Intent.EXTRA_SUBJECT))
                .putExtra("mime", in.getType());
        if (text != null) svc.putExtra("text", text.toString());
        if (hasFiles) {
            svc.setClipData(clip);
            svc.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION); // pass our read grant on
        }
        UploadService.start(this, svc);
        Toast.makeText(this, "Saving to Saved Messages…", Toast.LENGTH_SHORT).show();
        finish();
    }
}
