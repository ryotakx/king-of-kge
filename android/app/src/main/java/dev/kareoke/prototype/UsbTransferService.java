package dev.kareoke.prototype;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.IBinder;
import android.util.Log;

/** Local-only USB-debugging receiver, started explicitly by the connected computer. */
public final class UsbTransferService extends Service {
    private LibraryRepository library;
    private PhoneTransferServer server;

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        LocaleUtil.init(this);
        Context lctx = LocaleUtil.localized(this);
        NotificationManager notifications = getSystemService(NotificationManager.class);
        notifications.createNotificationChannel(new NotificationChannel("usb-transfer", lctx.getString(R.string.usb_channel_name),
                NotificationManager.IMPORTANCE_LOW));
        Notification notification = new Notification.Builder(this, "usb-transfer")
                .setContentTitle(lctx.getString(R.string.usb_notif_title))
                .setContentText(lctx.getString(R.string.usb_notif_text))
                .setSmallIcon(android.R.drawable.stat_sys_upload)
                .setOngoing(true).build();
        startForeground(53987, notification);
        if (server == null) {
            try {
                library = new LibraryRepository(this);
                server = new PhoneTransferServer(this, library, (message, finished) ->
                        Log.i("KareokeUsbTransfer", message), true);
            } catch (Exception error) {
                Log.e("KareokeUsbTransfer", "cannot start USB receiver", error);
                stopSelf();
            }
        }
        return START_NOT_STICKY;
    }

    @Override public void onDestroy() {
        if (server != null) server.close();
        if (library != null) library.close();
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
