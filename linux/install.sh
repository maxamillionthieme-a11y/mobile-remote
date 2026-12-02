#!/usr/bin/env bash
# Mobile Remote, one-line install for the Linux side:
#   curl -fsSL https://maxt-apps.vercel.app/mobile-remote/install.sh | bash
# Puts the `mobileremote` command in ~/.local/bin, then runs `mobileremote setup`.
# Run it again any time to update.
set -euo pipefail

URL="${MOBILEREMOTE_URL:-https://maxt-apps.vercel.app/mobile-remote/mobileremote}"
BIN="$HOME/.local/bin/mobileremote"

tmp=$(mktemp)
trap 'rm -f "$tmp"' EXIT
echo "Downloading Mobile Remote…"
curl -fsSL "$URL" -o "$tmp"
head -1 "$tmp" | grep -q '^#!/usr/bin/env bash' || { echo "That download didn't look right; try again later." >&2; exit 1; }

mkdir -p "$(dirname "$BIN")"
# Replace (not overwrite in place) so a running copy isn't disturbed.
[ -L "$BIN" ] && rm -f "$BIN"
install -m 755 "$tmp" "$BIN"
echo "Installed $("$BIN" version) to $BIN"

case ":$PATH:" in *":$HOME/.local/bin:"*) ;; *) echo "Note: add ~/.local/bin to your PATH to run 'mobileremote' by name." ;; esac

# Read answers from the keyboard, not from this piped script.
if [ -r /dev/tty ]; then exec "$BIN" setup </dev/tty; else exec "$BIN" setup; fi
