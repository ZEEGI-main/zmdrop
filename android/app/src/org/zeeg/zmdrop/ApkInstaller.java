package org.zeeg.zmdrop;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;

/** Копирует скачанный APK в кэш и открывает системный установщик. */
final class ApkInstaller {

    private ApkInstaller() { }

    static void install(final Activity act, final Uri source) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                && !act.getPackageManager().canRequestPackageInstalls()) {
            Toast.makeText(act, "Нет разрешения на установку APK", Toast.LENGTH_LONG).show();
            return;
        }

        Toast.makeText(act, "Готовлю установку…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            try {
                // до Android 7 установщик не умеет content://, ему нужен обычный файл
                // на общей памяти (её системный установщик прочитает сам)
                boolean legacy = Build.VERSION.SDK_INT < Build.VERSION_CODES.N
                        && act.getExternalCacheDir() != null;
                File dir = new File(legacy ? act.getExternalCacheDir() : act.getCacheDir(), "install");
                dir.mkdirs();
                File[] old = dir.listFiles();
                if (old != null) for (File f : old) f.delete();

                File out = new File(dir, "zmdrop-update.apk");
                try (InputStream in = act.getContentResolver().openInputStream(source);
                     OutputStream os = new FileOutputStream(out)) {
                    if (in == null) throw new Exception("нет доступа к скачанному файлу");
                    byte[] buf = new byte[64 * 1024];
                    int n;
                    while ((n = in.read(buf)) > 0) os.write(buf, 0, n);
                }

                final Uri apk = legacy ? Uri.fromFile(out) : ApkProvider.uriFor(act, out);
                act.runOnUiThread(() -> {
                    try {
                        Intent i = new Intent(Intent.ACTION_VIEW)
                                .setDataAndType(apk, ApkProvider.MIME)
                                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                                        | Intent.FLAG_ACTIVITY_NEW_TASK);
                        act.startActivity(i);
                    } catch (Exception e) {
                        Toast.makeText(act, "Установщик не открылся: " + e.getMessage(),
                                Toast.LENGTH_LONG).show();
                    }
                });
            } catch (Exception e) {
                act.runOnUiThread(() -> Toast.makeText(act,
                        "Не удалось подготовить APK: " + e.getMessage(),
                        Toast.LENGTH_LONG).show());
            }
        }, "apk-install").start();
    }
}
