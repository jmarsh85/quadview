package com.quadview.tv;

import android.app.Application;

/** Starts the phone remote server as soon as the app runs. */
public class QuadViewApp extends Application {

    /** How many QuadView screens are currently on the TV (0 = app in background). */
    static volatile int visible = 0;

    @Override
    public void onCreate() {
        super.onCreate();
        RemoteServer.start(this);
    }

    /** Refresh the preset list on the TV after the phone saves or deletes one. */
    static void presetsChanged() {
        PickerActivity p = PickerActivity.current;
        if (p != null) p.runOnUiThread(p::rebuild);
    }
}
