package org.zeeg.zmdrop;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.os.IBinder;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import android.webkit.MimeTypeMap;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLDecoder;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Фоновый загрузчик: качает в папку, выбранную через ACTION_OPEN_DOCUMENT_TREE,
 * с поддержкой Range/докачки и прогрессом в уведомлении.
 */
public class DownloadService extends Service {

    public static final String ACTION_ENQUEUE = "org.zeeg.drop.ENQUEUE";
    public static final String EXTRA_URL = "url";
    public static final String EXTRA_MIME = "mime";
    public static final String EXTRA_DISP = "disposition";

    private static final String CHANNEL = "drop";
    private static final int FG_ID = 1;
    private static final Pattern P_NAME_STAR =
            Pattern.compile("filename\\*=UTF-8''([^;]+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern P_NAME =
            Pattern.compile("filename\\s*=\\s*\"?([^\";]+)\"?", Pattern.CASE_INSENSITIVE);

    private ExecutorService exec;
    private final AtomicInteger active = new AtomicInteger(0);
    private volatile int notifyId = 1000;

    public static void enqueue(Context ctx, String url, String mime, String disposition) {
        Intent i = new Intent(ctx, DownloadService.class);
        i.setAction(ACTION_ENQUEUE);
        i.putExtra(EXTRA_URL, url);
        i.putExtra(EXTRA_MIME, mime);
        i.putExtra(EXTRA_DISP, disposition);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) ctx.startForegroundService(i);
        else ctx.startService(i);
    }

    @Override
    public void onCreate() {
        super.onCreate();
        exec = Executors.newSingleThreadExecutor();
        createChannel();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null || !ACTION_ENQUEUE.equals(intent.getAction())) {
            stopSelf(startId);
            return START_NOT_STICKY;
        }
        startForeground(FG_ID, build("Скачивание", "Подготовка…", 0, 0, null));
        active.incrementAndGet();
        exec.submit(() -> {
            try {
                process(intent);
            } finally {
                if (active.decrementAndGet() == 0) {
                    stopForeground(true);
                    stopSelf();
                }
            }
        });
        return START_NOT_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onDestroy() {
        exec.shutdownNow();
        super.onDestroy();
    }

    // ------------------------------------------------------------------ download

    private void process(Intent intent) {
        String url = intent.getStringExtra(EXTRA_URL);
        String mime = intent.getStringExtra(EXTRA_MIME);
        String disp = intent.getStringExtra(EXTRA_DISP);
        String name = displayName(disp, url, mime);
        Uri tree = treeUri(this);
        if (tree == null) {
            notifyDone(name, "Папка для загрузок не выбрана", null, null);
            DownloadPanel.send(this, name, 0, -1, DownloadPanel.FAILED, "Папка для загрузок не выбрана");
            return;
        }

        DownloadPanel.send(this, name, 0, -1, DownloadPanel.RUNNING, "Подготовка…");
        Uri dirUri = DocumentsContract.buildDocumentUriUsingTree(
                tree, DocumentsContract.getTreeDocumentId(tree));
        Uri partUri = null;
        long written = 0;
        long total = -1;
        HttpURLConnection conn = null;

        try {
            String finalName = uniqueName(dirUri, name, true);
            String partName = finalName + ".part";
            partUri = findChild(dirUri, partName);
            if (partUri == null) {
                partUri = DocumentsContract.createDocument(getContentResolver(), dirUri,
                        "application/octet-stream", partName);
            }
            if (partUri == null) throw new IllegalStateException("нет доступа к папке");

            written = fileSize(partUri);
            if (written > 0 && !supportsAppend(partUri)) {
                reset(partUri);
                written = 0;
            }
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(30000);
            conn.setRequestProperty("User-Agent", "zmdrop-android/1.7");
            if (written > 0) conn.setRequestProperty("Range", "bytes=" + written + "-");
            int code = conn.getResponseCode();
            if (code == 416) {
                // сервер уже отдал всё: считаем файл готовым
                finish(partUri, finalName, mime, "Готово");
                return;
            }
            if (written > 0 && code == 200) {
                // Range не поддержан — начинаем сначала
                written = 0;
                reset(partUri);
            } else if (code / 100 != 2 && code != 206) {
                throw new IllegalStateException("HTTP " + code);
            }
            if (code == 206) {
                total = totalFromRange(conn.getHeaderField("Content-Range"), written);
            }
            if (total < 0) {
                long len = -1;   // getContentLengthLong() — только с Android 7
                try { len = Long.parseLong(conn.getHeaderField("Content-Length")); } catch (Exception ignored) { }
                if (len > 0) total = written + len;
            }
            if (mime == null || mime.isEmpty() || "*/*".equals(mime))
                mime = conn.getContentType();

            long lastNotify = 0;
            byte[] buf = new byte[64 * 1024];
            try (InputStream in = conn.getInputStream();
                 OutputStream out = getContentResolver().openOutputStream(partUri, written > 0 ? "wa" : "wt")) {
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    written += n;
                    long now = System.currentTimeMillis();
                    if (now - lastNotify > 400) {
                        lastNotify = now;
                        update(name, written, total);
                    }
                }
                out.flush();
            }
            if (total > 0 && written < total) {
                throw new IllegalStateException("оборвалось: " + written + " из " + total);
            }
            finish(partUri, finalName, mime, "Готово · " + human(written));
        } catch (Throwable e) {   // и Error тоже: иначе исполнитель проглотит его молча
            String msg = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            if (written == 0 && partUri != null) {
                try { DocumentsContract.deleteDocument(getContentResolver(), partUri); } catch (Exception ignored) { }
            }
            String err = "Ошибка: " + msg + (written > 0 ? " · можно докачать" : "");
            notifyDone(name, err, null, null);
            DownloadPanel.send(this, name, written, total, DownloadPanel.FAILED, err);
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private void finish(Uri partUri, String finalName, String mime, String text) {
        ContentResolver cr = getContentResolver();
        Uri out = null;
        try {
            out = DocumentsContract.renameDocument(cr, partUri, finalName);
        } catch (Exception ignored) { }
        if (out == null) {
            try {
                Uri tree = treeUri(this);
                Uri dir = DocumentsContract.buildDocumentUriUsingTree(
                        tree, DocumentsContract.getTreeDocumentId(tree));
                out = DocumentsContract.renameDocument(cr, partUri, uniqueName(dir, finalName, false));
            } catch (Exception ignored) { }
        }
        Uri shown = out != null ? out : partUri;
        Intent view = new Intent(Intent.ACTION_VIEW)
                .setDataAndType(shown, mime == null ? "*/*" : mime)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);

        PendingIntent install = null;
        if (isApk(finalName, mime)) {
            getSharedPreferences("zmdrop", MODE_PRIVATE).edit()
                    .putString("last_apk_uri", shown.toString())
                    .putString("last_apk_name", finalName).apply();

            // тап по уведомлению и кнопка «Установить» ведут в приложение
            view = new Intent(this, MainActivity.class)
                    .putExtra(MainActivity.EXTRA_INSTALL_URI, shown.toString())
                    .putExtra(MainActivity.EXTRA_INSTALL_NAME, finalName)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            install = PendingIntent.getActivity(this, 3000 + notifyId, view,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

            Intent ready = new Intent(MainActivity.ACTION_APK_READY)
                    .setPackage(getPackageName())
                    .putExtra(MainActivity.EXTRA_INSTALL_URI, shown.toString())
                    .putExtra(MainActivity.EXTRA_INSTALL_NAME, finalName);
            sendBroadcast(ready);
        }
        notifyDone(finalName, text, view, install);
        DownloadPanel.send(this, finalName, 1, 1, DownloadPanel.FINISHED, "Готово · " + text);
    }

    private static boolean isApk(String name, String mime) {
        return (name != null && name.toLowerCase(Locale.ROOT).endsWith(".apk"))
                || ApkProvider.MIME.equals(mime);
    }

    private boolean supportsAppend(Uri part) {
        try (OutputStream o = getContentResolver().openOutputStream(part, "wa")) {
            return o != null;
        } catch (Exception e) {
            return false;
        }
    }

    private void reset(Uri part) {
        try (OutputStream o = getContentResolver().openOutputStream(part, "wt")) {
            // truncate
        } catch (Exception ignored) { }
    }

    private long fileSize(Uri uri) {
        try (ParcelFileDescriptor p = getContentResolver().openFileDescriptor(uri, "r")) {
            return p == null ? 0 : p.getStatSize();
        } catch (Exception e) {
            return 0;
        }
    }

    // ------------------------------------------------------------------ naming

    private String displayName(String disp, String url, String mime) {
        String n = null;
        if (disp != null) {
            Matcher star = P_NAME_STAR.matcher(disp);
            if (star.find()) {
                try { n = URLDecoder.decode(star.group(1), "UTF-8"); } catch (Exception ignored) { }
            }
            if (n == null) {
                Matcher plain = P_NAME.matcher(disp);
                if (plain.find()) {
                    try { n = URLDecoder.decode(plain.group(1), "UTF-8"); } catch (Exception ignored) { }
                }
            }
        }
        if (n == null || n.isEmpty()) {
            Uri u = Uri.parse(url);
            String p = u.getQueryParameter("path");
            if (p != null) {
                p = URLDecoder.decode(p);
                n = p.substring(p.lastIndexOf('/') + 1);
            } else {
                n = u.getLastPathSegment();
            }
        }
        if (n == null || n.trim().isEmpty()) n = "file";
        n = n.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_").trim();
        if (n.length() > 150) {
            String ext = "";
            int dot = n.lastIndexOf('.');
            if (dot > 0 && n.length() - dot <= 12) ext = n.substring(dot);
            n = n.substring(0, 150 - ext.length()) + ext;
        }
        if (!n.contains(".") && mime != null) {
            String ext = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime);
            if (ext != null) n = n + "." + ext;
        }
        return n;
    }

    private String uniqueName(Uri dir, String name, boolean includePart) {
        Set<String> names = childNames(dir);
        if (!names.contains(name)) return name;
        String stem = name, ext = "";
        int dot = name.lastIndexOf('.');
        if (dot > 0) { stem = name.substring(0, dot); ext = name.substring(dot); }
        for (int i = 1; i < 1000; i++) {
            String cand = stem + " (" + i + ")" + ext;
            if (!names.contains(cand)) return cand;
        }
        return stem + "-" + System.currentTimeMillis() + ext;
    }

    private Set<String> childNames(Uri dir) {
        Set<String> out = new HashSet<>();
        try (android.database.Cursor c = getContentResolver().query(
                DocumentsContract.buildChildDocumentsUriUsingTree(dir, DocumentsContract.getDocumentId(dir)),
                new String[]{DocumentsContract.Document.COLUMN_DISPLAY_NAME}, null, null, null)) {
            if (c != null) while (c.moveToNext()) out.add(c.getString(0));
        } catch (Exception ignored) { }
        return out;
    }

    private Uri findChild(Uri dir, String name) {
        try (android.database.Cursor c = getContentResolver().query(
                DocumentsContract.buildChildDocumentsUriUsingTree(dir, DocumentsContract.getDocumentId(dir)),
                new String[]{DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                        DocumentsContract.Document.COLUMN_DISPLAY_NAME}, null, null, null)) {
            if (c != null) {
                while (c.moveToNext()) {
                    if (name.equals(c.getString(1))) {
                        return DocumentsContract.buildDocumentUriUsingTree(dir, c.getString(0));
                    }
                }
            }
        } catch (Exception ignored) { }
        return null;
    }

    // ------------------------------------------------------------------ props

    private static long totalFromRange(String cr, long start) {
        if (cr == null) return -1;
        Matcher m = Pattern.compile("/(\\d+)").matcher(cr);
        return m.find() ? Long.parseLong(m.group(1)) : -1;
    }

    static String human(long n) {
        if (n < 1024) return n + " Б";
        double v = n;
        String[] u = {"КБ", "МБ", "ГБ", "ТБ"};
        int i = -1;
        while (v >= 1024 && i < u.length - 1) { v /= 1024; i++; }
        return String.format(Locale.ROOT, v >= 10 ? "%.0f %s" : "%.1f %s", v, u[i]);
    }

    static Uri treeUri(Context ctx) {
        SharedPreferences p = ctx.getSharedPreferences("zmdrop", Context.MODE_PRIVATE);
        String s = p.getString("tree", null);
        return s == null ? null : Uri.parse(s);
    }

    // ------------------------------------------------------------------ notif

    private void createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
        NotificationManager nm = getSystemService(NotificationManager.class);
        NotificationChannel ch = new NotificationChannel(CHANNEL, "zmdrop", NotificationManager.IMPORTANCE_DEFAULT);
        ch.setDescription("Загрузки drop");
        ch.setShowBadge(false);
        nm.createNotificationChannel(ch);
    }

    private Notification build(String title, String text, long done, long total, PendingIntent pi) {
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
            b = new Notification.Builder(this, CHANNEL);
        else b = new Notification.Builder(this);
        b.setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle(title)
                .setContentText(text)
                .setOngoing(total > 0 && done < total);
        if (total > 0) {
            b.setProgress(100, (int) Math.min(100, done * 100 / total), false);
        } else {
            b.setProgress(0, 0, true);
        }
        if (pi != null) b.setContentIntent(pi);
        return b.build();
    }

    private void update(String name, long done, long total) {
        String text = total > 0 ? human(done) + " из " + human(total) : human(done);
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        nm.notify(FG_ID, build("Скачивание: " + name, text, done, total, null));
        DownloadPanel.send(this, name, done, total, DownloadPanel.RUNNING, null);
    }

    private void notifyDone(String name, String text, Intent view, PendingIntent install) {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(this, CHANNEL)
                : new Notification.Builder(this);
        b.setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle(name)
                .setContentText(text)
                .setAutoCancel(true);
        PendingIntent pi = null;
        if (view != null) {
            pi = PendingIntent.getActivity(this, notifyId, view,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            b.setContentIntent(pi);
        }
        if (install != null) {
            b.addAction(android.R.drawable.stat_sys_download_done, "Установить", install);
        }
        nm.notify(notifyId++, b.build());
    }

}
