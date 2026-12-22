#!/usr/bin/env sh
# AXL AGL CLI installer for Linux and macOS.
# Local:  ./install.sh [path-to-axl-cli.zip]
# Remote: curl -fsSL https://raw.githubusercontent.com/iagr-hash/AXL/gh-pages/install-cli.sh | sh
set -eu

DEFAULT_URL="https://iagr-hash.github.io/AXL/dist/axl-cli.zip"
SCRIPT_DIR=$(CDPATH= cd -- "$(dirname -- "$0")" 2>/dev/null && pwd || pwd)
INSTALL_ROOT="${AXL_HOME:-$HOME/.local/share/axl}"
BIN_DIR="${AXL_BIN:-$HOME/.local/bin}"
LAUNCHER="$INSTALL_ROOT/axl/bin/axl"

TMP_DIR=""
ARCHIVE=""
if [ -n "${1:-}" ]; then
    ARCHIVE="$1"
elif [ -f "$SCRIPT_DIR/dist/axl-cli.zip" ]; then
    ARCHIVE="$SCRIPT_DIR/dist/axl-cli.zip"
fi

if [ -n "$ARCHIVE" ]; then
    if [ ! -f "$ARCHIVE" ]; then
        echo "AXL CLI archive not found: $ARCHIVE" >&2
        exit 1
    fi
else
    TMP_DIR=$(mktemp -d)
    trap 'rm -rf "$TMP_DIR"' EXIT
    ARCHIVE="$TMP_DIR/axl-cli.zip"
    URL="${AXL_CLI_URL:-$DEFAULT_URL}"
    echo "Downloading AXL CLI from $URL ..."
    if command -v curl >/dev/null 2>&1; then
        curl -fsSL --retry 3 --connect-timeout 30 "$URL" -o "$ARCHIVE"
    elif command -v wget >/dev/null 2>&1; then
        wget -q --tries=3 --timeout=30 "$URL" -O "$ARCHIVE"
    else
        echo "curl or wget is required to download the AXL CLI." >&2
        exit 1
    fi
fi

JAVA_BIN=""
if [ -n "${JAVA_HOME:-}" ] && [ -x "$JAVA_HOME/bin/java" ]; then
    JAVA_BIN="$JAVA_HOME/bin/java"
elif command -v java >/dev/null 2>&1; then
    JAVA_BIN=$(command -v java)
fi
if [ -z "$JAVA_BIN" ]; then
    echo "Java 17 or newer is required. Install a JDK, then run this script again." >&2
    echo "Debian/Ubuntu: sudo apt install openjdk-17-jre-headless" >&2
    echo "Fedora:        sudo dnf install java-17-openjdk-headless" >&2
    echo "Arch:          sudo pacman -S jre17-openjdk-headless" >&2
    echo "macOS:         brew install openjdk@17" >&2
    exit 1
fi
JAVA_MAJOR=$("$JAVA_BIN" -version 2>&1 | sed -n 's/.*version "\([0-9][0-9]*\).*/\1/p' | head -n 1)
if [ -z "$JAVA_MAJOR" ] || [ "$JAVA_MAJOR" -lt 17 ]; then
    echo "Java 17 or newer is required. Found: $("$JAVA_BIN" -version 2>&1 | head -n 1)" >&2
    echo "Install a JDK 17 or newer, then run this script again." >&2
    exit 1
fi

rm -rf "$INSTALL_ROOT"
mkdir -p "$INSTALL_ROOT" "$BIN_DIR"
if command -v unzip >/dev/null 2>&1; then
    unzip -q "$ARCHIVE" -d "$INSTALL_ROOT"
else
    (cd "$INSTALL_ROOT" && "$(dirname "$JAVA_BIN")/jar" xf "$ARCHIVE")
fi
if [ ! -f "$LAUNCHER" ]; then
    echo "The CLI launcher was not found in the archive: $LAUNCHER" >&2
    exit 1
fi
chmod +x "$LAUNCHER" "$INSTALL_ROOT/axl/bin/axl.bat" 2>/dev/null || true

JAVA_HOME_GUESS=$(dirname "$(dirname "$JAVA_BIN")")
cat > "$BIN_DIR/axl" <<EOF
#!/usr/bin/env sh
if [ -z "\$JAVA_HOME" ] && ! command -v java >/dev/null 2>&1; then
    JAVA_HOME="$JAVA_HOME_GUESS"
    export JAVA_HOME
fi
exec "$LAUNCHER" "\$@"
EOF
chmod +x "$BIN_DIR/axl"

case ":$PATH:" in
    *":$BIN_DIR:"*) ;;
    *)
        LINE="export PATH=\"$BIN_DIR:\$PATH\""
        for RC in "$HOME/.bashrc" "$HOME/.zshrc" "$HOME/.profile"; do
            if [ -f "$RC" ] && ! grep -F "$BIN_DIR" "$RC" >/dev/null 2>&1; then
                printf '\n# AXL CLI\n%s\n' "$LINE" >> "$RC"
            fi
        done
        echo "Added $BIN_DIR to PATH. Open a new terminal, or run: export PATH=\"$BIN_DIR:\$PATH\""
        ;;
esac

echo "AXL AGL installed. Open a new terminal, then run: axl"
echo "First run: axl auth <api-key>   (or set NVIDIA_API_KEY)"
