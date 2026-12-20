package com.example.remoterelay.agent;

import android.content.pm.PackageManager;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import rikka.shizuku.Shizuku;

/** Shizuku（ADB 级 shell 权限）封装：命令执行、按键输入、截屏兜底。 */
final class ShizukuUtils {
    static final int REQUEST_CODE = 1001;

    private ShizukuUtils() {}

    static boolean available() {
        try {
            return Shizuku.pingBinder();
        } catch (Throwable e) {
            return false;
        }
    }

    static boolean authorized() {
        if (!available()) return false;
        try {
            return Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable e) {
            return false;
        }
    }

    static void requestPermission() {
        try {
            Shizuku.requestPermission(REQUEST_CODE);
        } catch (Throwable ignored) {}
    }

    static final class Result {
        String text = "";
        int code = -1;
        byte[] bytes = null;
    }

    static Result run(String command) {
        return exec(new String[]{"sh", "-c", command}, false);
    }

    static byte[] screenshotPng() {
        Result r = exec(new String[]{"sh", "-c", "screencap -p"}, true);
        return r.bytes;
    }

    private static Result exec(String[] cmd, boolean binary) {
        Result out = new Result();
        if (!authorized()) {
            out.text = "Shizuku 未授权";
            return out;
        }
        try {
            Process p = Shizuku.newProcess(cmd, null, null);
            p.getOutputStream().close();
            final ByteArrayOutputStream stdout = new ByteArrayOutputStream();
            final ByteArrayOutputStream stderr = new ByteArrayOutputStream();
            Thread t1 = new Thread(() -> copy(p.getInputStream(), stdout));
            Thread t2 = new Thread(() -> copy(p.getErrorStream(), stderr));
            t1.start();
            t2.start();
            out.code = p.waitFor();
            t1.join(5000);
            t2.join(5000);
            if (binary) {
                out.bytes = stdout.toByteArray();
                out.text = new String(stderr.toByteArray(), StandardCharsets.UTF_8);
            } else {
                String o = new String(stdout.toByteArray(), StandardCharsets.UTF_8);
                String e = new String(stderr.toByteArray(), StandardCharsets.UTF_8);
                out.text = (o + e).trim();
            }
        } catch (Throwable e) {
            out.text = "Shizuku 执行失败: " + e.getMessage();
        }
        return out;
    }

    private static void copy(InputStream in, ByteArrayOutputStream out) {
        try {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        } catch (Throwable ignored) {}
        try { in.close(); } catch (Throwable ignored) {}
    }

    static String shellQuote(String s) {
        return "'" + s.replace("'", "'\"'\"'") + "'";
    }
}
