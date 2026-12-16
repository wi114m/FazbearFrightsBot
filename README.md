# FazbearFrightsBot

[![build](https://github.com/wi114m/FazbearFrightsBot/actions/workflows/build.yml/badge.svg)](https://github.com/wi114m/FazbearFrightsBot/actions/workflows/build.yml)

Telegram-бот для завантаження відео та музики з популярних сайтів, з конвертерами, стікерами і грою «Мафія».
Працює на домашньому сервері й чесно каже користувачам, коли зникло світло.

**Спробувати:** [@FazbearFrightsBot](https://t.me/FazbearFrightsBot). Бот живе на домашньому ноутбуці, тож під час
довгих відключень світла він може бути офлайн (див. [нижче](#ноутбук-як-сервер-і-відключення-світла)).

Бот — частина екосистеми LinkUp, тому пакет у коді зветься `ua.linkup`, а сервіс і користувач на сервері — `linkup`.

*English version below.*

<p>
  <img src="docs/screenshots/video.png" alt="Video with quality, audio and GIF buttons" width="300">
  <img src="docs/screenshots/music.png" alt="Music search" width="300">
</p>
<p>
  <img src="docs/screenshots/settings.png" alt="/settings" width="300">
  <img src="docs/screenshots/start.png" alt="/start" width="300">
</p>

## Можливості

- **Відео за посиланням:** TikTok, Instagram, X/Twitter, Reddit, Pinterest, YouTube Shorts, Twitch-кліпи, Facebook.
  Під кожним відео є кнопка «Тільки аудіо».
- **Музика:** пошук за назвою, YouTube- і SoundCloud-посилання → mp3 з обкладинкою і тегами.
- **Миттєві повтори:** те, що бот уже надсилав, приходить одразу з кешу Telegram, без повторного завантаження.
- **Конвертери:** відео → GIF, кружечок або стиснене відео; відео чи голосове → mp3.
- **Фото:** стікер з фото, видалення фону (rembg).
- **Мафія** у гілках (topics) супергрупи.
- **Світло:** без живлення бот відповідає «немає світла», а на повідомлення, що прийшли під час відключення,
  пояснює, чому не відповів. `/power` показує статистику відключень.
- **Черга:** важкі задачі виконуються по черзі з позицією і таймаутами; є антиспам.
- **Мови:** українська, англійська, німецька, іспанська.

### Команди

| Для всіх | |
|---|---|
| `/start` | привітання і що вміє бот |
| `/settings` | мова, якість відео за замовчуванням, формат музики (mp3 / m4a) |
| `@бот назва пісні` | у будь-якому чаті: знайдені треки вставляються в розмову (inline-режим) |
| `/power` | чи є зараз світло, відключення за добу й тиждень |

| Для адмінів (`ADMIN_IDS`) | |
|---|---|
| `/stats` | користувачі, завантаження, топ джерел |
| `/status` | аптайм, CPU, RAM, температура, диск, батарея, черга, версія yt-dlp |
| `/broadcast текст` | розсилка всім з попереднім переглядом і підтвердженням |
| `/ban`, `/unban` | за id, `@username` або відповіддю на повідомлення |
| `/update_ytdlp` | оновити yt-dlp зараз (без цього він оновлюється щодня сам) |
| `/post_promo`, `/join_thread`, `/stop_mafia` | пост у канал, прив'язка до гілки, зупинка мафії |

## Встановлення на Ubuntu Server

Потрібна Ubuntu 22.04 або 24.04 (x86_64 чи arm64) і доступ через `sudo`.
Скрипт ставить Java 21, ffmpeg, yt-dlp, deno (потрібен yt-dlp для YouTube) і rembg у venv,
створює користувача `linkup` і systemd-сервіс, який сам піднімається після перезавантаження.

**З релізу** (нічого не треба збирати):

```bash
curl -LO https://github.com/wi114m/FazbearFrightsBot/releases/latest/download/linkup-bot-vX.Y.Z.tar.gz
tar xzf linkup-bot-vX.Y.Z.tar.gz
sudo ./linkup-bot-vX.Y.Z/install.sh
```

**З коду:**

```bash
git clone https://github.com/wi114m/FazbearFrightsBot.git && cd FazbearFrightsBot
sudo apt install -y openjdk-21-jdk-headless
./mvnw package
sudo ./server/install.sh
```

Далі заповни налаштування і запусти:

```bash
sudo nano /etc/linkup/linkup.env      # BOT_TOKEN, BOT_USERNAME, ADMIN_IDS
sudo systemctl start linkup-bot
sudo journalctl -u linkup-bot -f      # живий лог
```

Опції скрипта: `--jar ФАЙЛ`, `--no-rembg`, `--no-deno`, `--keep-lid` (див. `install.sh --help`).

**Оновлення:** новий jar (зібраний або з релізу) і ще раз `sudo ./install.sh`. Налаштування і база
лишаються, попередній jar зберігається як `linkup-bot.jar.prev`.

### Де що лежить

| | |
|---|---|
| `/etc/linkup/linkup.env` | налаштування й секрети (читає лише root і `linkup`) |
| `/opt/linkup/linkup-bot.jar` | бот |
| `/opt/linkup/data/bot.db` | база SQLite: користувачі, історія, кеш file_id, відключення |
| `/opt/linkup/logs/` | логи (ротація 14 днів, не більше 500 МБ); те саме в `journalctl` |
| `/opt/linkup/bin/` | yt-dlp і deno |

**Перенести базу з Windows:** зупини бота (`sudo systemctl stop linkup-bot`), скопіюй `data/bot.db` у
`/opt/linkup/data/`, виконай `sudo chown linkup:linkup /opt/linkup/data/bot.db` і запусти бота знову.

### Ноутбук як сервер і відключення світла

- Скрипт вимикає сон при закритій кришці (`/etc/systemd/logind.conf.d/50-linkup-lid.conf`, діє після
  перезавантаження). Щоб цього не робити, запускай з `--keep-lid`.
- Сервіс перезапускається завжди (`Restart=always`) і стартує після появи мережі. Якщо Telegram відхилить
  токен, сервіс зупиниться, а не крутитиметься даремно: виправ `BOT_TOKEN` і запусти знову.
- Вимкнений ноутбук сам не ввімкнеться, тому без світла бот не вимикає сервер, а присипляє його (suspend to RAM)
  з будильником: через `POWER_SLEEP_AFTER_MINUTES` хвилин без світла й інтернету сервер засинає, прокидається кожні
  `POWER_WAKE_MINUTES` хвилин і, коли світло повернулося, просто працює далі. Якщо інтернет без світла є
  (роутер на ДБЖ), бот відповідає, поки батарея не сяде до `POWER_SLEEP_BATTERY_PERCENT`. Це робить
  `linkup-sleep.service` (rtcwake); перевірити: `sudo systemctl start linkup-sleep`.
- Бот рахує батарею з `/sys/class/power_supply`. Для перевірки можна вказати `POWER_OVERRIDE=battery` або `mains`.

### Великі файли (необов'язково)

Звичайний Bot API надсилає файли до 50 МБ. З [Local Bot API Server](https://github.com/tdlib/telegram-bot-api)
на тому ж сервері ліміт 2 ГБ: збери його за інструкцією, запусти на `127.0.0.1:8081` і вкажи
`TELEGRAM_API_URL=http://127.0.0.1:8081`.

## Розробка (Windows або Linux)

```powershell
copy .env.example .env      # заповни BOT_TOKEN, шляхи до yt-dlp і ffmpeg
.\mvnw.cmd package
java -jar target/linkup-bot.jar
```

Усі налаштування описані в `.env.example`; змінні оточення мають перевагу над файлом.
Тести (`.\mvnw.cmd test`) не читають справжній `.env`.

**CI:** GitHub Actions збирає і тестує кожен push. Тег `v*` (наприклад, `git tag v1.0.0 && git push --tags`)
публікує реліз з jar і архівом для `install.sh`.

---

# FazbearFrightsBot (English)

A Telegram bot that downloads videos and music from popular sites, with converters, stickers and a Mafia game.
It runs on a home server and tells users honestly when the power is out.

**Try it:** [@FazbearFrightsBot](https://t.me/FazbearFrightsBot). It runs on a laptop at home, so during long power
cuts it may be offline for a while.

The bot is part of the LinkUp ecosystem, hence the `ua.linkup` package and the `linkup` service and user on the server.

<p>
  <img src="docs/screenshots/video.png" alt="Video with quality, audio and GIF buttons" width="300">
  <img src="docs/screenshots/music.png" alt="Music search" width="300">
</p>
<p>
  <img src="docs/screenshots/settings.png" alt="/settings" width="300">
  <img src="docs/screenshots/start.png" alt="/start" width="300">
</p>

## Features

- **Videos from links:** TikTok, Instagram, X/Twitter, Reddit, Pinterest, YouTube Shorts, Twitch clips, Facebook,
  each with an "Audio only" button.
- **Music:** search by title; YouTube and SoundCloud links → mp3 with cover art and tags.
- **Instant repeats:** anything already sent comes straight from Telegram's cache.
- **Converters:** video → GIF, video note or a smaller video; video or voice message → mp3.
- **Photos:** stickers from photos, background removal (rembg).
- **Mafia** game in supergroup topics.
- **Power cuts:** on battery the bot replies "no power right now"; messages that arrived during an outage get an
  explanation instead of silence. `/power` shows outage statistics.
- **Queue** for heavy tasks with position and timeouts; per-user rate limit.
- **Languages:** Ukrainian, English, German, Spanish.

`/settings` picks the language, default video quality and mp3/m4a. Inline mode: type `@bot song title` in any chat.

Admin commands (`ADMIN_IDS`): `/stats`, `/status`, `/broadcast text` (with confirmation), `/ban`, `/unban`,
`/update_ytdlp`, `/post_promo`, `/join_thread`, `/stop_mafia`.

## Install on Ubuntu Server

Ubuntu 22.04 or 24.04 (x86_64 or arm64) with `sudo`. The script installs Java 21, ffmpeg, yt-dlp, deno and rembg,
creates the `linkup` user and a systemd service that starts on boot and restarts on failure.

```bash
# from a release
tar xzf linkup-bot-vX.Y.Z.tar.gz && sudo ./linkup-bot-vX.Y.Z/install.sh
# or from source
./mvnw package && sudo ./server/install.sh

sudo nano /etc/linkup/linkup.env      # BOT_TOKEN, BOT_USERNAME, ADMIN_IDS
sudo systemctl start linkup-bot
sudo journalctl -u linkup-bot -f
```

Run the script again to update; settings and the database are kept. Options: `--jar FILE`, `--no-rembg`,
`--no-deno`, `--keep-lid`.

Files: settings in `/etc/linkup/linkup.env`; jar, `data/bot.db`, `logs/` and `bin/` (yt-dlp, deno) in `/opt/linkup/`.

The script tells logind to ignore the laptop lid (`--keep-lid` skips that). For files up to 2 GB, run a
[Local Bot API Server](https://github.com/tdlib/telegram-bot-api) and set `TELEGRAM_API_URL=http://127.0.0.1:8081`.

## Development

Copy `.env.example` to `.env`, fill it in, then `./mvnw package` and `java -jar target/linkup-bot.jar`.
Every push is built and tested by GitHub Actions; a `v*` tag publishes a release with the jar and the install archive.
