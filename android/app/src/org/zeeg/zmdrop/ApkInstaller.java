package org.zeeg.zmdrop;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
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
            Toast.makeText(act, "Разреши установку из этого источника и нажми ещё раз",
                    Toast.LENGTH_LONG).show();
            try {
                Intent s = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + act.getPackageName()));
                s.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                act.startActivity(s);
            } catch (Exception e) {
                Toast.makeText(act,
                        "Открой: Настройки → Приложения → zmdrop → Установка неизвестных приложений",
                        Toast.LENGTH_LONG).show();
            }
            return;
        }

        Toast.makeText(act, "Готовлю установку…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            try {
                File dir = new File(act.getCacheDir(), "install");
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

                final Uri apk = ApkProvider.uriFor(act, out);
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
