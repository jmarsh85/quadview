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
        RemoteService.start(this); // keeps the remote reachable after QuadView leaves the screen
        MdnsResponder.start(this); // answers quadview-<tv>.local so the remote's address never changes
    }

    /**
     * Which kind of device pressed the last key: a typing keyboard (true) or a TV remote / game pad (false).
     * Text boxes use it to decide whether to show the on-screen keyboard, so a Shield with a keyboard
     * and a Fire TV with only its remote both work, and you can switch between them at any time.
     */
    static volatile boolean lastKeyboard = false;

    /** Devices that have typed a letter, digit or space: real keyboards. TV remotes never do this,
     *  even the ones (like Fire TV's) that describe themselves to Android as keyboards. */
    private static final java.util.Set<Integer> typingDevices =
            java.util.Collections.synchronizedSet(new java.util.HashSet<>());

    static boolean isRealKeyboard(android.view.KeyEvent e) {
        android.view.InputDevice d = e.getDevice();
        if (d == null || d.isVirtual()) return false;
        int c = e.getKeyCode();
        boolean typed = (c >= android.view.KeyEvent.KEYCODE_A && c <= android.view.KeyEvent.KEYCODE_Z)
                || (c >= android.view.KeyEvent.KEYCODE_0 && c <= android.view.KeyEvent.KEYCODE_9)
                || c == android.view.KeyEvent.KEYCODE_SPACE;
        if (typed && d.getKeyboardType() == android.view.InputDevice.KEYBOARD_TYPE_ALPHABETIC) typingDevices.add(d.getId());
        return typingDevices.contains(d.getId());
    }

    static void noteKey(android.view.KeyEvent e) {
        if (e.getAction() != android.view.KeyEvent.ACTION_DOWN || e.getDevice() == null || e.getDevice().isVirtual()) return;
        lastKeyboard = isRealKeyboard(e);
    }

    /** True if QuadView may bring itself to the screen from the background ("Display over other apps"). */
    static boolean canOpenFromBackground(android.content.Context c) {
        return android.os.Build.VERSION.SDK_INT < 23 || android.provider.Settings.canDrawOverlays(c);
    }

    /** Brings QuadView's home screen up on the TV (used by the phone remote). */
    static void openHome(android.content.Context c) {
        android.content.Intent i = new android.content.Intent(c, PickerActivity.class);
        i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK | android.content.Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
        c.startActivity(i);
    }

    /** Refresh the preset list on the TV after the phone saves or deletes one. */
    static void presetsChanged() {
        PickerActivity p = PickerActivity.current;
        if (p != null) p.runOnUiThread(p::rebuild);
    }
}
