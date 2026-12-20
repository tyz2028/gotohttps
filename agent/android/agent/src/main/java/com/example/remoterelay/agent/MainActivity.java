package com.example.remoterelay.agent;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.security.SecureRandom;

import rikka.shizuku.Shizuku;

/** 安卓被控端：显示控制 ID/控制码，授权截屏/无障碍/Shizuku 后启动中继服务。 */
public class MainActivity extends Activity {
    private static final int REQ_CAPTURE = 1002;
    private static final int REQ_NOTIF = 1003;

    private SharedPreferences prefs;
    private EditText serverInput;
    private TextView infoView;
    private TextView statusView;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private Shizuku.OnRequestPermissionResultListener shizukuListener;

    private static final String ALPHABET = "abcdefghijklmnopqrstuvwxyz0123456789";
    private static final String PASSWORD_ALPHABET =
            "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789";

    private static String randomString(String alphabet, int len) {
        SecureRandom rnd = new SecureRandom();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < len; i++) sb.append(alphabet.charAt(rnd.nextInt(alphabet.length())));
        return sb.toString();
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = getSharedPreferences(RelayService.PREFS, MODE_PRIVATE);
        if (!prefs.contains(RelayService.KEY_ID)) {
            prefs.edit()
                    .putString(RelayService.KEY_ID, randomString(ALPHABET, 8))
                    .putString(RelayService.KEY_PASSWORD, randomString(PASSWORD_ALPHABET, 12))
                    .apply();
        }

        ScrollView scroll = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(24), dp(16), dp(24));
        scroll.addView(root);
        setContentView(scroll);

        TextView title = new TextView(this);
        title.setText("Remote-Relay 安卓被控端");
        title.setTextSize(22);
        root.addView(title);

        TextView hint = new TextView(this);
        hint.setText("把下方控制 ID 与控制码交给主控端。授权截屏后即可传输画面；开启无障碍或 Shizuku 后可以远程点击/按键/执行命令。");
        hint.setPadding(0, dp(8), 0, dp(12));
        root.addView(hint);

        TextView cred = new TextView(this);
        cred.setTextIsSelectable(true);
        cred.setTypeface(android.graphics.Typeface.MONOSPACE);
        cred.setTextSize(16);
        cred.setPadding(dp(8), dp(8), dp(8), dp(8));
        root.addView(cred);

        Button copyBtn = new Button(this);
        copyBtn.setText("复制控制 ID / 控制码");
        copyBtn.setOnClickListener(v -> {
            String id = prefs.getString(RelayService.KEY_ID, "");
            String pw = prefs.getString(RelayService.KEY_PASSWORD, "");
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            cm.setPrimaryClip(ClipData.newPlainText("relay", "ID: " + id + "\n控制码: " + pw));
            Toast.makeText(this, "已复制", Toast.LENGTH_SHORT).show();
        });
        root.addView(copyBtn);

        TextView serverLabel = new TextView(this);
        serverLabel.setText("中继服务器地址");
        serverLabel.setPadding(0, dp(12), 0, 0);
        root.addView(serverLabel);

        serverInput = new EditText(this);
        serverInput.setSingleLine(true);
        serverInput.setText(prefs.getString(RelayService.KEY_SERVER, RelayService.DEFAULT_SERVER));
        root.addView(serverInput);

        Button startBtn = new Button(this);
        startBtn.setText("启动被控服务");
        startBtn.setOnClickListener(v -> {
            prefs.edit().putString(RelayService.KEY_SERVER, serverInput.getText().toString().trim()).apply();
            if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                    != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, REQ_NOTIF);
            }
            startServiceAction(RelayService.ACTION_START);
            Toast.makeText(this, "被控服务已启动", Toast.LENGTH_SHORT).show();
        });
        root.addView(startBtn);

        Button stopBtn = new Button(this);
        stopBtn.setText("停止被控服务");
        stopBtn.setOnClickListener(v -> {
            startServiceAction(RelayService.ACTION_STOP);
            Toast.makeText(this, "已停止", Toast.LENGTH_SHORT).show();
        });
        root.addView(stopBtn);

        Button captureBtn = new Button(this);
        captureBtn.setText("授予截屏权限（传输画面）");
        captureBtn.setOnClickListener(v -> {
            MediaProjectionManager mpm =
                    (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
            if (mpm == null) {
                Toast.makeText(this, "设备不支持截屏", Toast.LENGTH_SHORT).show();
                return;
            }
            startActivityForResult(mpm.createScreenCaptureIntent(), REQ_CAPTURE);
        });
        root.addView(captureBtn);

        Button shizukuBtn = new Button(this);
        shizukuBtn.setText("Shizuku 授权（高阶权限/远控终端）");
        shizukuBtn.setOnClickListener(v -> {
            if (!ShizukuUtils.available()) {
                Toast.makeText(this, "未检测到 Shizuku，请先安装并启动 Shizuku", Toast.LENGTH_LONG).show();
                return;
            }
            if (ShizukuUtils.authorized()) {
                Toast.makeText(this, "Shizuku 已授权", Toast.LENGTH_SHORT).show();
                return;
            }
            ShizukuUtils.requestPermission();
            Toast.makeText(this, "已发起 Shizuku 授权请求，请允许", Toast.LENGTH_SHORT).show();
        });
        root.addView(shizukuBtn);

        Button a11yBtn = new Button(this);
        a11yBtn.setText("开启无障碍服务（触摸/滑动控制）");
        a11yBtn.setOnClickListener(v -> {
            try {
                startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
            } catch (Throwable e) {
                Toast.makeText(this, "无法打开无障碍设置", Toast.LENGTH_SHORT).show();
            }
        });
        root.addView(a11yBtn);

        TextView statusLabel = new TextView(this);
        statusLabel.setText("运行状态");
        statusLabel.setPadding(0, dp(16), 0, 0);
        root.addView(statusLabel);

        statusView = new TextView(this);
        statusView.setTextSize(14);
        statusView.setPadding(dp(8), dp(8), dp(8), dp(8));
        root.addView(statusView);

        Runnable updater = new Runnable() {
            @Override
            public void run() {
                String id = prefs.getString(RelayService.KEY_ID, "");
                String pw = prefs.getString(RelayService.KEY_PASSWORD, "");
                String sz = ShizukuUtils.authorized() ? "已授权"
                        : (ShizukuUtils.available() ? "已安装未授权" : "未安装");
                cred.setText("控制 ID : " + id + "\n控制码  : " + pw);
                statusView.setText("服务状态: " + RelayService.status
                        + "\nShizuku: " + sz
                        + "\n无障碍: " + (RelayAccessibilityService.isReady() ? "已开启" : "未开启")
                        + "\n截屏权限: " + (RelayService.status.contains("截屏已授权") ? "已授权" : "见服务状态"));
                handler.postDelayed(this, 1000);
            }
        };
        handler.post(updater);

        if (ShizukuUtils.available()) {
            shizukuListener = (requestCode, grantResult) -> runOnUiThread(() ->
                    Toast.makeText(MainActivity.this,
                            grantResult == android.content.pm.PackageManager.PERMISSION_GRANTED
                                    ? "Shizuku 授权成功" : "Shizuku 授权被拒绝",
                            Toast.LENGTH_SHORT).show());
            try {
                Shizuku.addRequestPermissionResultListener(shizukuListener);
            } catch (Throwable ignored) {}
        }
    }

    private void startServiceAction(String action) {
        Intent i = new Intent(this, RelayService.class);
        i.setAction(action);
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(i);
        else startService(i);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_CAPTURE) {
            if (resultCode == RESULT_OK && data != null) {
                Intent i = new Intent(this, RelayService.class);
                i.setAction(RelayService.ACTION_CAPTURE);
                i.putExtra("result_code", resultCode);
                i.putExtra("result_data", data);
                if (Build.VERSION.SDK_INT >= 26) startForegroundService(i);
                else startService(i);
                Toast.makeText(this, "截屏已授权", Toast.LENGTH_SHORT).show();
            } else {
                Toast.makeText(this, "截屏授权已取消", Toast.LENGTH_SHORT).show();
            }
        }
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        if (shizukuListener != null) {
            try { Shizuku.removeRequestPermissionResultListener(shizukuListener); } catch (Throwable ignored) {}
        }
        super.onDestroy();
    }
}
