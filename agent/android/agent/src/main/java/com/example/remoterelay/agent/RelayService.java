package com.example.remoterelay.agent;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Environment;
import android.os.IBinder;
import android.util.Base64;
import android.util.DisplayMetrics;
import android.view.WindowManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/** 被控端前台服务：连接中继、采集屏幕、执行远控指令。 */
public class RelayService extends Service {
    static final String ACTION_START = "com.example.remoterelay.agent.START";
    static final String ACTION_STOP = "com.example.remoterelay.agent.STOP";
    static final String ACTION_CAPTURE = "com.example.remoterelay.agent.CAPTURE";
    static final String PREFS = "relay_agent";
    static final String KEY_SERVER = "server";
    static final String KEY_ID = "id";
    static final String KEY_PASSWORD = "password";
    static final String DEFAULT_SERVER = "https://yc.angid.eu.org/index.php";

    private static final String CHANNEL_ID = "relay_agent_channel";
    private static final int NOTIF_ID = 4201;

    static volatile String status = "未启动";

    private SharedPreferences prefs;
    private volatile boolean running = false;
    private Thread worker;
    private RelayClient client;
    private ScreenCapturer screenCapturer;
    private InputController inputController;
    private long lastCmdSeq = 0;
    private volatile boolean streamActive = false;
    private Thread streamThread;

    @Override
    public void onCreate() {
        super.onCreate();
        prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        screenCapturer = new ScreenCapturer(this);
        inputController = new InputController();
        createChannel();
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            NotificationChannel ch = new NotificationChannel(CHANNEL_ID, "Remote-Relay 被控端",
                    NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
    }

    private Notification buildNotification(String text) {
        Intent open = new Intent(this, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        int piFlags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) piFlags |= PendingIntent.FLAG_IMMUTABLE;
        PendingIntent pi = PendingIntent.getActivity(this, 0, open, piFlags);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);
        b.setSmallIcon(R.drawable.ic_relay)
                .setContentTitle("Remote-Relay 被控端")
                .setContentText(text)
                .setContentIntent(pi)
                .setOngoing(true);
        return b.build();
    }

    private void startFgBase() {
        Notification n = buildNotification("被控端运行中 · " + status);
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(NOTIF_ID, n);
        }
    }

    private void startFgProjection() {
        Notification n = buildNotification("屏幕采集已授权");
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        } else {
            startForeground(NOTIF_ID, n);
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? ACTION_START : intent.getAction();
        if (action == null) action = ACTION_START;
        if (ACTION_START.equals(action)) {
            startFgBase();
            if (!running) startWorker();
        } else if (ACTION_STOP.equals(action)) {
            stopAgent();
        } else if (ACTION_CAPTURE.equals(action)) {
            startFgProjection();
            int resultCode = intent.getIntExtra("result_code", 0);
            Intent data = intent.getParcelableExtra("result_data");
            if (resultCode == -1 && data != null) {
                try {
                    MediaProjectionManager mpm =
                            (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
                    MediaProjection mp = mpm.getMediaProjection(resultCode, data);
                    boolean ok = mp != null && screenCapturer.init(mp);
                    status = ok ? "截屏已授权" : "截屏初始化失败";
                } catch (Throwable e) {
                    status = "截屏授权失败: " + e.getMessage();
                }
            } else {
                status = "截屏授权已取消";
            }
        }
        return START_STICKY;
    }

    private synchronized void startWorker() {
        if (running) return;
        running = true;
        status = "连接中…";
        worker = new Thread(this::loop, "relay-worker");
        worker.start();
    }

    private void loop() {
        String server = prefs.getString(KEY_SERVER, DEFAULT_SERVER);
        String id = prefs.getString(KEY_ID, "");
        String password = prefs.getString(KEY_PASSWORD, "");
        if (server == null || server.trim().isEmpty()) server = DEFAULT_SERVER;
        if (id.isEmpty() || password.isEmpty()) {
            status = "缺少 ID 或控制码";
            running = false;
            return;
        }
        client = new RelayClient(server.trim(), id, password);
        boolean registered = false;
        int hb = 0;
        while (running) {
            try {
                if (!registered) {
                    client.register("1.0", "android-" + Build.VERSION.RELEASE);
                    registered = true;
                    hb = 0;
                    status = "在线 · ID " + id + (ShizukuUtils.authorized()
                            ? " · Shizuku 已授权" : (RelayAccessibilityService.isReady()
                            ? " · 无障碍已开启" : ""));
                }
                JSONObject resp = client.poll(lastCmdSeq);
                if (!running) break;
                if (!resp.optBoolean("ok")) {
                    throw new RuntimeException(resp.optString("error", "poll failed"));
                }
                JSONObject cmd = resp.optJSONObject("command");
                if (cmd != null) {
                    lastCmdSeq = Math.max(lastCmdSeq, cmd.optLong("seq", 0));
                    handleCommand(client, cmd);
                }
                hb++;
                if (hb % 10 == 0) client.heartbeat();
            } catch (Exception e) {
                if (!running) break;
                status = "重连中: " + e.getMessage();
                registered = false;
                try {
                    Thread.sleep(3000);
                } catch (InterruptedException ie) {
                    break;
                }
            }
        }
        status = "已停止";
    }

    private void handleCommand(final RelayClient c, JSONObject cmd) {
        final String type = cmd.optString("type", "");
        JSONObject p;
        try {
            p = new JSONObject(cmd.optString("payload", "{}"));
        } catch (Exception e) {
            p = new JSONObject();
        }
        try {
            switch (type) {
                case "stream_start":
                    startStream(c, p.optDouble("fps", 5), p.optDouble("quality", 0.7));
                    break;
                case "stream_stop":
                    stopStream();
                    break;
                case "screen_req":
                    sendScreenOnce(c, (float) p.optDouble("quality", 0.7));
                    break;
                case "mouse":
                    inputController.handleMouse(p);
                    break;
                case "key":
                    inputController.handleKey(p);
                    break;
                case "clip_set": {
                    String text = p.optString("text", "");
                    try {
                        ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                        cm.setPrimaryClip(ClipData.newPlainText("relay", text));
                        send(c, "ack", jsonText("剪贴板已写入"));
                    } catch (Throwable e) {
                        send(c, "error", jsonText("设置剪贴板失败: " + e.getMessage()));
                    }
                    break;
                }
                case "clip_get": {
                    try {
                        ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                        String text = "";
                        ClipData clip = cm.getPrimaryClip();
                        if (clip != null && clip.getItemCount() > 0) {
                            CharSequence cs = clip.getItemAt(0).coerceToText(this);
                            if (cs != null) text = cs.toString();
                        }
                        JSONObject o = new JSONObject();
                        o.put("text", text);
                        send(c, "clip", o.toString());
                    } catch (Throwable e) {
                        send(c, "error", jsonText("读取剪贴板失败(Android 10+需前台): " + e.getMessage()));
                    }
                    break;
                }
                case "file_put":
                    handleFilePut(c, p);
                    break;
                case "file_get":
                    handleFileGet(c, p);
                    break;
                case "shell":
                    handleShell(c, p.optString("command", ""));
                    break;
                case "chat":
                    send(c, "chat_ack", jsonText("已收到"));
                    break;
                case "sysinfo":
                    send(c, "sysinfo", sysinfo().toString());
                    break;
                case "blank":
                    handleBlank(c, p.optBoolean("on", true));
                    break;
                case "wol": {
                    try {
                        send(c, "ack", jsonText(sendWol(p.optString("mac", ""))));
                    } catch (Throwable e) {
                        send(c, "error", jsonText("WOL 失败: " + e.getMessage()));
                    }
                    break;
                }
                default:
                    send(c, "error", jsonText("未知指令: " + type));
            }
        } catch (Throwable e) {
            send(c, "error", jsonText("执行失败: " + e.getMessage()));
        }
    }

    private static String jsonText(String text) {
        try {
            JSONObject o = new JSONObject();
            o.put("text", text);
            return o.toString();
        } catch (Exception e) {
            return "{\"text\":\"\"}";
        }
    }

    private void send(RelayClient c, String type, String payload) {
        try {
            c.result(type, payload);
        } catch (Throwable ignored) {}
    }

    private void sendScreenOnce(RelayClient c, float quality) {
        byte[] jpeg = screenCapturer.captureJpeg(quality);
        if (jpeg == null) {
            send(c, "error", jsonText("截屏失败：请授予截屏权限或 Shizuku"));
            return;
        }
        try {
            JSONObject o = new JSONObject();
            o.put("data", Base64.encodeToString(jpeg, Base64.NO_WRAP));
            o.put("w", screenCapturer.width());
            o.put("h", screenCapturer.height());
            send(c, "screen", o.toString());
        } catch (Throwable ignored) {}
    }

    private void startStream(final RelayClient c, double fps, final double quality) {
        stopStream();
        streamActive = true;
        final long interval = Math.max(50, (long) (1000.0 / Math.max(1.0, Math.min(fps, 30.0))));
        streamThread = new Thread(() -> {
            while (running && streamActive) {
                long t0 = System.currentTimeMillis();
                sendScreenOnce(c, (float) quality);
                long sleep = interval - (System.currentTimeMillis() - t0);
                if (sleep > 0) {
                    try { Thread.sleep(sleep); } catch (InterruptedException e) { break; }
                }
            }
        }, "relay-stream");
        streamThread.start();
    }

    private void stopStream() {
        streamActive = false;
        Thread t = streamThread;
        streamThread = null;
        if (t != null) {
            try { t.join(1000); } catch (InterruptedException ignored) {}
        }
    }

    private File resolveFile(String path) {
        if (path == null || path.trim().isEmpty()) path = "received.bin";
        if (path.startsWith("/")) return new File(path);
        File dir = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
        if (dir == null) dir = getFilesDir();
        return new File(dir, path);
    }

    private void handleFilePut(RelayClient c, JSONObject p) {
        try {
            File target = resolveFile(p.optString("path", "received.bin"));
            File parent = target.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            byte[] data = Base64.decode(p.optString("data", ""), Base64.DEFAULT);
            try (FileOutputStream fos = new FileOutputStream(target)) {
                fos.write(data);
            }
            send(c, "ack", jsonText("已保存 " + target.getAbsolutePath()));
        } catch (Throwable e) {
            send(c, "error", jsonText("写入文件失败: " + e.getMessage()));
        }
    }

    private void handleFileGet(RelayClient c, JSONObject p) {
        try {
            String path = p.optString("path", "");
            File f = resolveFile(path);
            if (!f.exists() && path.startsWith("/")) {
                // 尝试应用可访问目录
                File alt = new File(getFilesDir(), f.getName());
                if (alt.exists()) f = alt;
            }
            if (!f.exists()) {
                send(c, "error", jsonText("文件不存在: " + path));
                return;
            }
            byte[] data = readFile(f);
            if (data.length > 6 * 1024 * 1024) {
                send(c, "error", jsonText("文件过大（>6MB）"));
                return;
            }
            String name = p.optString("name", f.getName());
            if (name.isEmpty()) name = f.getName();
            JSONObject o = new JSONObject();
            o.put("name", name);
            o.put("data", Base64.encodeToString(data, Base64.NO_WRAP));
            send(c, "file", o.toString());
        } catch (Throwable e) {
            send(c, "error", jsonText("读取文件失败: " + e.getMessage()));
        }
    }

    private static byte[] readFile(File f) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (FileInputStream fis = new FileInputStream(f)) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = fis.read(buf)) > 0) bos.write(buf, 0, n);
        }
        return bos.toByteArray();
    }

    private void handleShell(RelayClient c, String command) {
        if (!ShizukuUtils.authorized()) {
            send(c, "error", jsonText("远程终端需要 Shizuku 授权"));
            return;
        }
        ShizukuUtils.Result r = ShizukuUtils.run(command);
        String text = r.text == null ? "" : r.text;
        if (text.length() > 60000) text = text.substring(0, 60000);
        try {
            JSONObject o = new JSONObject();
            o.put("text", text);
            o.put("code", r.code);
            send(c, "shell_out", o.toString());
        } catch (Throwable ignored) {}
    }

    private JSONObject sysinfo() {
        JSONObject o = new JSONObject();
        try {
            o.put("platform", "Android " + Build.VERSION.RELEASE);
            o.put("system", "Android");
            o.put("release", Build.VERSION.RELEASE);
            o.put("machine", Build.MANUFACTURER + " " + Build.MODEL);
            o.put("node", Build.MODEL);
            o.put("user", "android");
            WindowManager wm = (WindowManager) getSystemService(WINDOW_SERVICE);
            DisplayMetrics dm = new DisplayMetrics();
            wm.getDefaultDisplay().getRealMetrics(dm);
            JSONArray screens = new JSONArray();
            screens.put(dm.widthPixels + "x" + dm.heightPixels);
            o.put("screens", screens);
            o.put("sdk", Build.VERSION.SDK_INT);
            o.put("shizuku", ShizukuUtils.authorized());
            o.put("accessibility", RelayAccessibilityService.isReady());
            o.put("projection", screenCapturer.isReady());
        } catch (Throwable ignored) {}
        return o;
    }

    private void handleBlank(RelayClient c, boolean on) {
        if (!ShizukuUtils.authorized()) {
            send(c, "error", jsonText("黑屏/唤醒需要 Shizuku 授权"));
            return;
        }
        String cmd = on ? "input keyevent 223" : "input keyevent 224";
        ShizukuUtils.run(cmd);
        send(c, "ack", jsonText(on ? "已黑屏" : "已唤醒"));
    }

    private String sendWol(String mac) {
        String m = mac.replace(":", "").replace("-", "").replace(" ", "");
        if (m.length() != 12) return "MAC 地址格式错误";
        try {
            byte[] macBytes = new byte[6];
            for (int i = 0; i < 6; i++) {
                macBytes[i] = (byte) Integer.parseInt(m.substring(i * 2, i * 2 + 2), 16);
            }
            byte[] payload = new byte[6 + 16 * 6];
            for (int i = 0; i < 6; i++) payload[i] = (byte) 0xFF;
            for (int i = 1; i <= 16; i++) {
                System.arraycopy(macBytes, 0, payload, i * 6, 6);
            }
            DatagramSocket sock = new DatagramSocket();
            sock.setBroadcast(true);
            InetAddress addr = InetAddress.getByName("255.255.255.255");
            sock.send(new DatagramPacket(payload, payload.length, addr, 9));
            sock.close();
            return "魔术包已发送";
        } catch (Throwable e) {
            return "发送失败: " + e.getMessage();
        }
    }

    private void stopAgent() {
        running = false;
        streamActive = false;
        if (worker != null) {
            worker.interrupt();
            worker = null;
        }
        if (client != null) client.unregister();
        screenCapturer.release();
        stopForeground(true);
        stopSelf();
    }

    @Override
    public void onDestroy() {
        running = false;
        streamActive = false;
        if (worker != null) worker.interrupt();
        if (client != null) client.unregister();
        screenCapturer.release();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
