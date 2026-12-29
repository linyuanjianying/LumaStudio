package studio.luma.photo;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;

import java.net.BindException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Same process as the editor. No automatic restart without the in-memory canvas. */
public final class McpForeground extends Service {
    private static final String CHANNEL = "mcp_service";
    private static final String ACTION_STOP = "studio.luma.photo.action.STOP_MCP";
    private static final int NOTIFICATION = 18765;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    // Shared across service instances so an old close cannot race a new bind.
    private static final ThreadPoolExecutor IO = new ThreadPoolExecutor(0, 1, 15,
            TimeUnit.SECONDS, new LinkedBlockingQueue<>(), r -> new Thread(r, "Luma-MCP-control"));
    private static String bound; // IO thread only
    private static volatile String requested; // written on main; null means off
    private static boolean awaitingPromotion; // main thread only
    private String run;
    private static McpForeground live;
    private Notification.Builder notification;
    static void notice(String label,boolean working){
        McpForeground service=live;
        if(service==null||service.notification==null||requested==null||!requested.equals(service.run))return;
        try{
            service.getSystemService(NotificationManager.class).notify(NOTIFICATION,service.notification
                    .setContentText(label).setProgress(0,0,working).build());
        }catch(RuntimeException ignored){}
    }

    public static void start(Context context) {
        Context app = context.getApplicationContext();
        if (Looper.myLooper() != MAIN.getLooper()) {
            MAIN.post(() -> start(app));
            return;
        }
        if (requested != null) return;
        requested = Long.toString(SystemClock.elapsedRealtimeNanos());
        if (awaitingPromotion) return;
        awaitingPromotion = true;
        try {
            if (app.startForegroundService(new Intent(app, McpForeground.class)) != null) return;
        } catch (RuntimeException denied) {
            // Never surface raw exception details in the UI or notification.
        }
        awaitingPromotion = false;
        requested = null;
        RuntimeSession.get(app).error("无法启动 MCP 前台服务，请在应用内重试");
    }

    public static void stop(Context context) {
        Context app = context.getApplicationContext();
        if (Looper.myLooper() != MAIN.getLooper()) {
            MAIN.post(() -> stop(app));
            return;
        }
        requested = null;
        // Even an immediately cancelled startForegroundService must be promoted first.
        if (!awaitingPromotion) app.stopService(new Intent(app, McpForeground.class));
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            // A delayed tap on an old notification must not stop a newer session.
            if (run != null && run.equals(requested) && run.equals(intent.getIdentifier())) stop(this);
            else if (run == null && !awaitingPromotion) stopSelfResult(startId);
            return START_NOT_STICKY;
        }
        if (!awaitingPromotion) {
            if (run == null) stopSelfResult(startId);
            return START_NOT_STICKY;
        }
        awaitingPromotion = false;
        String id = run = requested;
        try {
            promote(id);
            live=this;
        } catch (RuntimeException denied) {
            stop(this);
            if (id != null) RuntimeSession.get(this).error("无法将 MCP 设为前台服务，请检查系统限制");
            return START_NOT_STICKY;
        }
        if (id == null) stop(this);
        else IO.execute(() -> listen(id));
        return START_NOT_STICKY;
    }

    private void listen(String id) {
        if (!id.equals(requested)) return;
        RuntimeSession owner = RuntimeSession.get(getApplicationContext());
        if (bound != null) {
            owner.stopMcp();
            bound = null;
        }
        try {
            owner.startMcp();
            bound = id;
            MAIN.post(()->{if(id.equals(requested)&&live==this)owner.preview.start();});
        } catch (Exception failure) {
            owner.stopMcp(); // also release any partially initialized listener
            String message = failure instanceof BindException
                    ? "MCP 端口被占用，请关闭占用端口的服务后重试" : "MCP 本机监听启动失败，请重试";
            MAIN.post(() -> {
                if (!id.equals(requested)) return;
                stop(this);
                owner.error(message);
            });
        }
    }

    private void promote(String id) {
        NotificationChannel channel = new NotificationChannel(CHANNEL, "MCP 服务",
                NotificationManager.IMPORTANCE_LOW);
        channel.setShowBadge(false);
        getSystemService(NotificationManager.class).createNotificationChannel(channel);
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, Main.class)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE);
        PendingIntent end = PendingIntent.getService(this, 1, new Intent(this, McpForeground.class)
                .setAction(ACTION_STOP).setIdentifier(id), PendingIntent.FLAG_IMMUTABLE);
        PendingIntent pick = PendingIntent.getActivity(this, 2, PreviewController.pickerIntent(this), PendingIntent.FLAG_IMMUTABLE);
        Icon pickIcon = Icon.createWithResource(this, android.R.drawable.ic_menu_gallery);
        Icon stopIcon = Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel);
        Notification.Builder builder = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_mcp_status)
                .setContentTitle("MCP 服务已开启").setContentText("仅接受本机连接")
                .setCategory(Notification.CATEGORY_SERVICE).setContentIntent(open)
                .setOngoing(true).setOnlyAlertOnce(true).setShowWhen(false)
                .addAction(new Notification.Action.Builder(pickIcon, "选图", pick).build())
                .addAction(new Notification.Action.Builder(stopIcon, "停止服务", end).build());
        notification=builder;
        if (Build.VERSION.SDK_INT >= 31) {
            builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        }
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION, builder.build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(NOTIFICATION, builder.build());
        }
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public void onTaskRemoved(Intent rootIntent) {
        // stopWithTask=false: swiping the editor away is not a request to stop MCP.
        super.onTaskRemoved(rootIntent);
    }

    @Override public void onDestroy() {
        if(live==this){live=null;RuntimeSession.get(this).preview.stop();}
        String id = run;
        if (id != null) {
            if (id.equals(requested)) requested = null;
            Context app = getApplicationContext();
            IO.execute(() -> {
                if (!id.equals(bound)) return;
                RuntimeSession.get(app).stopMcp();
                bound = null;
            });
        }
        stopForeground(STOP_FOREGROUND_REMOVE);
        super.onDestroy();
    }
}
