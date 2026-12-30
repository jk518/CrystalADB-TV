package com.crystaladb.keeper;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

public class BootAndTickReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        final PendingResult pending = goAsync();
        final Context app = context.getApplicationContext();
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    KeeperLogic.apply(app);
                } finally {
                    pending.finish();
                }
            }
        }, "keeper-apply");
        t.start();
    }
}
