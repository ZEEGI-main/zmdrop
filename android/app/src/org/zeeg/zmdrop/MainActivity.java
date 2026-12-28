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
import android.view.View;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import org.json.JSONArray;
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
    private DownloadPanel dlPanel;

    private static final int REQ_FILE = 1001;
    private static final int REQ_TREE = 1002;
    private static final int REQ_NOTIF = 1003;
    private static final int REQ_QR = 1004;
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
    private volatile boolean manualConnect = false;

    private String pendingUrl, pendingMime, pendingDisp;
    private boolean hasPendingDownload = false;

    private final String CONNECTING_HTML =
        "<!doctype html><html><head><meta name='viewport' content='width=device-width,initial-scale=1,viewport-fit=cover'>" +
        "<style>:root{%LOOK%}*{box-sizing:border-box}html,body{margin:0;height:100%}" +
        "body{background:var(--bg);background:radial-gradient(900px 600px at 20% -10%,color-mix(in srgb,var(--accent) 16%,transparent),transparent 60%)," +
        "radial-gradient(800px 600px at 100% 110%,color-mix(in srgb,var(--accent2) 14%,transparent),transparent 60%),var(--bg);" +
        "color:var(--text);font-family:system-ui,-apple-system,'Segoe UI',Roboto,sans-serif;display:grid;place-items:center}" +
        ".box{text-align:center;padding:24px}" +
        ".logo{font-family:ui-monospace,'SF Mono',Menlo,monospace;font-size:34px;font-weight:600;letter-spacing:-1.5px}" +
        ".logo i{font-style:normal;color:var(--accent)}" +
        ".sp{width:30px;height:30px;margin:26px auto 0;border-radius:50%;border:3px solid var(--line);" +
        "border-top-color:var(--accent);animation:s 1s linear infinite}@keyframes s{to{transform:rotate(360deg)}}" +
        ".hint{color:var(--muted);font-family:ui-monospace,Menlo,monospace;font-size:11px;letter-spacing:.4px;margin-top:18px}" +
        "</style></head><body><div class='box'><div class='logo'>zm<i>drop</i></div><div class='sp'></div>" +
        "<div class='hint'>ищу компьютер в сети</div></div></body></html>";

    private final String ERROR_HTML =
        "<!doctype html><html><head><meta name='viewport' content='width=device-width,initial-scale=1,viewport-fit=cover'>" +
        "<style>:root{%LOOK%}*{box-sizing:border-box}html,body{margin:0;min-height:100%}" +
        "body{background:var(--bg);background:radial-gradient(900px 600px at 20% -10%,color-mix(in srgb,var(--accent) 15%,transparent),transparent 60%)," +
        "radial-gradient(800px 650px at 100% 110%,color-mix(in srgb,var(--accent2) 13%,transparent),transparent 60%),var(--bg);" +
        "color:var(--text);font-family:system-ui,-apple-system,'Segoe UI',Roboto,sans-serif;" +
        "display:flex;align-items:center;justify-content:center;padding:max(28px,env(safe-area-inset-top)) 22px max(28px,env(safe-area-inset-bottom))}" +
        ".card{max-width:430px;width:100%}" +
        ".logo{font-family:ui-monospace,'SF Mono',Menlo,monospace;font-size:30px;font-weight:600;letter-spacing:-1.5px}" +
        ".logo i{font-style:normal;color:var(--accent)}" +
        "h1{font-size:26px;line-height:1.08;letter-spacing:-1px;font-weight:600;margin:22px 0 8px}" +
        "h1 span{color:var(--accent)}" +
        "p{color:var(--muted);font-size:13.5px;line-height:1.55;margin:0 0 18px}" +
        "p b{color:var(--text);font-weight:600}" +
        "label{display:block;font-family:ui-monospace,Menlo,monospace;font-size:9.5px;letter-spacing:.6px;" +
        "color:var(--muted);margin:14px 0 7px;text-transform:uppercase}" +
        "input{width:100%;background:var(--panel);border:1px solid var(--line);color:var(--text);font-size:15px;" +
        "padding:13px 14px;border-radius:14px;outline:none;font-family:inherit}" +
        "input:focus{border-color:var(--accent)}" +
        ".b{display:block;width:100%;padding:14px;border-radius:14px;border:0;font-size:15px;font-weight:600;" +
        "margin-top:14px;background:var(--accent);color:var(--ink);font-family:inherit}" +
        ".b:active{opacity:.86}" +
        ".b.ghost{background:transparent;color:var(--text);border:1px solid var(--line)}" +
        ".recent{display:flex;flex-wrap:wrap;gap:7px;margin-top:14px}" +
        ".recent:empty{display:none}" +
        ".chip{font-family:ui-monospace,Menlo,monospace;font-size:11px;padding:8px 11px;border-radius:999px;" +
        "border:1px solid var(--line);background:var(--panel);color:var(--muted)}" +
        "</style></head><body><div class='card'><div class='logo'>zm<i>drop</i></div>" +
        "<h1>Компьютер <span>не найден</span></h1>" +
        "<p>Телефон и ПК должны быть в одной сети. Адрес и токен показывает ПК: <b>zmdrop --show</b> — или наведи камеру на QR-код с экрана ПК. Токен вводится один раз.</p>" +
        "<label>адрес пк</label>" +
        "<input id='ip' placeholder='192.168.1.10:47820' autocapitalize='off' autocorrect='off' spellcheck='false' inputmode='url'>" +
        "<label>токен</label>" +
        "<input id='token' type='password' value='%TOKEN%' placeholder='10 символов' autocapitalize='off' autocorrect='off' spellcheck='false'>" +
        "<button class='b' onclick=\"ZMDropBridge.connect(document.getElementById('ip').value,document.getElementById('token').value)\">Подключиться</button>" +
        "<button class='b ghost' onclick='ZMDropBridge.scanQr()'>Сканировать QR с ПК</button>" +
        "<div class='recent' id='recent'></div>" +
        "<button class='b ghost' onclick='ZMDropBridge.retry()'>Искать снова</button></div>" +
        "<script>var R=%RECENT%;var r=document.getElementById('recent');" +
        "R.forEach(function(h){var b=document.createElement('button');b.className='chip';b.textContent=h;" +
        "b.onclick=function(){ZMDropBridge.connect(h,document.getElementById('token').value);};r.append(b);});</script>" +
        "</body></html>";


    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = getSharedPreferences("zmdrop", MODE_PRIVATE);
        paintBars();

        web = new WebView(this);
        web.setBackgroundColor(bgColor());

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
            public void onShowCustomView(View v, CustomViewCallback cb) {
                if (fullView != null) { cb.onCustomViewHidden(); return; }
                fullView = v;
                fullDone = cb;
                android.widget.FrameLayout decor = (android.widget.FrameLayout) getWindow().getDecorView();
                barsBefore = decor.getSystemUiVisibility();
                v.setBackgroundColor(0xFF000000);
                decor.addView(v, new android.widget.FrameLayout.LayoutParams(-1, -1));
                decor.setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
                getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            }

            @Override
            public void onHideCustomView() { closeFull(); }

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

        android.widget.FrameLayout root = new android.widget.FrameLayout(this);
        root.addView(web, new android.widget.FrameLayout.LayoutParams(-1, -1));
        dlPanel = new DownloadPanel(this, root);
        dlPanel.register();
        setContentView(root);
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
        web.loadDataWithBaseURL("http://drop.local/",
                CONNECTING_HTML.replace("%LOOK%", lookVars()), "text/html", "utf-8", null);
    }

    private void showError() {
        String tok = prefs.getString("token", "");
        tok = tok.replace("&", "&amp;").replace("<", "&lt;")
                 .replace(">", "&gt;").replace("'", "&#39;").replace("\"", "&quot;");
        web.loadDataWithBaseURL("http://drop.local/",
                ERROR_HTML.replace("%LOOK%", lookVars())
                          .replace("%RECENT%", recentJson())
                          .replace("%TOKEN%", tok),
                "text/html", "utf-8", null);
    }

    private String lookVars() {
        String t = prefs.getString("look_theme", "night");
        String bg, panel, text, muted, line, accent, accent2;
        if ("porcelain".equals(t)) {
            bg = "#edf0f4"; panel = "#ffffff"; text = "#17202b"; muted = "#5d6b7c";
            line = "rgba(23,32,43,.14)"; accent = "#f2553d"; accent2 = "#2d4bff";
        } else if ("port".equals(t)) {
            bg = "#0a1015"; panel = "#111a21"; text = "#e9f1f4"; muted = "#8ea1ab";
            line = "rgba(255,255,255,.09)"; accent = "#8fe3d2"; accent2 = "#6fb4ff";
        } else if ("manga".equals(t)) {
            bg = "#000000"; panel = "#121212"; text = "#ffffff"; muted = "#bdbdbd";
            line = "rgba(255,255,255,.24)"; accent = "#ffffff"; accent2 = "#ff1f3d";
        } else {
            bg = "#17111b"; panel = "#211827"; text = "#f6edf4"; muted = "#9c889a";
            line = "rgba(255,255,255,.10)"; accent = "#ffb38a"; accent2 = "#c9b6ff";
        }
        String a = prefs.getString("look_accent", "");
        if (a != null && a.matches("#[0-9a-fA-F]{6}")) accent = a;
        return "--bg:" + bg + ";--panel:" + panel + ";--text:" + text + ";--muted:" + muted +
               ";--line:" + line + ";--accent:" + accent + ";--accent2:" + accent2 +
               ";--ink:" + inkFor(accent) + ";";
    }

    /** Полосы системы в цвет темы; у светлой оставляем тёмные, чтобы значки читались. */
    private void paintBars() {
        int c = "porcelain".equals(prefs.getString("look_theme", "night")) ? 0xFF0B0F17 : bgColor();
        getWindow().setStatusBarColor(c);
        getWindow().setNavigationBarColor(c);
    }

    private int bgColor() {
        String t = prefs.getString("look_theme", "night");
        if ("porcelain".equals(t)) return 0xFFEDF0F4;
        if ("port".equals(t)) return 0xFF0A1015;
        if ("manga".equals(t)) return 0xFF000000;
        return 0xFF17111B;
    }

    private static double channel(int v) {
        double x = v / 255.0;
        return x <= 0.03928 ? x / 12.92 : Math.pow((x + 0.055) / 1.055, 2.4);
    }

    private static String inkFor(String hex) {
        try {
            int r = Integer.parseInt(hex.substring(1, 3), 16);
            int g = Integer.parseInt(hex.substring(3, 5), 16);
            int b = Integer.parseInt(hex.substring(5, 7), 16);
            double l = 0.2126 * channel(r) + 0.7152 * channel(g) + 0.0722 * channel(b);
            return l > 0.55 ? "#1b1220" : "#fffaf6";
        } catch (Exception e) {
            return "#1b1220";
        }
    }

    private String recentJson() {
        String raw = prefs.getString("recent", "[]");
        if (raw.length() > 600) return "[]";
        return raw.matches("\\[\\s*(\"[^\"]*\"\\s*,?\\s*)*\\]") ? raw : "[]";
    }

    private void addRecent(String url) {
        try {
            String h = url.replaceFirst("^https?://", "").replaceAll("/+$", "");
            JSONArray arr = new JSONArray(prefs.getString("recent", "[]"));
            JSONArray out = new JSONArray();
            out.put(h);
            for (int i = 0; i < arr.length() && out.length() < 5; i++) {
                String v = arr.optString(i, "");
                if (!v.isEmpty() && !v.equals(h)) out.put(v);
            }
            prefs.edit().putString("recent", out.toString()).apply();
        } catch (Exception ignored) { }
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
                if (!manualConnect) load(saved);
                connecting = false;
                return;
            }
            final String found = discover();
            ui.post(() -> {
                if (manualConnect) {
                    connecting = false;
                    return;
                }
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
        addRecent(url);
        ui.post(() -> web.loadUrl(authed(url)));
    }

    // ------------------------------------------------------------------ qr

    private void startQr() {
        try {
            startActivityForResult(new Intent(this, QrScanActivity.class), REQ_QR);
        } catch (Exception e) {
            toast("Камера недоступна на этом устройстве");
        }
    }

    /** QR с ПК: http://ip:47820/?t=токен → сразу сохранить и подключиться. */
    private void applyScanned(String text) {
        String s = text == null ? "" : text.trim();
        int idx = s.indexOf("http://");
        if (idx < 0) idx = s.indexOf("https://");
        if (idx < 0) {
            toast("В QR-коде нет адреса zmdrop");
            return;
        }
        try {
            Uri u = Uri.parse(s.substring(idx));
            String host = u.getHost();
            int port = u.getPort() > 0 ? u.getPort() : 47820;
            String token = u.getQueryParameter("t");
            if (host == null || host.isEmpty()) {
                toast("Не понял адрес в QR-коде");
                return;
            }
            if ("127.0.0.1".equals(host) || "localhost".equalsIgnoreCase(host)) {
                toast("Это QR для компьютера — запусти zmdrop --show");
                return;
            }
            manualConnect = true;
            final String url = "http://" + host + ":" + port;
            SharedPreferences.Editor ed = prefs.edit().putString("url", url);
            if (token != null && !token.isEmpty()) ed.putString("token", token);
            ed.apply();
            toast("Нашёл " + host + " — подключаюсь");
            showConnecting();
            new Thread(() -> {
                if (ping(url)) {
                    load(url);
                } else {
                    ui.post(() -> {
                        toast("Не отвечает: " + url);
                        showError();
                    });
                }
            }, "drop-qr").start();
        } catch (Exception e) {
            toast("Не понял QR-код");
        }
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
            manualConnect = false;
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
            manualConnect = true;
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

        @JavascriptInterface
        public void scanQr() {
            ui.post(MainActivity.this::startQr);
        }

        @JavascriptInterface
        public void saveLook(String theme, String accent) {
            SharedPreferences.Editor ed = prefs.edit();
            if ("night".equals(theme) || "porcelain".equals(theme) || "port".equals(theme)
                    || "manga".equals(theme))
                ed.putString("look_theme", theme);
            if (accent != null && accent.matches("#[0-9a-fA-F]{6}")) ed.putString("look_accent", accent);
            else ed.remove("look_accent");
            ed.apply();
            ui.post(MainActivity.this::paintBars);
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
        if (requestCode == REQ_QR) {
            if (resultCode == RESULT_OK && data != null) {
                applyScanned(data.getStringExtra(QrScanActivity.EXTRA_RESULT));
            }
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
        if (keyCode != KeyEvent.KEYCODE_BACK) return super.onKeyDown(keyCode, event);
        if (fullView != null) { closeFull(); return true; }
        // сначала страница закрывает просмотр, настройки или выходит из папки
        web.evaluateJavascript("!!(window.zmBack&&window.zmBack())", v -> {
            if ("true".equals(v) || isFinishing()) return;
            if (web.canGoBack()) web.goBack();
            else finish();
        });
        return true;
    }

    /** Видео на весь экран: вид от WebView поверх окна. */
    private View fullView;
    private WebChromeClient.CustomViewCallback fullDone;
    private int barsBefore;

    private void closeFull() {
        if (fullView == null) return;
        android.view.ViewGroup decor = (android.view.ViewGroup) getWindow().getDecorView();
        decor.removeView(fullView);
        decor.setSystemUiVisibility(barsBefore);
        getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        fullView = null;
        WebChromeClient.CustomViewCallback cb = fullDone;
        fullDone = null;
        if (cb != null) cb.onCustomViewHidden();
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
        if (dlPanel != null) dlPanel.unregister();
        if (web != null) web.destroy();
        super.onDestroy();
    }
}
