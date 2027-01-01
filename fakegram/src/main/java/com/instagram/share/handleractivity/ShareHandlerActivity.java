package com.instagram.share.handleractivity;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.util.Log;
import android.widget.TextView;
import java.io.InputStream;

/** Reads the video it is given to the end, as Instagram would, and says how large it was. */
public class ShareHandlerActivity extends Activity {
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        String said;
        Uri uri = getIntent().getParcelableExtra(Intent.EXTRA_STREAM);
        try (InputStream in = getContentResolver().openInputStream(uri)) {
            byte[] room = new byte[1 << 16]; long all = 0; int n;
            while ((n = in.read(room)) > 0) all += n;
            said = getClass().getSimpleName() + " got " + all + " bytes " + getIntent().getType();
        } catch (Exception e) { said = getClass().getSimpleName() + " got nothing: " + e; }
        Log.i("FakeGram", said);
        TextView text = new TextView(this); text.setText(said); setContentView(text);
    }
}
