package com.quadview.tv;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;

/** Receives the installer's answer and shows Android's confirm screen when it asks for one. */
public class UpdateReceiver extends BroadcastReceiver {

    @Override
    @SuppressWarnings("deprecation")
    public void onReceive(Context context, Intent intent) {
        int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT);
            if (confirm != null) {
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                try {
                    context.startActivity(confirm);
                    Updater.status = "Confirm the install on the TV";
                } catch (Exception e) {
                    Updater.status = "Open QuadView on the TV, then try the update again";
                }
            }
        } else if (status == PackageInstaller.STATUS_SUCCESS) {
            Updater.status = "Updated. Reopen QuadView on the TV";
        } else {
            String msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
            Updater.status = "Install didn't finish" + (msg == null ? "" : ": " + msg);
        }
    }
}
