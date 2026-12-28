#!/usr/bin/env python3
"""zmdrop — файловый портал между телефоном и ПК в одной локальной сети.

Без зависимостей: только стандартная библиотека Python 3.9+.
Запуск:  ./zmdropd.py                (слушает 0.0.0.0:47820, папка ~/ZMDrop)
         ./zmdropd.py --qr           (плюс QR-код для телефона)
         ./zmdropd.py --install      (автозапуск через systemd --user)
"""

from __future__ import annotations

import argparse
import ipaddress
import json
import re
import secrets
import mimetypes
import os
import shutil
import socket
import subprocess
import sys
import threading
import time
import urllib.parse
import webbrowser
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

APP = "zmdrop"
VERSION = "2.2.0"
DEFAULT_PORT = 47820
DISCOVERY_PORT = 47821
DEFAULT_DIR = Path.home() / "ZMDrop"
UI_FILE = Path(__file__).resolve().with_name("ui.html")
LITE_UI_FILE = Path(__file__).resolve().with_name("ui-lite.html")   # для старых браузеров
FONT_DIR = Path(__file__).resolve().with_name("fonts")
FONTS = {"golos.woff2", "mono.woff2", "head.woff2"}
HERO_FILE = Path(__file__).resolve().with_name("hero.jpg")
CHUNK = 1024 * 256

CONFIG_DIR = Path(os.environ.get("XDG_CONFIG_HOME") or (Path.home() / ".config")) / APP
CONFIG_FILE = CONFIG_DIR / "config.json"
TOKEN_ALPHABET = "abcdefghjkmnpqrstuvwxyz23456789"
TOKEN_LEN = 10
AUTH_MAX_FAILS = 5       # неудач с одного IP до блокировки
AUTH_WINDOW = 600.0      # окно подсчёта, сек
AUTH_BLOCK = 60.0        # длительность блокировки, сек

EXT_KIND = {
    "image": {".png", ".jpg", ".jpeg", ".webp", ".gif", ".bmp", ".svg", ".heic", ".avif"},
    "video": {".mp4", ".mkv", ".webm", ".mov", ".avi", ".m4v", ".3gp"},
    "audio": {".mp3", ".flac", ".ogg", ".opus", ".wav", ".m4a", ".aac"},
    "apk": {".apk", ".apks", ".xapk", ".aab"},
    "archive": {".zip", ".7z", ".rar", ".tar", ".gz", ".bz2", ".xz", ".zst"},
    "doc": {".pdf", ".doc", ".docx", ".xls", ".xlsx", ".ppt", ".pptx", ".txt", ".md",
            ".csv", ".json", ".xml", ".epub", ".fb2"},
}

MIME_EXTRA = {
    ".apk": "application/vnd.android.package-archive",
    ".mkv": "video/x-matroska",
    ".webp": "image/webp",
    ".heic": "image/heic",
    ".opus": "audio/ogg",
    ".fb2": "application/x-fictionbook+xml",
}


def kind_of(name: str, is_dir: bool) -> str:
    if is_dir:
        return "dir"
    ext = os.path.splitext(name)[1].lower()
    for kind, exts in EXT_KIND.items():
        if ext in exts:
            return kind
    return "file"


def content_type(name: str) -> str:
    ext = os.path.splitext(name)[1].lower()
    return MIME_EXTRA.get(ext) or mimetypes.guess_type(name)[0] or "application/octet-stream"


def is_lan(ip: str) -> bool:
    try:
        addr = ipaddress.ip_address(ip.split("%")[0])
    except ValueError:
        return False
    if addr.is_private or addr.is_loopback or addr.is_link_local:
        return True
    if any(addr in net for net in EXTRA_NETS):
        return True
    return addr in ipaddress.ip_network("100.64.0.0/10")


def load_extra_networks() -> list:
    """Доп. сети из config.json: "allow_networks": ["212.18.0.0/24"]."""
    nets = []
    try:
        data = json.loads(CONFIG_FILE.read_text(encoding="utf-8"))
        for item in data.get("allow_networks", []) or []:
            try:
                nets.append(ipaddress.ip_network(str(item).strip(), strict=False))
            except ValueError:
                print(f"zmdrop: пропускаю неверную сеть в allow_networks: {item!r}")
    except (OSError, ValueError, AttributeError):
        pass
    return nets


EXTRA_NETS = load_extra_networks()


def load_token() -> str:
    try:
        data = json.loads(CONFIG_FILE.read_text(encoding="utf-8"))
        tok = str(data.get("token", "")).strip()
        if len(tok) >= 8 and all(ch.isascii() and (ch.isalnum() or ch in "-_") for ch in tok):
            return tok
    except (OSError, ValueError):
        pass
    tok = "".join(secrets.choice(TOKEN_ALPHABET) for _ in range(TOKEN_LEN))
    CONFIG_DIR.mkdir(parents=True, exist_ok=True)
    try:
        data = json.loads(CONFIG_FILE.read_text(encoding="utf-8"))
        if not isinstance(data, dict):
            data = {}
    except (OSError, ValueError):
        data = {}
    data["token"] = tok
    CONFIG_FILE.write_text(json.dumps(data), encoding="utf-8")
    try:
        os.chmod(CONFIG_FILE, 0o600)
    except OSError:
        pass
    return tok


def safe_name(name: str) -> str:
    name = name.replace("\\", "/").split("/")[-1].strip()
    name = name.replace("\x00", "")
    if name in ("", ".", ".."):
        return ""
    return name[:200]


def unique_path(directory: Path, name: str) -> Path:
    target = directory / name
    if not target.exists():
        return target
    stem, ext = os.path.splitext(name)
    for i in range(1, 1000):
        candidate = directory / f"{stem} ({i}){ext}"
        if not candidate.exists():
            return candidate
    return directory / f"{stem}-{int(time.time())}{ext}"


def qval(query: dict, key: str, default: str = "") -> str:
    vals = query.get(key)
    if not vals:
        return default
    v = vals[0]
    if any(ord(c) > 127 for c in v):
        try:
            return v.encode("latin-1").decode("utf-8")
        except (UnicodeEncodeError, UnicodeDecodeError):
            return v
    return v


class Handler(BaseHTTPRequestHandler):
    server_version = f"zmdrop/{VERSION}"
    base: Path = DEFAULT_DIR
    port: int = DEFAULT_PORT
    token: str = ""
    _fails: dict = {}
    _blocked: dict = {}
    _guard_lock = threading.Lock()

    # ---------- helpers ----------
    def log_message(self, fmt, *args):  # короткий лог запросов в journal
        try:
            msg = fmt % args
        except Exception:  # noqa: BLE001
            msg = str(fmt)
        msg = re.sub(r"([?&]t=)[^&\s\"]+", r"\1***", msg)
        print(f"{self.client_address[0]} {msg}", flush=True)

    def _json(self, obj, status=200, headers: dict | None = None):
        body = json.dumps(obj, ensure_ascii=False).encode()
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        for key, val in (headers or {}).items():
            self.send_header(key, val)
        self.end_headers()
        self.wfile.write(body)

    def _error(self, status, message, headers: dict | None = None):
        self._json({"ok": False, "error": message}, status, headers)

    def _client_allowed(self) -> bool:
        ip = self.client_address[0]
        if ip.startswith("::ffff:"):
            ip = ip[7:]
        return is_lan(ip)

    def _client_ip(self) -> str:
        ip = self.client_address[0]
        return ip[7:] if ip.startswith("::ffff:") else ip

    def _block_left(self) -> int:
        ip = self._client_ip()
        now = time.time()
        with Handler._guard_lock:
            until = Handler._blocked.get(ip, 0.0)
            if until > now:
                return int(until - now) + 1
            Handler._blocked.pop(ip, None)
        return 0

    def _fail_auth(self):
        ip = self._client_ip()
        now = time.time()
        with Handler._guard_lock:
            hits = [t for t in Handler._fails.get(ip, []) if now - t < AUTH_WINDOW]
            hits.append(now)
            if len(hits) >= AUTH_MAX_FAILS:
                Handler._blocked[ip] = now + AUTH_BLOCK
                Handler._fails.pop(ip, None)
                print(f"{ip} заблокирован на {int(AUTH_BLOCK)} с: "
                      f"{AUTH_MAX_FAILS} неверных токенов", flush=True)
            else:
                Handler._fails[ip] = hits
            if len(Handler._fails) > 500:
                stale = now - AUTH_WINDOW
                for key in [k for k, v in Handler._fails.items()
                            if not v or v[-1] < stale]:
                    Handler._fails.pop(key, None)

    def _ok_auth(self):
        ip = self._client_ip()
        with Handler._guard_lock:
            Handler._fails.pop(ip, None)
            Handler._blocked.pop(ip, None)

    def _cookie_token(self) -> str:
        raw = self.headers.get("Cookie", "")
        for part in raw.split(";"):
            key, _, val = part.strip().partition("=")
            if key == "zmdrop_token":
                try:
                    return urllib.parse.unquote(val)
                except ValueError:
                    return val
        return ""

    def _authed(self, query: dict) -> bool:
        for cand in (qval(query, "t"), self.headers.get("X-ZMDrop-Token", ""),
                     self._cookie_token()):
            if cand and secrets.compare_digest(cand, self.token):
                return True
        return False

    def _deny(self, query: dict) -> bool:
        if self._authed(query):
            self._ok_auth()
            return False
        wait = self._block_left()
        if wait:
            self._error(429, f"слишком много попыток, подожди {wait} с",
                        {"Retry-After": str(wait)})
            return True
        if qval(query, "t") or self.headers.get("X-ZMDrop-Token") or self._cookie_token():
            self._fail_auth()
            wait = self._block_left()
            if wait:
                self._error(429, f"слишком много попыток, подожди {wait} с",
                            {"Retry-After": str(wait)})
                return True
        self._error(401, "нужен токен")
        return True

    def _redirect_root(self):
        self.send_response(302)
        self.send_header("Location", "/")
        self.send_header(
            "Set-Cookie",
            f"zmdrop_token={self.token}; Path=/; Max-Age=31536000; SameSite=Lax")
        self.send_header("Content-Length", "0")
        self.end_headers()

    def _serve_login(self, bad: bool = False):
        note = ("Токен не подошёл — попробуй ещё раз."
                if bad else "Введи токен, который показывает ПК: zmdrop --show")
        body = f"""<!doctype html><html lang="ru"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1,viewport-fit=cover">
<meta name="theme-color" content="#17111b">
<title>zmdrop</title><style>
:root{{--bg:#17111b;--panel:#211827;--text:#f6edf4;--muted:#9c889a;
--line:rgba(255,255,255,.1);--accent:#ffb38a;--accent2:#c9b6ff}}
*{{box-sizing:border-box}}
html,body{{margin:0;height:100%;background:var(--bg);color:var(--text);
font-family:system-ui,-apple-system,'Segoe UI',Roboto,sans-serif}}
body{{background:radial-gradient(900px 600px at 20% -10%,rgba(255,179,138,.16),transparent 60%),
radial-gradient(800px 600px at 100% 110%,rgba(201,182,255,.13),transparent 60%),var(--bg);
display:flex;align-items:center;justify-content:center;padding:26px}}
.card{{max-width:400px;width:100%}}
.logo{{font-family:ui-monospace,'SF Mono',Menlo,monospace;font-size:32px;font-weight:600;letter-spacing:-1.5px}}
.logo i{{font-style:normal;color:var(--accent)}}
p{{color:var(--muted);font-size:13.5px;line-height:1.5;margin:14px 0 18px}}
input{{width:100%;background:var(--panel);border:1px solid var(--line);color:var(--text);
font-size:16px;padding:14px;border-radius:14px;outline:none;margin-bottom:10px;
text-align:center;letter-spacing:2px;font-family:ui-monospace,Menlo,monospace}}
input:focus{{border-color:var(--accent)}}
button{{width:100%;padding:14px;border-radius:14px;border:0;font-size:15px;font-weight:600;
background:var(--accent);color:#241625;font-family:inherit}}
.err{{color:#ff8a8a}}</style></head><body><div class="card">
<div class="logo">zm<i>drop</i></div>
<p class="{'err' if bad else ''}">{note}</p>
<form method="post" action="/auth">
<input name="token" placeholder="токен" autocomplete="off" autocapitalize="off" spellcheck="false">
<button type="submit">Войти</button></form></div></body></html>"""
        raw = body.encode()
        self.send_response(200)
        self.send_header("Content-Type", "text/html; charset=utf-8")
        self.send_header("Content-Length", str(len(raw)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        self.wfile.write(raw)

    def _handle_auth(self):
        try:
            length = min(int(self.headers.get("Content-Length", "0")), 4096)
        except ValueError:
            length = 0
        body = self.rfile.read(length) if length > 0 else b""
        form = urllib.parse.parse_qs(body.decode("utf-8", "replace"))
        tok = (form.get("token", [""])[0] or "").strip()
        if tok and secrets.compare_digest(tok, self.token):
            self._ok_auth()
            return self._redirect_root()
        wait = self._block_left()
        if wait:
            return self._error(429, f"слишком много попыток, подожди {wait} с",
                               {"Retry-After": str(wait)})
        self._fail_auth()
        wait = self._block_left()
        if wait:
            return self._error(429, f"слишком много попыток, подожди {wait} с",
                               {"Retry-After": str(wait)})
        return self._serve_login(True)

    def _resolve(self, rel: str) -> Path | None:
        rel = urllib.parse.unquote(rel or "").strip("/")
        if not rel:
            return self.base
        parts = [p for p in rel.split("/") if p not in ("", ".", "..")]
        if not parts:
            return self.base
        candidate = self.base.joinpath(*parts).resolve()
        try:
            candidate.relative_to(self.base.resolve())
        except ValueError:
            return None
        return candidate

    # ---------- routes ----------
    def do_GET(self):
        if not self._client_allowed():
            return self._error(403, "только локальная сеть")
        parsed = urllib.parse.urlsplit(self.path)
        path, query = parsed.path, urllib.parse.parse_qs(parsed.query)
        if path in ("/", "/index.html"):
            if self._authed(query):
                self._ok_auth()
                if qval(query, "t"):
                    return self._redirect_root()
                return self._serve_ui()
            wait = self._block_left()
            if wait:
                return self._error(429, f"слишком много попыток, подожди {wait} с",
                                   {"Retry-After": str(wait)})
            if qval(query, "t"):
                self._fail_auth()
                wait = self._block_left()
                if wait:
                    return self._error(429, f"слишком много попыток, подожди {wait} с",
                                       {"Retry-After": str(wait)})
            return self._serve_login()
        if path == "/auth":
            return self._serve_login()
        if path == "/api/ping":
            return self._json({"ok": True, "app": APP, "version": VERSION,
                               "name": socket.gethostname()})
        if path == "/api/list":
            if self._deny(query):
                return
            return self._api_list(query)
        if path == "/api/download":
            if self._deny(query):
                return
            return self._api_download(query)
        if path == "/api/space":
            if self._deny(query):
                return
            return self._json(self._space())
        if path == "/manifest.webmanifest":
            return self._serve_manifest()
        if path == "/icon.svg":
            return self._serve_icon()
        if path == "/hero.jpg":
            return self._serve_hero()
        if path.startswith("/fonts/") and path.rsplit("/", 1)[-1] in FONTS:
            return self._serve_font(path.rsplit("/", 1)[-1])
        return self._error(404, "не найдено")

    def do_PUT(self):
        if not self._client_allowed():
            return self._error(403, "только локальная сеть")
        parsed = urllib.parse.urlsplit(self.path)
        if parsed.path != "/api/file":
            return self._error(404, "не найдено")
        query = urllib.parse.parse_qs(parsed.query)
        if self._deny(query):
            return
        self._api_upload(query)

    def do_DELETE(self):
        if not self._client_allowed():
            return self._error(403, "только локальная сеть")
        parsed = urllib.parse.urlsplit(self.path)
        query = urllib.parse.parse_qs(parsed.query)
        if parsed.path != "/api/file":
            return self._error(404, "не найдено")
        if self._deny(query):
            return
        target = self._resolve(qval(query, "path"))
        if target is None or target == self.base.resolve():
            return self._error(400, "плохой путь")
        try:
            if target.is_dir():
                shutil.rmtree(target)
            else:
                target.unlink()
        except FileNotFoundError:
            return self._error(404, "нет такого файла")
        except OSError as exc:
            return self._error(500, f"не удалось удалить: {exc}")
        return self._json({"ok": True})

    def do_POST(self):
        if not self._client_allowed():
            return self._error(403, "только локальная сеть")
        parsed = urllib.parse.urlsplit(self.path)
        if parsed.path == "/auth":
            return self._handle_auth()
        if parsed.path != "/api/mkdir":
            return self._error(404, "не найдено")
        query = urllib.parse.parse_qs(parsed.query)
        if self._deny(query):
            return
        parent = self._resolve(qval(query, "dir"))
        name = safe_name(qval(query, "name"))
        if parent is None or not parent.is_dir() or not name:
            return self._error(400, "плохое имя")
        try:
            (unique_path(parent, name)).mkdir()
        except OSError as exc:
            return self._error(500, str(exc))
        return self._json({"ok": True})

    # ---------- api ----------
    def _space(self):
        usage = shutil.disk_usage(self.base)
        return {"ok": True, "total": usage.total, "used": usage.used, "free": usage.free}

    def _api_list(self, query):
        directory = self._resolve(qval(query, "dir"))
        if directory is None or not directory.is_dir():
            return self._error(404, "папка не найдена")
        try:
            entries = []
            for entry in os.scandir(directory):
                if entry.name.startswith("."):
                    continue
                try:
                    st = entry.stat(follow_symlinks=False)
                except OSError:
                    continue
                entries.append({
                    "name": entry.name,
                    "dir": entry.is_dir(),
                    "size": 0 if entry.is_dir() else st.st_size,
                    "mtime": int(st.st_mtime),
                    "kind": kind_of(entry.name, entry.is_dir()),
                })
        except PermissionError:
            return self._error(403, "нет доступа")
        entries.sort(key=lambda e: (not e["dir"], e["name"].lower()))
        rel = directory.relative_to(self.base.resolve()).as_posix()
        if rel == ".":
            rel = ""
        return self._json({"ok": True, "path": rel, "files": entries, **self._space()})

    def _api_upload(self, query):
        name = safe_name(qval(query, "name"))
        parent = self._resolve(qval(query, "dir"))
        if not name or parent is None or not parent.is_dir():
            return self._error(400, "плохое имя или папка")
        try:
            length = int(self.headers.get("Content-Length", "0"))
        except ValueError:
            return self._error(400, "нет длины")
        target = unique_path(parent, name)
        part = target.with_name("." + target.name + ".part")
        remaining = length
        try:
            with open(part, "wb") as fh:
                while remaining > 0:
                    chunk = self.rfile.read(min(CHUNK, remaining))
                    if not chunk:
                        break
                    fh.write(chunk)
                    remaining -= len(chunk)
            if remaining != 0:
                raise IOError("соединение прервано")
            os.replace(part, target)
        except Exception as exc:  # noqa: BLE001
            part.unlink(missing_ok=True)
            return self._error(500, f"ошибка загрузки: {exc}")
        return self._json({"ok": True, "name": target.name, "size": length})

    def _api_download(self, query):
        target = self._resolve(qval(query, "path"))
        if target is None or not target.is_file():
            return self._error(404, "файл не найден")
        size = target.stat().st_size
        start, end = 0, size - 1
        status = 200
        range_header = self.headers.get("Range", "")
        if range_header:
            self.log_message("range %s", range_header)
        if range_header.startswith("bytes="):
            try:
                spec = range_header[6:].split(",")[0].strip()
                first, _, last = spec.partition("-")
                if first:
                    start = int(first)
                if last:
                    end = int(last)
                if first == "" and last:
                    start = max(0, size - int(last))
                    end = size - 1
                end = min(end, size - 1)
                if start > end or start >= size:
                    self.send_response(416)
                    self.send_header("Content-Range", f"bytes */{size}")
                    self.end_headers()
                    return
                status = 206
            except ValueError:
                start, end = 0, size - 1

        length = end - start + 1
        disposition = "inline" if qval(query, "inline", "0") == "1" else "attachment"
        quoted = urllib.parse.quote(target.name)
        self.send_response(status)
        self.send_header("Content-Type", content_type(target.name))
        self.send_header("Content-Length", str(length))
        self.send_header("Accept-Ranges", "bytes")
        self.send_header("Content-Disposition",
                         f"{disposition}; filename*=UTF-8''{quoted}")
        if status == 206:
            self.send_header("Content-Range", f"bytes {start}-{end}/{size}")
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        try:
            with open(target, "rb") as fh:
                fh.seek(start)
                remaining = length
                while remaining > 0:
                    data = fh.read(min(CHUNK, remaining))
                    if not data:
                        break
                    self.wfile.write(data)
                    remaining -= len(data)
        except (BrokenPipeError, ConnectionResetError):
            pass

    # ---------- static ----------
    def _legacy_browser(self) -> bool:
        """Старый WebView (Android 5–6, Chrome < 80) не тянет основной интерфейс."""
        if "lite=1" in (self.path or ""):
            return True
        m = re.search(r"Chrome/(\d+)", self.headers.get("User-Agent") or "")
        return bool(m) and int(m.group(1)) < 80

    def _serve_ui(self):
        try:
            body = (LITE_UI_FILE if self._legacy_browser() else UI_FILE).read_bytes()
        except OSError:
            body = "<h1>zmdrop</h1><p>ui.html не найден рядом с zmdropd.py</p>".encode()
        self.send_response(200)
        self.send_header("Content-Type", "text/html; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-cache")
        self.end_headers()
        self.wfile.write(body)

    def _serve_hero(self):
        try:
            body = HERO_FILE.read_bytes()
        except OSError:
            return self._error(404, "нет картинки")
        self.send_response(200)
        self.send_header("Content-Type", "image/jpeg")
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "max-age=3600")
        self.end_headers()
        self.wfile.write(body)

    def _serve_font(self, name: str):
        file = FONT_DIR / name
        try:
            body = file.read_bytes()
        except OSError:
            return self._error(404, "нет шрифта")
        self.send_response(200)
        self.send_header("Content-Type", "font/woff2")
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "public, max-age=31536000, immutable")
        self.end_headers()
        self.wfile.write(body)

    def _serve_manifest(self):
        body = json.dumps({
            "name": "zmdrop", "short_name": "zmdrop", "start_url": "/",
            "display": "standalone", "background_color": "#17111b",
            "theme_color": "#17111b",
            "icons": [{"src": "/icon.svg", "sizes": "any", "type": "image/svg+xml"}],
        }, ensure_ascii=False).encode()
        self.send_response(200)
        self.send_header("Content-Type", "application/manifest+json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def _serve_icon(self):
        body = ICON_SVG.encode()
        self.send_response(200)
        self.send_header("Content-Type", "image/svg+xml")
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "public, max-age=86400")
        self.end_headers()
        self.wfile.write(body)


ICON_SVG = """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 512 512">
<defs><linearGradient id="g" x1="0" y1="0" x2="1" y2="1">
<stop offset="0" stop-color="#ffb38a"/><stop offset="1" stop-color="#c9b6ff"/></linearGradient></defs>
<rect width="512" height="512" rx="112" fill="#17111b"/>
<path d="M256 96c-46 62-104 126-104 194a104 104 0 0 0 208 0c0-68-58-132-104-194z" fill="url(#g)"/>
<path d="M256 168c-28 38-58 74-58 108a58 58 0 0 0 116 0c0-34-30-70-58-108z" fill="#17111b" opacity=".18"/>
</svg>"""


# ---------- discovery ----------
class Discovery(threading.Thread):
    def __init__(self, http_port: int, name: str):
        super().__init__(daemon=True)
        self.http_port = http_port
        self.name_ = name
        self.stop = threading.Event()

    def run(self):
        sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        try:
            sock.bind(("0.0.0.0", DISCOVERY_PORT))
            sock.settimeout(1.0)
        except OSError:
            return
        while not self.stop.is_set():
            try:
                data, addr = sock.recvfrom(256)
            except socket.timeout:
                continue
            except OSError:
                break
            if data.strip().upper() != b"DROP_DISCOVER":
                continue
            reply = json.dumps({"ok": True, "app": APP, "port": self.http_port,
                                "name": self.name_}).encode()
            try:
                sock.sendto(reply, addr)
            except OSError:
                pass
        sock.close()


# ---------- main ----------
def local_ips() -> list[tuple[str, str]]:
    result: list[tuple[str, str]] = []
    try:
        out = subprocess.run(["ip", "-4", "-o", "addr", "show"], capture_output=True,
                             text=True, timeout=3).stdout
        skip_prefixes = ("lo", "docker", "veth", "br-", "virbr", "tun", "tap", "wg")
        for line in out.splitlines():
            parts = line.split()
            if len(parts) < 4 or parts[1].startswith(skip_prefixes):
                continue
            cidr = parts[3]
            ip = cidr.split("/")[0]
            if is_lan(ip) and ip not in dict(result).values():
                result.append((parts[1], ip))
    except Exception:  # noqa: BLE001
        pass
    if not result:
        try:
            probe = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
            probe.connect(("8.8.8.8", 80))
            result.append(("default", probe.getsockname()[0]))
            probe.close()
        except OSError:
            pass
    return result


def open_portal(port: int):
    token = load_token()
    url = f"http://127.0.0.1:{port}/?t={token}"
    print(f"  открываю {url}")
    try:
        webbrowser.open(url)
    except Exception as exc:  # noqa: BLE001
        print(f"  не удалось открыть браузер: {exc}")
        print(f"  открой вручную: {url}")


def print_banner(port: int, base: Path, qr: bool, token: str):
    ips = local_ips()
    print(f"\n  zmdrop {VERSION} · папка {base}")
    if not ips:
        print("  не нашёл сетевой адрес, проверь подключение")
    for iface, ip in ips:
        url = f"http://{ip}:{port}/?t={token}"
        print(f"  · {iface:<12} {url}")
    if ips:
        url = f"http://{ips[0][1]}:{port}/?t={token}"
        if qr:
            try:
                subprocess.run(["qrencode", "-t", "ANSIUTF8", "-m", "1", url], timeout=5)
            except Exception:  # noqa: BLE001
                pass
        print(f"  токен: {token}")
        print("  Телефон: открой адрес/QR один раз — токен запомнится сам.")
    print()


def install_service(args):
    exe = Path(sys.executable)
    script = Path(__file__).resolve()
    unit_dir = Path.home() / ".config" / "systemd" / "user"
    unit_dir.mkdir(parents=True, exist_ok=True)
    unit = unit_dir / "zmdrop.service"
    exec_line = f'"{exe}" "{script}" --dir "{args.dir}" --port {args.port}'
    unit.write_text(
        "[Unit]\nDescription=zmdrop file portal\nAfter=network-online.target\n\n"
        "[Service]\nType=simple\n" + f"ExecStart={exec_line}\n" +
        "Restart=on-failure\nRestartSec=3\n\n"
        "[Install]\nWantedBy=default.target\n",
        encoding="utf-8",
    )
    bin_dir = Path.home() / ".local" / "bin"
    link = bin_dir / "zmdrop"
    if not link.exists():
        try:
            bin_dir.mkdir(parents=True, exist_ok=True)
            link.symlink_to(script)
        except OSError:
            pass
    subprocess.run(["systemctl", "--user", "daemon-reload"], check=False)
    subprocess.run(["systemctl", "--user", "enable", "--now", "zmdrop.service"], check=False)
    print(f"  установлено: {unit}")
    print(f"  команда:     {Path.home() / '.local' / 'bin' / 'zmdrop'}")
    print("  статус:  systemctl --user status zmdrop")
    print("  логи:    journalctl --user -u zmdrop -f")
    print("  фаервол (если включён ufw) — только частные сети:")
    for net in ("192.168.0.0/16", "10.0.0.0/8", "172.16.0.0/12"):
        print(f"    sudo ufw allow from {net} to any port 47820 proto tcp")
        print(f"    sudo ufw allow from {net} to any port 47821 proto udp")


def main():
    parser = argparse.ArgumentParser(description="zmdrop — файлы между телефоном и ПК")
    parser.add_argument("--dir", default=str(DEFAULT_DIR), help="папка хранения")
    parser.add_argument("--port", type=int, default=DEFAULT_PORT, help="http-порт")
    parser.add_argument("--qr", action="store_true", help="показать QR-код адреса")
    parser.add_argument("--install", action="store_true", help="автозапуск systemd --user")
    parser.add_argument("--show", action="store_true", help="только показать адрес и QR")
    parser.add_argument("--open", action="store_true", help="открыть портал в браузере")
    parser.add_argument("--no-discovery", action="store_true", help="без UDP-обнаружения")
    args = parser.parse_args()

    base = Path(args.dir).expanduser().resolve()
    base.mkdir(parents=True, exist_ok=True)

    if args.install:
        install_service(args)
        return

    token = load_token()

    if args.open:
        return open_portal(args.port)

    if args.show:
        print_banner(args.port, base, True, token)
        return

    Handler.base = base
    Handler.port = args.port
    Handler.token = token
    try:
        httpd = ThreadingHTTPServer(("0.0.0.0", args.port), Handler)
    except OSError as exc:
        print(f"\n  порт {args.port} занят — похоже, zmdrop уже запущен ({exc}).")
        print("  адрес и QR: zmdrop --show\n")
        return
    httpd.daemon_threads = True

    if not args.no_discovery:
        Discovery(args.port, socket.gethostname()).start()

    print_banner(args.port, base, args.qr, token)
    sys.stdout.flush()
    try:
        httpd.serve_forever()
    except KeyboardInterrupt:
        print("\n  пока 👋")


if __name__ == "__main__":
    main()
