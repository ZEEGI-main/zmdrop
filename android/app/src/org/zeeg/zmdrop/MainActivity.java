package org.zeeg.zmdrop;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.DocumentsContract;
import android.provider.Settings;
import android.view.KeyEvent;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import org.json.JSONObject;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.util.Enumeration;

public class MainActivity extends Activity {

    public static final String EXTRA_INSTALL_URI = "install_uri";
    public static final String EXTRA_INSTALL_NAME = "install_name";
    public static final String ACTION_APK_READY = "org.zeeg.zmdrop.APK_READY";

    private static final int REQ_FILE = 1001;
    private static final int REQ_TREE = 1002;
    private static final int REQ_NOTIF = 1003;
    private static final int DISCOVERY_PORT = 47821;

    private WebView web;
    private ValueCallback<Uri[]> pendingFiles;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private SharedPreferences prefs;
    private BroadcastReceiver apkReady;
    private Uri pendingInstallUri;
    private String pendingInstallName;
    private Uri pendingPermissionUri;
    private String pendingPermissionName;
    private volatile boolean connecting = false;

    private String pendingUrl, pendingMime, pendingDisp;
    private boolean hasPendingDownload = false;

    private final String CONNECTING_HTML =
        "<!doctype html><html><head><meta name='viewport' content='width=device-width,initial-scale=1'>" +
        "<style>html,body{margin:0;height:100%;background:#0b0f17;color:#e8edf7;" +
        "font-family:system-ui,-apple-system,'Segoe UI',Roboto,sans-serif;display:grid;place-items:center}" +
        "body{background:radial-gradient(900px 600px at 20% 0%,rgba(94,234,212,.16),transparent 60%)," +
        "radial-gradient(800px 600px at 100% 100%,rgba(129,140,248,.18),transparent 60%),#0b0f17}" +
        ".box{text-align:center;padding:24px}.logo{font-size:40px;font-weight:800;letter-spacing:-1px;" +
        "background:linear-gradient(100deg,#5eead4,#818cf8);-webkit-background-clip:text;background-clip:text;color:transparent}" +
        ".sp{width:30px;height:30px;margin:22px auto 0;border-radius:50%;border:3px solid rgba(255,255,255,.12);" +
        "border-top-color:#5eead4;animation:s 1s linear infinite}@keyframes s{to{transform:rotate(360deg)}}" +
        ".hint{color:#8b97ad;font-size:13px;margin-top:16px}</style></head><body><div class='box'>" +
        "<div class='logo'>zmdrop</div><div class='sp'></div><div class='hint'>ищу компьютер в сети…</div>" +
        "</div></body></html>";

    private final String ERROR_HTML =
        "<!doctype html><html><head><meta name='viewport' content='width=device-width,initial-scale=1'>" +
        "<style>html,body{margin:0;min-height:100%;background:#0b0f17;color:#e8edf7;" +
        "font-family:system-ui,-apple-system,'Segoe UI',Roboto,sans-serif}" +
        "body{background:radial-gradient(900px 600px at 20% 0%,rgba(94,234,212,.14),transparent 60%)," +
        "radial-gradient(800px 600px at 100% 100%,rgba(129,140,248,.16),transparent 60%),#0b0f17;" +
        "display:flex;align-items:center;justify-content:center;padding:24px;box-sizing:border-box}" +
        ".card{max-width:420px;width:100%;text-align:center}.logo{font-size:40px;font-weight:800;letter-spacing:-1px;" +
        "background:linear-gradient(100deg,#5eead4,#818cf8);-webkit-background-clip:text;background-clip:text;color:transparent}" +
        "h2{font-size:18px;margin:18px 0 6px}p{color:#8b97ad;font-size:13.5px;margin:0 0 20px;line-height:1.5}" +
        "input{width:100%;box-sizing:border-box;background:rgba(255,255,255,.05);border:1px solid rgba(255,255,255,.12);" +
        "color:#e8edf7;font-size:15px;padding:13px 14px;border-radius:13px;outline:none;margin-bottom:10px}" +
        "input:focus{border-color:#5eead4}" +
        ".b{display:block;width:100%;box-sizing:border-box;padding:14px;border-radius:13px;border:0;font-size:15px;" +
        "font-weight:600;margin-top:8px;background:linear-gradient(120deg,#5eead4,#818cf8);color:#07111a}" +
        ".b.ghost{background:rgba(255,255,255,.05);color:#e8edf7;border:1px solid rgba(255,255,255,.12)}" +
        "</style></head><body><div class='card'><div class='logo'>zmdrop</div>" +
        "<h2>Компьютер не найден</h2>" +
        "<p>Телефон и ПК должны быть в одной сети. Адрес и токен показывает ПК: " +
        "<b>zmdrop --show</b>. Токен вводится один раз и запоминается.</p>" +
        "<input id='ip' placeholder='192.168.1.10:47820' autocapitalize='off' autocorrect='off' spellcheck='false'>" +
        "<input id='token' value='%TOKEN%' placeholder='токен' autocapitalize='off' autocorrect='off' spellcheck='false'>" +
        "<button class='b' onclick=\"ZMDropBridge.connect(document.getElementById('ip').value, document.getElementById('token').value)\">Подключиться</button>" +
        "<button class='b ghost' onclick='ZMDropBridge.retry()'>Искать снова</button></div></body></html>";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = getSharedPreferences("zmdrop", MODE_PRIVATE);

        web = new WebView(this);
        web.setBackgroundColor(0xFF0B0F17);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        s.setUseWideViewPort(true);
        s.setLoadWithOverviewMode(true);

        web.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                try {
                    String cookie = android.webkit.CookieManager.getInstance().getCookie(url);
                    if (cookie != null) {
                        java.util.regex.Matcher m = java.util.regex.Pattern
                                .compile("(?:^|;\\s*)zmdrop_token=([^;]+)").matcher(cookie);
                        if (m.find()) {
                            String tok = Uri.decode(m.group(1));
                            if (!tok.equals(prefs.getString("token", ""))) {
                                prefs.edit().putString("token", tok).apply();
                            }
                        }
                    }
                } catch (Exception ignored) { }
            }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> cb,
                                             FileChooserParams params) {
                if (pendingFiles != null) pendingFiles.onReceiveValue(null);
                pendingFiles = cb;
                try {
                    Intent i = params.createIntent();
                    i.addCategory(Intent.CATEGORY_OPENABLE);
                    startActivityForResult(i, REQ_FILE);
                    return true;
                } catch (Exception e) {
                    pendingFiles = null;
                    return false;
                }
            }
        });

        web.addJavascriptInterface(new Bridge(), "ZMDropBridge");

        web.setDownloadListener((url, userAgent, disposition, mime, length) ->
                startDownload(url, mime, disposition));

        apkReady = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                String uri = intent.getStringExtra(EXTRA_INSTALL_URI);
                String name = intent.getStringExtra(EXTRA_INSTALL_NAME);
                if (uri == null) return;
                pendingInstallUri = Uri.parse(uri);
                pendingInstallName = name;
                if (hasWindowFocus()) {
                    showInstallDialog(pendingInstallUri, pendingInstallName);
                    pendingInstallUri = null;
                }
            }
        };
        IntentFilter filter = new IntentFilter(ACTION_APK_READY);
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(apkReady, filter, Context.RECEIVER_NOT_EXPORTED);
            } else {
                registerReceiver(apkReady, filter);
            }
        } catch (Exception ignored) { }

        setContentView(web);
        if (savedInstanceState == null) handleInstallIntent(getIntent());
        showConnecting();
        connectAsync();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleInstallIntent(intent);
    }

    private void handleInstallIntent(Intent intent) {
        if (intent == null) return;
        String uri = intent.getStringExtra(EXTRA_INSTALL_URI);
        if (uri == null) return;
        pendingInstallUri = Uri.parse(uri);
        pendingInstallName = intent.getStringExtra(EXTRA_INSTALL_NAME);
        intent.removeExtra(EXTRA_INSTALL_URI);
        intent.removeExtra(EXTRA_INSTALL_NAME);
        if (hasWindowFocus()) beginInstall(pendingInstallUri, pendingInstallName);
    }

    private void showInstallDialog(final Uri uri, final String name) {
        if (isFinishing() || (Build.VERSION.SDK_INT >= 17 && isDestroyed())) return;
        new AlertDialog.Builder(this)
                .setTitle("Установить APK?")
                .setMessage(name == null ? "Скачанный файл" : name)
                .setPositiveButton("Установить", (d, w) -> beginInstall(uri, name))
                .setNegativeButton("Позже", null)
                .show();
    }

    /** Установка с запросом разрешения «неизвестные источники» и автопродолжением. */
    private void beginInstall(final Uri uri, final String name) {
        pendingInstallUri = null;
        pendingInstallName = null;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                && !getPackageManager().canRequestPackageInstalls()) {
            pendingPermissionUri = uri;
            pendingPermissionName = name;
            new AlertDialog.Builder(this)
                    .setTitle("Разрешить установку APK?")
                    .setMessage("Android должен разрешить zmdrop устанавливать приложения. "
                            + "После разрешения установка продолжится сама.")
                    .setPositiveButton("Разрешить", (d, w) -> openInstallSettings())
                    .setNegativeButton("Отмена", (d, w) -> {
                        pendingPermissionUri = null;
                        pendingPermissionName = null;
                    })
                    .show();
            return;
        }
        ApkInstaller.install(this, uri);
    }

    private void openInstallSettings() {
        try {
            Intent s = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + getPackageName()));
            startActivity(s);
        } catch (Exception e) {
            toast("Открой: Настройки → Приложения → zmdrop → Установка неизвестных приложений");
            pendingPermissionUri = null;
            pendingPermissionName = null;
        }
    }

    // ------------------------------------------------------------------ download

    private void startDownload(String url, String mime, String disposition) {
        if (Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, REQ_NOTIF);
        }
        if (DownloadService.treeUri(this) == null) {
            pendingUrl = url;
            pendingMime = mime;
            pendingDisp = disposition;
            hasPendingDownload = true;
            toast("Выбери папку для загрузок");
            chooseFolder();
            return;
        }
        DownloadService.enqueue(this, url, mime, disposition);
        toast("Скачиваю…");
    }

    private void chooseFolder() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);
        try {
            startActivityForResult(i, REQ_TREE);
        } catch (Exception e) {
            toast("Нет приложения для выбора папки");
        }
    }

    private void showSettings() {
        String folder = folderLabel();
        new AlertDialog.Builder(this)
                .setTitle("Папка загрузок")
                .setMessage(folder == null
                        ? "Папка ещё не выбрана. При первом скачивании телефон спросит, куда сохранять."
                        : "Сейчас: " + folder)
                .setPositiveButton("Сменить папку", (d, w) -> chooseFolder())
                .setNegativeButton("Закрыть", null)
                .show();
    }

    private String folderLabel() {
        Uri tree = DownloadService.treeUri(this);
        if (tree == null) return null;
        try {
            Uri doc = DocumentsContract.buildDocumentUriUsingTree(
                    tree, DocumentsContract.getTreeDocumentId(tree));
            try (Cursor c = getContentResolver().query(doc,
                    new String[]{DocumentsContract.Document.COLUMN_DISPLAY_NAME}, null, null, null)) {
                if (c != null && c.moveToFirst()) return c.getString(0);
            }
        } catch (Exception ignored) { }
        String id = DocumentsContract.getTreeDocumentId(tree);
        return id == null ? tree.toString() : id.replace(':', '/');
    }

    // ------------------------------------------------------------------ connect

    private void showConnecting() {
        web.loadDataWithBaseURL("http://drop.local/", CONNECTING_HTML, "text/html", "utf-8", null);
    }

    private void showError() {
        String tok = prefs.getString("token", "");
        tok = tok.replace("&", "&amp;").replace("<", "&lt;")
                 .replace(">", "&gt;").replace("'", "&#39;").replace("\"", "&quot;");
        web.loadDataWithBaseURL("http://drop.local/",
                ERROR_HTML.replace("%TOKEN%", tok), "text/html", "utf-8", null);
    }

    private void connectAsync() {
        if (connecting) return;
        connecting = true;
        final String token = prefs.getString("token", "");
        if (token.isEmpty()) {
            ui.post(() -> {
                showError();
                connecting = false;
            });
            return;
        }
        new Thread(() -> {
            String saved = prefs.getString("url", null);
            if (saved != null && ping(saved)) {
                load(saved);
                connecting = false;
                return;
            }
            final String found = discover();
            ui.post(() -> {
                if (found != null) {
                    prefs.edit().putString("url", found).apply();
                    load(found);
                } else {
                    showError();
                }
                connecting = false;
            });
        }, "drop-connect").start();
    }

    private String authed(String base) {
        String b = base.replaceAll("/+$", "");
        String token = prefs.getString("token", "");
        if (token.isEmpty()) return b + "/";
        return b + "/?t=" + Uri.encode(token);
    }

    private void load(final String url) {
        ui.post(() -> web.loadUrl(authed(url)));
    }

    private boolean ping(String base) {
        try {
            URL u = new URL(base + "/api/ping");
            HttpURLConnection c = (HttpURLConnection) u.openConnection();
            c.setConnectTimeout(1200);
            c.setReadTimeout(1200);
            c.setRequestMethod("GET");
            int code = c.getResponseCode();
            c.disconnect();
            return code == 200;
        } catch (Exception e) {
            return false;
        }
    }

    private String discover() {
        DatagramSocket sock = null;
        try {
            sock = new DatagramSocket();
            sock.setBroadcast(true);
            sock.setSoTimeout(700);
            byte[] msg = "DROP_DISCOVER".getBytes("UTF-8");

            String[] targets = broadcastTargets();
            for (int attempt = 0; attempt < 3; attempt++) {
                for (String host : targets) {
                    try {
                        sock.send(new DatagramPacket(msg, msg.length,
                                InetAddress.getByName(host), DISCOVERY_PORT));
                    } catch (Exception ignored) { }
                }
                long deadline = System.currentTimeMillis() + 900;
                while (System.currentTimeMillis() < deadline) {
                    try {
                        byte[] buf = new byte[512];
                        DatagramPacket p = new DatagramPacket(buf, buf.length);
                        sock.receive(p);
                        String text = new String(p.getData(), 0, p.getLength(), "UTF-8");
                        int port = new JSONObject(text).optInt("port", 47820);
                        String ip = p.getAddress().getHostAddress();
                        String url = "http://" + ip + ":" + port;
                        if (ping(url)) return url;
                    } catch (SocketTimeoutException te) {
                        break;
                    } catch (Exception ignored) { }
                }
            }
        } catch (Exception e) {
            return null;
        } finally {
            if (sock != null) sock.close();
        }
        return null;
    }

    private String[] broadcastTargets() {
        java.util.ArrayList<String> list = new java.util.ArrayList<>();
        list.add("255.255.255.255");
        try {
            Enumeration<NetworkInterface> ifs = NetworkInterface.getNetworkInterfaces();
            while (ifs.hasMoreElements()) {
                NetworkInterface ni = ifs.nextElement();
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (InterfaceAddress ia : ni.getInterfaceAddresses()) {
                    InetAddress b = ia.getBroadcast();
                    if (b != null) list.add(b.getHostAddress());
                }
            }
        } catch (Exception ignored) { }
        return list.toArray(new String[0]);
    }

    public class Bridge {
        @JavascriptInterface
        public void retry() {
            showConnecting();
            prefs.edit().remove("url").apply();
            connectAsync();
        }

        @JavascriptInterface
        public void connect(final String raw, final String tokenRaw) {
            String addr = raw == null ? "" : raw.trim();
            String token = tokenRaw == null ? "" : tokenRaw.trim();
            if (addr.isEmpty()) {
                toast("Введи адрес");
                return;
            }
            if (!addr.startsWith("http://") && !addr.startsWith("https://")) addr = "http://" + addr;
            if (addr.matches("^https?://[^/:]+$")) addr = addr + ":47820";
            final String url = addr.replaceAll("/+$", "");
            new Thread(() -> {
                if (ping(url)) {
                    SharedPreferences.Editor ed = prefs.edit().putString("url", url);
                    if (!token.isEmpty()) ed.putString("token", token);
                    ed.apply();
                    load(url);
                } else {
                    ui.post(() -> toast("Не отвечает: " + url));
                }
            }).start();
        }

        @JavascriptInterface
        public void settings() {
            ui.post(MainActivity.this::showSettings);
        }
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }

    // ------------------------------------------------------------------ results

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode == REQ_FILE) {
            if (pendingFiles == null) return;
            Uri[] result = null;
            if (resultCode == RESULT_OK && data != null) {
                if (data.getClipData() != null) {
                    int count = data.getClipData().getItemCount();
                    result = new Uri[count];
                    for (int i = 0; i < count; i++)
                        result[i] = data.getClipData().getItemAt(i).getUri();
                } else if (data.getData() != null) {
                    result = new Uri[]{data.getData()};
                }
            }
            pendingFiles.onReceiveValue(result);
            pendingFiles = null;
            return;
        }
        if (requestCode == REQ_TREE) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null) {
                Uri tree = data.getData();
                try {
                    getContentResolver().takePersistableUriPermission(tree,
                            Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
                } catch (SecurityException ignored) { }
                prefs.edit().putString("tree", tree.toString()).apply();
                toast("Папка выбрана: " + folderLabel());
                if (hasPendingDownload) {
                    hasPendingDownload = false;
                    DownloadService.enqueue(this, pendingUrl, pendingMime, pendingDisp);
                    pendingUrl = pendingMime = pendingDisp = null;
                }
            } else {
                hasPendingDownload = false;
                pendingUrl = pendingMime = pendingDisp = null;
            }
            return;
        }
        super.onActivityResult(requestCode, resultCode, data);
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK && web.canGoBack()) {
            web.goBack();
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    protected void onPause() {
        super.onPause();
        web.onPause();
    }

    @Override
    protected void onResume() {
        super.onResume();
        web.onResume();
        if (pendingPermissionUri != null) {
            if (getPackageManager().canRequestPackageInstalls()) {
                Uri uri = pendingPermissionUri;
                pendingPermissionUri = null;
                pendingPermissionName = null;
                ApkInstaller.install(this, uri);
            } else {
                pendingPermissionUri = null;
                pendingPermissionName = null;
                toast("Разрешение не выдано");
            }
        } else if (pendingInstallUri != null) {
            Uri uri = pendingInstallUri;
            String name = pendingInstallName;
            beginInstall(uri, name);
        }
    }

    @Override
    protected void onDestroy() {
        if (apkReady != null) {
            try { unregisterReceiver(apkReady); } catch (Exception ignored) { }
        }
        if (web != null) web.destroy();
        super.onDestroy();
    }
}
