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

javac_version() {
    "$1" -version 2>&1 | sed -n 's/.*version "\([0-9][0-9]*\).*/\1/p' | head -n 1
}
JAVA_BIN=""
if [ -n "${JAVA_HOME:-}" ] && [ -x "$JAVA_HOME/bin/java" ]; then
    JAVA_BIN="$JAVA_HOME/bin/java"
elif command -v java >/dev/null 2>&1; then
    JAVA_BIN=$(command -v java)
fi
if [ -n "$JAVA_BIN" ]; then
    JAVA_MAJOR=$(javac_version "$JAVA_BIN")
    if [ -n "$JAVA_MAJOR" ] && [ "$JAVA_MAJOR" -ge 17 ]; then
        :
    else
        echo "Found Java $JAVA_MAJOR at $JAVA_BIN. Java 17 or newer is required." >&2
        JAVA_BIN=""
    fi
fi

# No usable Java: download a private Temurin 17 JRE into the user's home.
JRE_DIR="${AXL_JRE_HOME:-$HOME/.local/share/axl-jre}"
if [ -z "$JAVA_BIN" ] && [ -x "$JRE_DIR/bin/java" ]; then
    JAVA_BIN="$JRE_DIR/bin/java"
fi
if [ -z "$JAVA_BIN" ]; then
    OS_NAME=$(uname -s 2>/dev/null || echo unknown)
    ARCH_NAME=$(uname -m 2>/dev/null || echo unknown)
    case "$ARCH_NAME" in
        x86_64|amd64) JRE_ARCH="x64" ;;
        aarch64|arm64) JRE_ARCH="aarch64" ;;
        *) JRE_ARCH="" ;;
    esac
    if [ "$OS_NAME" != "Linux" ] || [ -z "$JRE_ARCH" ]; then
        echo "Java 17 or newer is required, and no automatic download is available for $OS_NAME/$ARCH_NAME." >&2
        echo "Install Java 17 or newer, then run this script again." >&2
        echo "macOS: brew install openjdk@17" >&2
        exit 1
    fi
    JRE_URL="${AXL_JRE_URL:-https://github.com/adoptium/temurin17-binaries/releases/download/jdk-17.0.13%2B11/OpenJDK17U-jre_${JRE_ARCH}_linux_hotspot_17.0.13_11.tar.gz}"
    echo "Java 17 not found. Downloading a private Java runtime from $JRE_URL ..."
    JRE_TMP=$(mktemp -d)
    if command -v curl >/dev/null 2>&1; then
        curl -fsSL --retry 3 --connect-timeout 30 "$JRE_URL" -o "$JRE_TMP/jre.tar.gz"
    elif command -v wget >/dev/null 2>&1; then
        wget -q --tries=3 --timeout=30 "$JRE_URL" -O "$JRE_TMP/jre.tar.gz"
    else
        echo "curl or wget is required to download Java." >&2
        exit 1
    fi
    rm -rf "$JRE_DIR"
    mkdir -p "$JRE_DIR"
    if ! tar -xzf "$JRE_TMP/jre.tar.gz" -C "$JRE_DIR" --strip-components=1; then
        echo "Could not unpack the Java runtime." >&2
        rm -rf "$JRE_TMP"
        exit 1
    fi
    rm -rf "$JRE_TMP"
    JAVA_BIN="$JRE_DIR/bin/java"
    if [ ! -x "$JAVA_BIN" ]; then
        echo "The Java runtime was not installed correctly: $JAVA_BIN" >&2
        exit 1
    fi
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
