package org.zeeg.zmdrop;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Canvas;
import android.graphics.ImageFormat;
import android.graphics.Paint;
import android.hardware.Camera;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.os.Vibrator;

import com.google.zxing.BinaryBitmap;
import com.google.zxing.DecodeHintType;
import com.google.zxing.NotFoundException;
import com.google.zxing.PlanarYUVLuminanceSource;
import com.google.zxing.Result;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Сканер QR с экрана ПК (zmdrop --show). Камера через android.hardware.Camera,
 * распознавание — ZXing из libs/core-*.jar. Возвращает текст QR в EXTRA_RESULT,
 * MainActivity достаёт из него адрес и токен.
 */
public class QrScanActivity extends Activity
        implements SurfaceHolder.Callback, Camera.PreviewCallback {

    public static final String EXTRA_RESULT = "qr_result";
    private static final int REQ_CAMERA = 41;

    private SurfaceView preview;
    private TextView hint;
    private Overlay overlay;
    private Camera camera;
    private Camera.Size frameSize;
    private Camera.CameraInfo cameraInfo = new Camera.CameraInfo();
    private final QRCodeReader reader = new QRCodeReader();
    private final Map<DecodeHintType, Object> hints = new EnumMap<>(DecodeHintType.class);
    private final ArrayBlockingQueue<byte[]> frames = new ArrayBlockingQueue<>(1);
    private Thread worker;
    private volatile boolean running = false;
    private volatile boolean found = false;
    private boolean cameraStarted = false;
    private boolean askedPermission = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        hints.put(DecodeHintType.TRY_HARDER, Boolean.TRUE);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(0xFF0A0A0C);

        preview = new SurfaceView(this);
        preview.getHolder().addCallback(this);
        root.addView(preview, new FrameLayout.LayoutParams(-1, -1));

        overlay = new Overlay(this, accentColor());
        root.addView(overlay, new FrameLayout.LayoutParams(-1, -1));

        hint = new TextView(this);
        hint.setText("Наведи камеру на QR-код с экрана ПК");
        hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        hint.setTextColor(0xFFF6EDF4);
        hint.setGravity(Gravity.CENTER);
        hint.setPadding(dp(28), dp(20), dp(28), dp(20));
        FrameLayout.LayoutParams hp = new FrameLayout.LayoutParams(-1, -2, Gravity.TOP);
        hp.topMargin = dp(24);
        root.addView(hint, hp);

        TextView cancel = new TextView(this);
        cancel.setText("Отмена");
        cancel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        cancel.setTextColor(0xFFF6EDF4);
        cancel.setGravity(Gravity.CENTER);
        cancel.setPadding(dp(26), dp(16), dp(26), dp(16));
        cancel.setOnClickListener(v -> finish());
        FrameLayout.LayoutParams cp = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        cp.bottomMargin = dp(28);
        root.addView(cancel, cp);

        setContentView(root);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (hasCamera()) startCamera();
        else if (Build.VERSION.SDK_INT >= 23) {
            if (!askedPermission) {
                askedPermission = true;
                requestPermissions(new String[]{Manifest.permission.CAMERA}, REQ_CAMERA);
            } else {
                showCameraDenied();
            }
        }
    }

    private boolean hasCamera() {
        return Build.VERSION.SDK_INT < 23
                || checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED;
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] granted) {
        super.onRequestPermissionsResult(code, perms, granted);
        if (code != REQ_CAMERA) return;
        if (granted.length > 0 && granted[0] == PackageManager.PERMISSION_GRANTED) {
            startCamera();
            return;
        }
        boolean askAgain = Build.VERSION.SDK_INT >= 23
                && shouldShowRequestPermissionRationale(Manifest.permission.CAMERA);
        if (askAgain) {
            hint.setText("Без камеры QR-код не просканировать");
            new AlertDialog.Builder(this)
                    .setTitle("Нужна камера")
                    .setMessage("Разреши zmdrop доступ к камере — иначе QR с экрана ПК не прочитать.")
                    .setPositiveButton("Разрешить", (d, w) -> requestPermissions(
                            new String[]{Manifest.permission.CAMERA}, REQ_CAMERA))
                    .setNegativeButton("Закрыть", (d, w) -> finish())
                    .show();
        } else {
            showCameraDenied();
        }
    }

    private void showCameraDenied() {
        hint.setText("Камера запрещена — нажми, чтобы открыть настройки");
        hint.setOnClickListener(v -> {
            try {
                startActivity(new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:" + getPackageName())));
            } catch (Exception ignored) { }
        });
    }

    // ------------------------------------------------------------------ camera

    @Override
    public void surfaceCreated(SurfaceHolder holder) {
        startCamera();
    }

    @Override
    public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) { }

    @Override
    public void surfaceDestroyed(SurfaceHolder holder) {
        releaseCamera();
    }

    private void startCamera() {
        if (cameraStarted || found) return;
        cameraStarted = true;
        if (preview.getHolder().getSurface() == null || !preview.getHolder().getSurface().isValid()) {
            cameraStarted = false;
            return; // surfaceCreated позовёт снова
        }
        try {
            int id = pickCamera();
            camera = Camera.open(id);
            Camera.getCameraInfo(id, cameraInfo);
        } catch (Exception e) {
            cameraStarted = false;
            hint.setText("Камера занята другим приложением");
            return;
        }
        try {
            Camera.Parameters p = camera.getParameters();
            Camera.Size best = chooseSize(p.getSupportedPreviewSizes());
            frameSize = best;
            p.setPreviewSize(best.width, best.height);
            p.setPreviewFormat(ImageFormat.NV21);
            List<String> focus = p.getSupportedFocusModes();
            if (focus != null) {
                if (focus.contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE))
                    p.setFocusMode(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE);
                else if (focus.contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_VIDEO))
                    p.setFocusMode(Camera.Parameters.FOCUS_MODE_CONTINUOUS_VIDEO);
            }
            camera.setParameters(p);
            camera.setDisplayOrientation(displayOrientation());
            camera.setPreviewDisplay(preview.getHolder());
            int bufferSize = best.width * best.height * 3 / 2;
            camera.addCallbackBuffer(new byte[bufferSize]);
            camera.addCallbackBuffer(new byte[bufferSize]);
            camera.setPreviewCallbackWithBuffer(this);
            camera.startPreview();
            if (worker == null) {
                running = true;
                worker = new Thread(this::decodeLoop, "qr-decode");
                worker.start();
            }
        } catch (Exception e) {
            releaseCamera();
            hint.setText("Не удалось включить камеру");
        }
    }

    private int pickCamera() {
        int count = Camera.getNumberOfCameras();
        for (int i = 0; i < count; i++) {
            Camera.CameraInfo info = new Camera.CameraInfo();
            Camera.getCameraInfo(i, info);
            if (info.facing == Camera.CameraInfo.CAMERA_FACING_BACK) return i;
        }
        return 0;
    }

    private Camera.Size chooseSize(List<Camera.Size> sizes) {
        Camera.Size best = null;
        for (Camera.Size s : sizes) {
            if (s.width > 1280 || s.height > 960) continue;
            if (best == null || s.width * s.height > best.width * best.height) best = s;
        }
        if (best != null) return best;
        // камера отдаёт только огромные размеры — берём самый маленький
        best = sizes.get(0);
        for (Camera.Size s : sizes) {
            if (s.width * s.height < best.width * best.height) best = s;
        }
        return best;
    }

    private int displayOrientation() {
        int degrees;
        switch (getWindowManager().getDefaultDisplay().getRotation()) {
            case Surface.ROTATION_90: degrees = 90; break;
            case Surface.ROTATION_180: degrees = 180; break;
            case Surface.ROTATION_270: degrees = 270; break;
            default: degrees = 0;
        }
        if (cameraInfo.facing == Camera.CameraInfo.CAMERA_FACING_FRONT) {
            int r = (cameraInfo.orientation + degrees) % 360;
            return (360 - r) % 360;
        }
        return (cameraInfo.orientation - degrees + 360) % 360;
    }

    private void releaseCamera() {
        running = false;
        if (worker != null) {
            worker.interrupt();
            worker = null;
        }
        frames.clear();
        Camera c = camera;
        camera = null;
        cameraStarted = false;
        if (c != null) {
            try {
                c.setPreviewCallbackWithBuffer(null);
                c.stopPreview();
            } catch (Exception ignored) { }
            try { c.release(); } catch (Exception ignored) { }
        }
    }

    // ------------------------------------------------------------------ decode

    @Override
    public void onPreviewFrame(byte[] data, Camera cam) {
        if (!running || found || data == null) {
            if (data != null) {
                try { cam.addCallbackBuffer(data); } catch (Exception ignored) { }
            }
            return;
        }
        if (!frames.offer(data)) {
            try { cam.addCallbackBuffer(data); } catch (Exception ignored) { }
        }
    }

    private void decodeLoop() {
        while (running) {
            byte[] data;
            try {
                data = frames.poll(200, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                return;
            }
            if (data == null) continue;
            Camera.Size size = frameSize;
            String text = null;
            if (size != null && data.length >= size.width * size.height) {
                try {
                    PlanarYUVLuminanceSource src = new PlanarYUVLuminanceSource(
                            data, size.width, size.height, 0, 0, size.width, size.height, false);
                    Result r = reader.decode(new BinaryBitmap(new HybridBinarizer(src)), hints);
                    text = r.getText();
                } catch (NotFoundException ignored) {
                } catch (Exception ignored) { }
            }
            Camera c = camera;
            if (c != null && !found) {
                try { c.addCallbackBuffer(data); } catch (Exception ignored) { }
            }
            if (text != null && !text.isEmpty()) {
                found = true;
                final String result = text;
                runOnUiThread(() -> done(result));
                return;
            }
        }
    }

    private void done(String text) {
        if (isFinishing()) return;
        try {
            Vibrator v = (Vibrator) getSystemService(Context.VIBRATOR_SERVICE);
            if (v != null) v.vibrate(60);
        } catch (Exception ignored) { }
        setResult(RESULT_OK, new Intent().putExtra(EXTRA_RESULT, text));
        finish();
    }

    @Override
    protected void onPause() {
        super.onPause();
        releaseCamera();
    }

    @Override
    protected void onDestroy() {
        releaseCamera();
        super.onDestroy();
    }

    // ------------------------------------------------------------------ ui

    private int accentColor() {
        SharedPreferences p = getSharedPreferences("zmdrop", MODE_PRIVATE);
        String a = p.getString("look_accent", "");
        if (a != null && a.matches("#[0-9a-fA-F]{6}")) {
            try {
                return (int) (0xFF000000L | Long.parseLong(a.substring(1), 16));
            } catch (Exception ignored) { }
        }
        if ("porcelain".equals(p.getString("look_theme", "night"))) return 0xFFF2553D;
        if ("port".equals(p.getString("look_theme", "night"))) return 0xFF8FE3D2;
        if ("manga".equals(p.getString("look_theme", "night"))) return 0xFFFFFFFF;
        return 0xFFFFB38A;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    /** Затемнение вокруг рамки и уголки-скобки в акцентном цвете. */
    private static final class Overlay extends View {
        private final Paint scrim = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);

        Overlay(Context ctx, int accent) {
            super(ctx);
            scrim.setColor(0xB3000000);
            line.setColor(accent);
            float d = ctx.getResources().getDisplayMetrics().density;
            line.setStrokeWidth(Math.max(2f, 4f * d));
            line.setStyle(Paint.Style.STROKE);
            line.setStrokeCap(Paint.Cap.ROUND);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int w = getWidth(), h = getHeight();
            float side = Math.min(w, h) * 0.68f;
            float left = (w - side) / 2f;
            float top = h * 0.44f - side / 2f;
            float right = left + side, bottom = top + side;

            canvas.drawRect(0, 0, w, top, scrim);
            canvas.drawRect(0, bottom, w, h, scrim);
            canvas.drawRect(0, top, left, bottom, scrim);
            canvas.drawRect(right, top, w, bottom, scrim);

            float arm = side * 0.18f;
            float inset = side * 0.02f;
            float l = left + inset, t = top + inset, r = right - inset, b = bottom - inset;
            canvas.drawLine(l, t + arm, l, t, line);
            canvas.drawLine(l, t, l + arm, t, line);
            canvas.drawLine(r - arm, t, r, t, line);
            canvas.drawLine(r, t, r, t + arm, line);
            canvas.drawLine(l, b - arm, l, b, line);
            canvas.drawLine(l, b, l + arm, b, line);
            canvas.drawLine(r - arm, b, r, b, line);
            canvas.drawLine(r, b, r, b - arm, line);
        }
    }
}
