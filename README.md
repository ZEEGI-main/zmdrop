<p align="center"><a href="https://zeegi-main.github.io/zmdrop/"><img src="docs/screenshots/banner.png" alt="zmdrop: файлы между телефоном и ПК без облака"></a></p>

<p align="center">
  <a href="https://github.com/ZEEGI-main/zmdrop/releases/latest"><img alt="Релиз" src="https://img.shields.io/github/v/release/ZEEGI-main/zmdrop?color=69eab7&labelColor=101113&label=релиз"></a>
  <img alt="Android 5.1+" src="https://img.shields.io/badge/Android-5.1%2B-69eab7?labelColor=101113&logo=android&logoColor=white">
  <img alt="Python 3.9+" src="https://img.shields.io/badge/Python-3.9%2B-69eab7?labelColor=101113&logo=python&logoColor=white">
  <a href="LICENSE"><img alt="MIT" src="https://img.shields.io/badge/лицензия-MIT-69eab7?labelColor=101113"></a>
</p>

<p align="center">
  <a href="https://zeegi-main.github.io/zmdrop/"><b>Сайт</b></a> ·
  <a href="https://github.com/ZEEGI-main/zmdrop/releases/latest"><b>Скачать APK</b></a> ·
  <a href="#установка"><b>Установка</b></a> ·
  <a href="#english"><b>English</b></a>
</p>

**zmdrop** передаёт файлы между Android-телефоном и компьютером на Linux по
локальной сети. Без облака, аккаунтов и кабелей. На ПК работает маленький сервер
на чистом Python, телефон подключается через приложение или браузер. Подходит
и домашний Wi-Fi, и хотспот телефона.

<p align="center"><img src="docs/screenshots/portal-desktop.png" alt="Портал zmdrop на компьютере"></p>

## Возможности

| | |
| --- | --- |
| **В обе стороны** | Перетащи файл в браузере, и он доступен на телефоне. Отправь с телефона, и он в `~/ZMDrop` на ПК. |
| **Подключение по QR** | Наведи камеру на код из `zmdrop --show`: адрес и токен подставятся сами. |
| **Автообнаружение** | Приложение само находит ПК в сети, даже если его IP сменился. |
| **Докачка** | Скачивание на телефон продолжается с места обрыва, прогресс виден в уведомлении. |
| **Своя папка** | Папка на телефоне выбирается один раз, можно на SD-карте. |
| **Доступ по токену** | Без токена файлы не открыть, перебор ограничен. |
| **Три темы** | Акцентные цвета, плотность, отключение анимаций. Шрифты отдаёт сам сервер, интернет не нужен. |
| **Без зависимостей** | Сервер использует только стандартную библиотеку Python, APK собирается без Gradle. |

| Ночная смена | Фарфор | Тихий порт |
| :---: | :---: | :---: |
| <img src="docs/screenshots/theme-night.webp" width="260" alt="Тема «Ночная смена»"> | <img src="docs/screenshots/theme-porcelain.webp" width="260" alt="Тема «Фарфор»"> | <img src="docs/screenshots/theme-port.webp" width="260" alt="Тема «Тихий порт»"> |

## Установка

### 1. Компьютер (Linux)

Нужен Python 3.9+ и, по желанию, `qrencode` для QR-кода.

```bash
git clone https://github.com/ZEEGI-main/zmdrop.git
cd zmdrop
./server/zmdropd.py --install    # автозапуск + команда zmdrop
zmdrop --show                    # адрес, токен и QR
```

> [!IMPORTANT]
> Если телефон не видит компьютер, чаще всего мешает файрвол. Правила для ufw ниже.

<details>
<summary><b>Правила для ufw</b></summary>

Если включён ufw, открой порты **только для частных диапазонов** — сеть может
меняться, поэтому не привязывайся к текущей подсети:

```bash
for net in 192.168.0.0/16 10.0.0.0/8 172.16.0.0/12; do
  sudo ufw allow from "$net" to any port 47820 proto tcp
  sudo ufw allow from "$net" to any port 47821 proto udp
done
```

</details>

<details>
<summary><b>Где лежат файлы и как смотреть журнал</b></summary>

Файлы лежат в `~/ZMDrop` (меняется флагом `--dir`). Сервис стартует при входе
в систему:

```bash
systemctl --user status zmdrop
journalctl --user -u zmdrop -f
```

</details>

### 2. Телефон (Android 5.1+)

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

## Подробнее

<details>
<summary><b>Как это работает и API</b></summary>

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

</details>

<details>
<summary><b>Безопасность</b></summary>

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

</details>

<details>
<summary><b>Все команды и ярлык в меню</b></summary>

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

</details>

<details>
<summary><b>Сборка APK</b></summary>

Нужен Android SDK (`ANDROID_HOME` или `~/Android/Sdk`), build-tools 34+ и JDK.

```bash
cd android
./build.sh          # aapt2 → javac → d8 → zipalign → apksigner
```

Готовый `android/zmdrop.apk` подписывается debug-ключом
`~/.android/debug.keystore` (создаётся при первой сборке). Для публикации
в маркете замени ключ на свой.

</details>

<details>
<summary><b>Структура проекта</b></summary>

```
server/zmdropd.py        сервер: HTTP/UI/API, discovery, CLI
server/ui.html           портал (тёмный, мобильный, drag&drop)
server/icon.svg          иконка
android/                 исходники приложения (WebView + UDP)
android/build.sh         сборка APK без Gradle
docs/screenshots/        скриншоты для README
```

</details>

<details>
<summary><b>Ограничения</b></summary>

- ПК должен быть включён; сервер поднимается при входе в систему.
- Нужна одна локальная сеть. В гостевых сетях с изоляцией клиентов
  автообнаружение не сработает — введи адрес вручную на экране подключения.
- Нет шифрования трафика (HTTP) — токен защищает доступ, но не от прослушивания
  в недоверенной сети.
- FAT32-флешка не примет файлы больше 4 ГБ — ограничение файловой системы.

</details>

> [!NOTE]
> Трафик идёт по обычному HTTP без шифрования. Пользуйся zmdrop в сети, которой доверяешь.

## English

zmdrop is a tiny zero-config file exchange between an Android phone and a Linux
PC on the same LAN. A stdlib-only Python server serves a dark web portal,
files, and a token-protected API; UDP discovery finds the PC automatically. The
Android app wraps the portal in a WebView with a custom SAF downloader
(resume, SD-card support, notifications). No cloud, no accounts, no Gradle.

```bash
git clone https://github.com/ZEEGI-main/zmdrop.git && cd zmdrop
./server/zmdropd.py --install && zmdrop --show
```

Then install the APK from [Releases](https://github.com/ZEEGI-main/zmdrop/releases/latest) and scan the QR code.

## Лицензия

[MIT](LICENSE) © zmdrop contributors
