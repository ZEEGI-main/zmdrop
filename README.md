<p align="center"><img src="docs/screenshots/banner.png" alt="zmdrop"></p>

<p align="center">
  <img alt="MIT" src="https://img.shields.io/badge/license-MIT-5eead4">
  <img alt="Python" src="https://img.shields.io/badge/Python-3.9%2B-5eead4">
  <img alt="Android" src="https://img.shields.io/badge/Android-5.1%2B-818cf8">
  <a href="https://github.com/ZEEGI-main/zmdrop/releases/latest"><img alt="release" src="https://img.shields.io/github/v/release/ZEEGI-main/zmdrop?color=818cf8"></a>
</p>

**zmdrop** — обмен файлами между телефоном и ПК по локальной сети: без облака,
аккаунтов, кабелей и настройки на каждый раз. На ПК крутится маленький сервер
на чистом Python, телефон подключается через приложение или браузер. Работает
и на общем Wi-Fi, и на хотспоте телефона.

## Скриншоты

| Телефон | Портал |
| :---: | :---: |
| <img src="docs/screenshots/app.png" width="330" alt="Приложение zmdrop"> | <img src="docs/screenshots/portal-mobile.png" width="330" alt="Портал на телефоне"> |

<p align="center"><img src="docs/screenshots/portal-desktop.png" alt="Портал на ПК"></p>

| Вход по токену | Выбор папки на телефоне |
| :---: | :---: |
| <img src="docs/screenshots/login.png" width="300" alt="Вход по токену"> | <img src="docs/screenshots/folder.png" width="300" alt="Папка загрузок"> |

## Возможности

- **В обе стороны:** перетащил файл в браузере — он на телефоне; нажал
  «Скачать» на телефоне — файл в `~/ZMDrop` на ПК.
- **Автообнаружение:** приложение находит ПК по UDP и запоминает адрес, даже
  если IP сменился после переподключения к сети.
- **Подключение по QR:** на экране подключения есть кнопка «Сканировать QR
  с ПК» — навёл камеру на QR из `zmdrop --show`, и адрес с токеном
  подставились сами, без ручного ввода.
- **Токен:** все API закрыты токеном, который создаётся сам. Один раз ввёл —
  браузер и приложение запоминают. В логах токен маскируется. После 5 неверных
  попыток с одного IP — пауза 60 с (429), чтобы токен нельзя было перебирать.
- **Свой загрузчик на Android:** папка выбирается один раз через системный
  пикер (можно SD-карту), поддерживаются Range и докачка, прогресс и «Готово»
  в уведомлении, кириллица в именах. Скачанный `zmdrop.apk` ставится сразу:
  кнопка «Установить» в уведомлении или в приложении, без проводника.
- **Три темы и настройки:** «Ночная смена», «Фарфор» и «Тихий порт», акценты,
  плотность, отключение анимаций. Шрифты отдаёт сам сервер — интернет не нужен.
  Экран подключения в приложении подстраивается под выбранную тему и помнит
  недавние адреса ПК.
- **Без Gradle:** сервер — только стандартная библиотека Python 3.9+; APK
  собирается штатными `aapt2 + javac + d8 + apksigner`; для QR-сканера
  подключён ZXing core (`android/libs/core-3.5.3.jar`).
- **Автозапуск** через `systemd --user`, правила ufw только для частных сетей.

## Установка

### ПК (Linux)

Нужен Python 3.9+ и, по желанию, `qrencode` для QR-кода.

```bash
git clone https://github.com/ZEEGI-main/zmdrop.git
cd zmdrop
./server/zmdropd.py --install    # сервис systemd --user + команда zmdrop
zmdrop --show                    # адрес, токен и QR
```

Файлы лежат в `~/ZMDrop` (меняется флагом `--dir`). Сервис стартует при входе
в систему:

```bash
systemctl --user status zmdrop
journalctl --user -u zmdrop -f
```

Если включён ufw, открой порты **только для частных диапазонов** — сеть может
меняться, поэтому не привязывайся к текущей подсети:

```bash
for net in 192.168.0.0/16 10.0.0.0/8 172.16.0.0/12; do
  sudo ufw allow from "$net" to any port 47820 proto tcp
  sudo ufw allow from "$net" to any port 47821 proto udp
done
```

### Телефон (Android 5.1+)

1. Скачай APK из [Releases](https://github.com/ZEEGI-main/zmdrop/releases/latest)
   или прямо с портала ПК (`zmdrop.apk` в списке файлов).
2. Разреши установку из этого источника и установи.
3. Открой **zmdrop**: приложение найдёт ПК по сети, один раз попросит токен
   из `zmdrop --show` и запомнит его. Или нажми «Сканировать QR с ПК»
   и наведи камеру на QR-код в терминале.
4. Обновления: скачай `zmdrop.apk` с портала — в уведомлении появится
   «Установить». При первом разе Android попросит разрешить установку из этого
   источника (Настройки → Приложения → zmdrop).

Без приложения тоже работает: открой в браузере ссылку из `zmdrop --show`
(или отсканируй QR) — токен подставится сам.

## Как это работает

```
телефон ── Wi-Fi / хотспот ── ПК
   │  HTTP :47820 (UI + API)     │
   └─ UDP :47821 discovery ──────┘
```

- **UDP 47821** отвечает на `DROP_DISCOVER` коротким JSON
  `{ok, app, port, name}` — без имён файлов.
- **HTTP 47820** отдаёт портал и API:

| Метод | Путь | Назначение |
| --- | --- | --- |
| GET | `/api/ping` | проверка связи (без токена, без файлов) |
| GET | `/api/list?dir=` | список файлов |
| GET | `/api/download?path=` | скачивание (Range) |
| PUT | `/api/file?dir=&name=` | загрузка файла |
| DELETE | `/api/file?path=` | удаление |
| POST | `/api/mkdir?dir=&name=` | создание папки |
| GET | `/api/space` | свободное место |

Все `/api/*`, кроме `ping`, требуют токен: `?t=…`, заголовок
`X-ZMDrop-Token` или cookie, которую ставит портал.

## Безопасность

- Токен (10 символов) создаётся при первом запуске и хранится в
  `~/.config/zmdrop/config.json` с правами `600`.
- Ссылка `?t=…` один раз ставит cookie на год — дальше можно открывать портал
  без параметра.
- Токен в журнале запросов маскируется (`t=***`), cookie не логируется.
- Перебор токена ограничен: 5 ошибок с одного IP за 10 минут → блокировка 60 с
  (ответ 429 + `Retry-After`); правильный токен и `/api/ping` работают.
- Сервер отвечает только приватным адресам (`192.168/16`, `10/8`,
  `172.16/12`, `100.64/10`, loopback/link-local), в интернет ничего не
  выставлено.
- HTTP без шифрования: используй доверенную домашнюю сеть. Для гостевого Wi-Fi
  с изоляцией клиентов включи токен и не публикуй ссылку с ним.

Сменить токен:

```bash
rm ~/.config/zmdrop/config.json
systemctl --user restart zmdrop
```

## Команды

```bash
zmdrop                  # запустить вручную (если сервис выключен)
zmdrop --show           # адрес, токен и QR, ничего не запуская
zmdrop --open           # открыть портал в браузере уже с токеном
zmdrop --qr             # запустить и показать QR
zmdrop --dir ~/Другое   # другая папка хранения
zmdrop --port 47820     # другой HTTP-порт
zmdrop --install        # (пере)установить автозапуск systemd --user
```

На ПК ярлык в меню приложений создаётся вручную (пример для Hyprland/GNOME):

```bash
mkdir -p ~/.local/share/applications
cat > ~/.local/share/applications/zmdrop.desktop <<'EOF'
[Desktop Entry]
Type=Application
Name=zmdrop
Comment=Файлы между ПК и телефоном
Exec=zmdrop --open
Icon=zmdrop
Terminal=false
Categories=Network;FileTransfer;
EOF
```

Иконку можно взять из `server/icon.svg`:
`~/.local/share/icons/hicolor/scalable/apps/zmdrop.svg`.

## Сборка APK

Нужен Android SDK (`ANDROID_HOME` или `~/Android/Sdk`), build-tools 34+ и JDK.

```bash
cd android
./build.sh          # aapt2 → javac → d8 → zipalign → apksigner
```

Готовый `android/zmdrop.apk` подписывается debug-ключом
`~/.android/debug.keystore` (создаётся при первой сборке). Для публикации
в маркете замени ключ на свой.

## Структура

```
server/zmdropd.py        сервер: HTTP/UI/API, discovery, CLI
server/ui.html           портал (тёмный, мобильный, drag&drop)
server/icon.svg          иконка
android/                 исходники приложения (WebView + UDP)
android/build.sh         сборка APK без Gradle
docs/screenshots/        скриншоты для README
```

## Ограничения

- ПК должен быть включён; сервер поднимается при входе в систему.
- Нужна одна локальная сеть. В гостевых сетях с изоляцией клиентов
  автообнаружение не сработает — введи адрес вручную на экране подключения.
- Нет шифрования трафика (HTTP) — токен защищает доступ, но не от прослушивания
  в недоверенной сети.
- FAT32-флешка не примет файлы больше 4 ГБ — ограничение файловой системы.

## English

zmdrop is a tiny zero-config file exchange between an Android phone and a Linux
PC on the same LAN. A stdlib-only Python server serves a dark web portal,
files, and a token-protected API; UDP discovery finds the PC automatically. The
Android app wraps the portal in a WebView with a custom SAF downloader
(resume, SD-card support, notifications). No cloud, no accounts, no Gradle.

## Лицензия

[MIT](LICENSE) © zmdrop contributors
