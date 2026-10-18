package com.gathin.tvbridge;

import android.app.Activity;
import android.os.Bundle;
import android.util.Log;

/**
 * Invisible stop for tvbridge:// links, which a phone opens through the TV's own Remote service.
 * The system starts it in the foreground, so it may open other apps; it never shows anything.
 */
public class TrampolineActivity extends Activity {

    private static final String TAG = "TvBridge";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Log.i(TAG, "trampoline " + getIntent().getDataString());
        finish();
    }
}
