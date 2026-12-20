package com.example.remoterelay.agent;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.view.WindowManager;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;

/** 屏幕采集：MediaProjection 优先，未授权时可用 Shizuku screencap 兜底。 */
final class ScreenCapturer {
    private Context context;
    private MediaProjection projection;
    private VirtualDisplay virtualDisplay;
    private ImageReader imageReader;
    private int width, height, dpi;
    private int lastWidth, lastHeight;
    private volatile boolean ready = false;
    private final Object lock = new Object();

    ScreenCapturer(Context ctx) {
        this.context = ctx.getApplicationContext();
    }

    boolean init(MediaProjection mp) {
        synchronized (lock) {
            releaseLocked();
            try {
                projection = mp;
                WindowManager wm = (WindowManager) context.getSystemService(Context.WINDOW_SERVICE);
                DisplayMetrics dm = new DisplayMetrics();
                wm.getDefaultDisplay().getRealMetrics(dm);
                width = dm.widthPixels;
                height = dm.heightPixels;
                dpi = dm.densityDpi;
                imageReader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2);
                projection.registerCallback(new MediaProjection.Callback() {
                    @Override
                    public void onStop() {
                        synchronized (lock) {
                            ready = false;
                        }
                    }
                }, new Handler(Looper.getMainLooper()));
                virtualDisplay = projection.createVirtualDisplay(
                        "remote-relay", width, height, dpi,
                        DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                        imageReader.getSurface(), null, null);
                ready = true;
                return true;
            } catch (Throwable e) {
                ready = false;
                return false;
            }
        }
    }

    boolean isReady() { return ready; }

    byte[] captureJpeg(float quality) {
        if (ready) {
            try {
                byte[] b = captureProjection(quality);
                if (b != null) return b;
            } catch (Throwable ignored) {}
        }
        return captureShizuku(quality);
    }

    private byte[] captureProjection(float quality) throws Exception {
        Image image = null;
        for (int i = 0; i < 25 && image == null; i++) {
            synchronized (lock) {
                if (imageReader == null) break;
                image = imageReader.acquireLatestImage();
            }
            if (image == null) Thread.sleep(30);
        }
        if (image == null) return null;
        Bitmap bmp = null;
        try {
            Image.Plane plane = image.getPlanes()[0];
            ByteBuffer buffer = plane.getBuffer();
            int pixelStride = plane.getPixelStride();
            int rowStride = plane.getRowStride();
            int rowPadding = rowStride - pixelStride * width;
            int paddedWidth = width + rowPadding / pixelStride;
            Bitmap padded = Bitmap.createBitmap(paddedWidth, height, Bitmap.Config.ARGB_8888);
            padded.copyPixelsFromBuffer(buffer);
            if (paddedWidth == width) {
                bmp = padded;
            } else {
                bmp = Bitmap.createBitmap(padded, 0, 0, width, height);
                padded.recycle();
            }
            lastWidth = bmp.getWidth();
            lastHeight = bmp.getHeight();
        } finally {
            image.close();
        }
        if (bmp == null) return null;
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        int q = Math.max(10, Math.min(100, Math.round(quality * 100)));
        bmp.compress(Bitmap.CompressFormat.JPEG, q, bos);
        bmp.recycle();
        return bos.toByteArray();
    }

    private byte[] captureShizuku(float quality) {
        try {
            byte[] png = ShizukuUtils.screenshotPng();
            if (png == null || png.length < 8) return null;
            Bitmap bmp = BitmapFactory.decodeByteArray(png, 0, png.length);
            if (bmp == null) return null;
            lastWidth = bmp.getWidth();
            lastHeight = bmp.getHeight();
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            int q = Math.max(10, Math.min(100, Math.round(quality * 100)));
            bmp.compress(Bitmap.CompressFormat.JPEG, q, bos);
            bmp.recycle();
            return bos.toByteArray();
        } catch (Throwable e) {
            return null;
        }
    }

    int width() { return lastWidth > 0 ? lastWidth : width; }
    int height() { return lastHeight > 0 ? lastHeight : height; }

    void release() {
        synchronized (lock) {
            releaseLocked();
        }
    }

    private void releaseLocked() {
        ready = false;
        try { if (virtualDisplay != null) virtualDisplay.release(); } catch (Throwable ignored) {}
        try { if (imageReader != null) imageReader.close(); } catch (Throwable ignored) {}
        try { if (projection != null) projection.stop(); } catch (Throwable ignored) {}
        virtualDisplay = null;
        imageReader = null;
        projection = null;
    }
}
