#!/usr/bin/env bash
# Installs or updates the bot on Ubuntu Server (22.04 / 24.04). Safe to run again: it updates
# the jar, yt-dlp and rembg and keeps the settings and the database.
#
#   sudo ./server/install.sh                    # from the repo, after ./mvnw package
#   sudo ./install.sh                           # from an unpacked release archive
#   sudo ./install.sh --jar /path/linkup-bot.jar
#
# Options:
#   --jar FILE     the bot jar to install (default: next to this script, or ../target/)
#   --no-rembg     skip rembg (stickers and background removal will not work)
#   --no-deno      skip deno (yt-dlp needs a JS runtime for many YouTube videos)
#   --keep-lid     do not change what closing the laptop lid does
#   --env FILE     take the settings from FILE (e.g. the .env used on Windows): BOT_TOKEN,
#                  ADMIN_IDS, ... Paths (*_PATH, *_DIR) and /imagine, upscale stay as on the server
#
# Layout:
#   /opt/linkup/linkup-bot.jar   the bot          /opt/linkup/data/bot.db   database
#   /opt/linkup/bin/             yt-dlp, deno     /opt/linkup/logs/         logs
#   /opt/linkup/venv/            gallery-dl, rembg  /etc/linkup/linkup.env  settings (secrets!)
set -euo pipefail

APP_USER=linkup
APP_DIR=/opt/linkup
CONF_DIR=/etc/linkup
CONF_FILE=$CONF_DIR/linkup.env
SERVICE=linkup-bot

SCRIPT_DIR=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
JAR=""
WITH_REMBG=1
WITH_DENO=1
SET_LID=1
IMPORT_ENV=""

while [[ $# -gt 0 ]]; do
    case "$1" in
        --jar) JAR=${2:?--jar needs a file}; shift 2 ;;
        --no-rembg) WITH_REMBG=0; shift ;;
        --no-deno) WITH_DENO=0; shift ;;
        --keep-lid) SET_LID=0; shift ;;
        --env) IMPORT_ENV=${2:?--env needs a file}; shift 2 ;;
        -h|--help) sed -n '2,22p' "$0"; exit 0 ;;
        *) echo "Unknown option: $1 (see --help)" >&2; exit 1 ;;
    esac
done

step() { printf '\n\033[1;34m==> %s\033[0m\n' "$*"; }
warn() { printf '\033[1;33m!! %s\033[0m\n' "$*" >&2; }
die()  { printf '\033[1;31mxx %s\033[0m\n' "$*" >&2; exit 1; }
as_app() { sudo -u "$APP_USER" -H "$@"; }

[[ $EUID -eq 0 ]] || die "Run with sudo: sudo $0 $*"
command -v apt-get >/dev/null || die "This script is for Ubuntu/Debian (apt-get not found)"

# --- find the files to install ---
if [[ -z $JAR ]]; then
    for candidate in "$SCRIPT_DIR/linkup-bot.jar" "$SCRIPT_DIR/../target/linkup-bot.jar"; do
        [[ -f $candidate ]] && { JAR=$candidate; break; }
    done
fi
[[ -n $JAR && -f $JAR ]] || die "linkup-bot.jar not found. Build it (./mvnw package) or pass --jar FILE"
[[ -z $IMPORT_ENV || -f $IMPORT_ENV ]] || die "--env: $IMPORT_ENV not found"
ENV_EXAMPLE=""
for candidate in "$SCRIPT_DIR/.env.example" "$SCRIPT_DIR/../.env.example"; do
    [[ -f $candidate ]] && { ENV_EXAMPLE=$candidate; break; }
done
[[ -n $ENV_EXAMPLE ]] || die ".env.example not found next to the script"
UNIT_FILE="$SCRIPT_DIR/linkup-bot.service"
SLEEP_UNIT_FILE="$SCRIPT_DIR/linkup-sleep.service"
[[ -f $UNIT_FILE ]] || die "linkup-bot.service not found next to the script"

case "$(uname -m)" in
    x86_64)  YTDLP_ASSET=yt-dlp_linux;         DENO_ASSET=deno-x86_64-unknown-linux-gnu.zip ;;
    aarch64) YTDLP_ASSET=yt-dlp_linux_aarch64; DENO_ASSET=deno-aarch64-unknown-linux-gnu.zip ;;
    *) die "Unsupported CPU architecture: $(uname -m)" ;;
esac

# --- system packages ---
step "Installing packages: Java 21, ffmpeg, python venv"
export DEBIAN_FRONTEND=noninteractive
apt-get update -q
apt-get install -y -q openjdk-21-jre-headless ffmpeg python3-venv curl ca-certificates unzip sqlite3

# --- user and folders ---
step "Creating user $APP_USER and $APP_DIR"
if ! id "$APP_USER" >/dev/null 2>&1; then
    useradd --system --home-dir "$APP_DIR" --shell /usr/sbin/nologin "$APP_USER"
fi
install -d -o "$APP_USER" -g "$APP_USER" -m 755 "$APP_DIR" "$APP_DIR/bin" "$APP_DIR/data" "$APP_DIR/downloads" "$APP_DIR/logs"

# --- yt-dlp (standalone binary, owned by the bot so its daily "yt-dlp -U" can replace it) ---
step "yt-dlp"
if [[ -x $APP_DIR/bin/yt-dlp ]]; then
    as_app "$APP_DIR/bin/yt-dlp" -U || warn "yt-dlp update failed, keeping the current version"
else
    curl -fL --retry 3 -o "$APP_DIR/bin/yt-dlp" "https://github.com/yt-dlp/yt-dlp/releases/latest/download/$YTDLP_ASSET"
    chmod 755 "$APP_DIR/bin/yt-dlp"
    chown "$APP_USER:$APP_USER" "$APP_DIR/bin/yt-dlp"
fi
echo "yt-dlp $("$APP_DIR/bin/yt-dlp" --version)"

# --- deno: the JS runtime yt-dlp uses for YouTube ---
if [[ $WITH_DENO -eq 1 ]]; then
    step "deno (JS runtime for yt-dlp)"
    if [[ -x $APP_DIR/bin/deno ]]; then
        as_app "$APP_DIR/bin/deno" upgrade -q || warn "deno upgrade failed, keeping the current version"
    else
        tmp=$(mktemp -d)
        curl -fL --retry 3 -o "$tmp/deno.zip" "https://github.com/denoland/deno/releases/latest/download/$DENO_ASSET"
        unzip -q -o "$tmp/deno.zip" -d "$tmp"
        install -o "$APP_USER" -g "$APP_USER" -m 755 "$tmp/deno" "$APP_DIR/bin/deno"
        rm -rf "$tmp"
    fi
    echo "$("$APP_DIR/bin/deno" --version | head -1)"
fi

# --- python venv: gallery-dl (photo posts), rembg (stickers, background removal) ---
step "Python tools in $APP_DIR/venv"
[[ -x $APP_DIR/venv/bin/python ]] || as_app python3 -m venv "$APP_DIR/venv"
as_app "$APP_DIR/venv/bin/pip" install -q --upgrade pip
as_app "$APP_DIR/venv/bin/pip" install -q --upgrade gallery-dl
echo "gallery-dl $("$APP_DIR/venv/bin/gallery-dl" --version)"
if [[ $WITH_REMBG -eq 1 ]]; then
    echo "Installing rembg (a few minutes on the first run)"
    as_app "$APP_DIR/venv/bin/pip" install -q --upgrade "rembg[cpu,cli]"
    echo "rembg ready (its ~170 MB model downloads on the first sticker)"
fi

# --- the bot ---
step "Installing the bot jar"
if [[ -f $APP_DIR/linkup-bot.jar ]]; then
    cp -p "$APP_DIR/linkup-bot.jar" "$APP_DIR/linkup-bot.jar.prev"
    echo "Previous version kept as $APP_DIR/linkup-bot.jar.prev"
fi
install -o root -g root -m 644 "$JAR" "$APP_DIR/linkup-bot.jar"

# --- settings ---
step "Settings in $CONF_FILE"
install -d -o root -g "$APP_USER" -m 750 "$CONF_DIR"
if [[ ! -f $CONF_FILE ]]; then
    # Start from .env.example with the server paths filled in
    sed -e 's/\r$//' \
        -e "s|^YT_DLP_PATH=.*|YT_DLP_PATH=$APP_DIR/bin/yt-dlp|" \
        -e "s|^FFMPEG_PATH=.*|FFMPEG_PATH=/usr/bin/ffmpeg|" \
        -e "s|^REMBG_PATH=.*|REMBG_PATH=$APP_DIR/venv/bin/rembg|" \
        -e "s|^GALLERY_DL_PATH=.*|GALLERY_DL_PATH=$APP_DIR/venv/bin/gallery-dl|" \
        -e "s|^PYTHON_PATH=.*|PYTHON_PATH=$APP_DIR/venv/bin/python|" \
        -e "s|^DOWNLOADS_DIR=.*|DOWNLOADS_DIR=$APP_DIR/downloads|" \
        -e "s|^DB_PATH=.*|DB_PATH=$APP_DIR/data/bot.db|" \
        -e "s|^FEATURE_IMAGINE=.*|FEATURE_IMAGINE=false|" \
        -e "s|^FEATURE_UPSCALE=.*|FEATURE_UPSCALE=false|" \
        "$ENV_EXAMPLE" > "$CONF_FILE"
    [[ $WITH_REMBG -eq 1 ]] || sed -i 's|^FEATURE_REMOVE_BG=.*|FEATURE_REMOVE_BG=false|' "$CONF_FILE"
    echo "Created from .env.example"
else
    # Tell about settings added in newer versions; the defaults apply until they are set
    # LC_ALL=C: sort and comm must agree on the order, or comm fails (and set -e stops the script)
    missing=$(LC_ALL=C comm -23 <(sed -n 's/^\([A-Z_][A-Z0-9_]*\)=.*/\1/p' "$ENV_EXAMPLE" | LC_ALL=C sort -u) \
                       <(sed -n 's/^\s*\(export \)\?\([A-Z_][A-Z0-9_]*\)=.*/\2/p' "$CONF_FILE" | LC_ALL=C sort -u) | tr '\n' ' ' || true)
    [[ -z $missing ]] || echo "New settings (defaults are used, see $ENV_EXAMPLE): $missing"
fi
if [[ -n $IMPORT_ENV ]]; then
    # Copy values from the given file; a key already in the settings is replaced in place.
    # Values are never printed, only key names.
    merged=$(mktemp)
    awk -v skip='^(.*_PATH|.*_DIR|FEATURE_IMAGINE|FEATURE_UPSCALE|POWER_OVERRIDE|POWER_SHUTDOWN_COMMAND|YTDLP_UPDATE_COMMAND)$' '
        function keyof(line) {
            sub(/^[ \t]*export[ \t]+/, "", line)
            return match(line, /^[A-Za-z_][A-Za-z0-9_]*=/) ? substr(line, 1, RLENGTH - 1) : ""
        }
        FNR == NR {
            sub(/\r$/, "")
            k = keyof($0)
            if (k != "" && k !~ skip) {
                if (!(k in val)) order[++n] = k
                line = $0; sub(/^[ \t]*export[ \t]+/, "", line); val[k] = line
            }
            next
        }
        {
            k = keyof($0)
            if (k in val) { if (!(k in done)) print val[k]; done[k] = 1; next }
            print
        }
        END {
            for (i = 1; i <= n; i++) if (!(order[i] in done)) print val[order[i]]
            for (i = 1; i <= n; i++) printf "%s ", order[i] > "/dev/stderr"
        }' "$IMPORT_ENV" "$CONF_FILE" 2> "$merged.keys" > "$merged"
    cat "$merged" > "$CONF_FILE"
    echo "Taken from $IMPORT_ENV: $(cat "$merged.keys")"
    rm -f "$merged" "$merged.keys"
fi
chown root:"$APP_USER" "$CONF_FILE"
chmod 640 "$CONF_FILE"

# --- laptop lid: keep working with the lid closed ---
if [[ $SET_LID -eq 1 ]]; then
    step "Laptop lid: do not sleep when it is closed"
    install -d /etc/systemd/logind.conf.d
    cat > /etc/systemd/logind.conf.d/50-linkup-lid.conf <<'EOF'
# Written by linkup install.sh: the server is a laptop and must keep running with the lid closed
[Login]
HandleLidSwitch=ignore
HandleLidSwitchExternalPower=ignore
HandleLidSwitchDocked=ignore
EOF
    echo "Applies after a reboot"
fi

# --- let the bot power the server off on low battery (POWER_SHUTDOWN_PERCENT) ---
step "Allowing $APP_USER to sleep (with a wake-up alarm) and power off the server"
install -d /etc/polkit-1/rules.d
cat > /etc/polkit-1/rules.d/50-linkup-poweroff.rules <<RULES
// Written by linkup install.sh: the bot shuts the laptop down cleanly before the battery dies
polkit.addRule(function(action, subject) {
    if ((action.id == "org.freedesktop.login1.power-off" ||
         action.id == "org.freedesktop.login1.power-off-multiple-sessions" ||
         action.id == "org.freedesktop.login1.power-off-ignore-inhibit") &&
        subject.user == "$APP_USER") {
        return polkit.Result.YES;
    }
});
// Without power the bot puts the laptop to sleep with an RTC alarm (linkup-sleep.service)
polkit.addRule(function(action, subject) {
    if (action.id == "org.freedesktop.systemd1.manage-units" &&
        action.lookup("unit") == "linkup-sleep.service" &&
        action.lookup("verb") == "start" &&
        subject.user == "$APP_USER") {
        return polkit.Result.YES;
    }
});
RULES
chmod 644 /etc/polkit-1/rules.d/50-linkup-poweroff.rules

# --- service ---
step "systemd service $SERVICE"
install -o root -g root -m 644 "$UNIT_FILE" "/etc/systemd/system/$SERVICE.service"
if [[ -f $SLEEP_UNIT_FILE ]] && command -v rtcwake >/dev/null && grep -qw mem /sys/power/state 2>/dev/null; then
    install -o root -g root -m 644 "$SLEEP_UNIT_FILE" /etc/systemd/system/linkup-sleep.service
    echo "Sleep with a wake-up alarm: on (linkup-sleep.service)"
else
    rm -f /etc/systemd/system/linkup-sleep.service
    grep -q '^POWER_SLEEP_COMMAND=' "$CONF_FILE" || echo 'POWER_SLEEP_COMMAND=' >> "$CONF_FILE"
    warn "This machine cannot sleep with an alarm (rtcwake / suspend to RAM): it will power off on low battery"
fi
systemctl daemon-reload
systemctl enable "$SERVICE" >/dev/null

token=$(sed -n 's/^\s*\(export \)\?BOT_TOKEN=//p' "$CONF_FILE" | tail -1 | tr -d '"'"'"' \r')
if [[ -z $token || $token == *replace-with-token* ]]; then
    systemctl stop "$SERVICE" 2>/dev/null || true
    cat <<EOF

$(printf '\033[1;33m')Almost done. Fill in the settings, then start the bot:$(printf '\033[0m')
  sudo nano $CONF_FILE        # BOT_TOKEN, BOT_USERNAME, ADMIN_IDS, ...
  sudo systemctl start $SERVICE
  sudo journalctl -u $SERVICE -f
EOF
    exit 0
fi

systemctl restart "$SERVICE"
sleep 5
if systemctl is-active --quiet "$SERVICE"; then
    step "Done: the bot is running"
else
    warn "The bot did not start. Last log lines:"
    journalctl -u "$SERVICE" -n 30 --no-pager || true
    exit 1
fi
cat <<EOF
  sudo systemctl status $SERVICE
  sudo journalctl -u $SERVICE -f
  Update later: build or download a new jar and run this script again.
EOF
