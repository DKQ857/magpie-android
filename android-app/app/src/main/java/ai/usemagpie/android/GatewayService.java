// Keeps the gateway and the page running while the app is in the background:
// agents on the phone point at 127.0.0.1:3425, and a request that arrives
// while the window is away still needs something to answer it.

package ai.usemagpie.android;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.os.Build;
import android.os.IBinder;

public class GatewayService extends Service {

    private static final String CHANNEL = "gateway";
    private static final int ID = 1;

    @Override
    public void onCreate() {
        super.onCreate();
        startForeground(ID, notification());
        Core.startAsync(this);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        Core.startAsync(this);
        // a page kept as a service: Android restarts it after a kill, as
        // `magpie daemon` is restarted on a desktop
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        Core.stop();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private Notification notification() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager nm = getSystemService(NotificationManager.class);
            NotificationChannel channel = new NotificationChannel(CHANNEL, "网关",
                    NotificationManager.IMPORTANCE_LOW);
            channel.setDescription("magpie 在本机 127.0.0.1:3425 上服务 agent 时显示");
            nm.createNotificationChannel(channel);
        }
        Intent open = new Intent(this, MainActivity.class);
        open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pending = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification.Builder builder = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(this, CHANNEL)
                : new Notification.Builder(this);
        return builder
                .setContentTitle("magpie")
                .setContentText("网关在 127.0.0.1:3425 上运行")
                .setSmallIcon(R.drawable.ic_stat_magpie)
                .setContentIntent(pending)
                .setOngoing(true)
                .build();
    }
}
