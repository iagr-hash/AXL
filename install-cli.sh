#!/usr/bin/env bash
# AXL CLI installer.
#   Local:  ./install-cli.sh          (needs dist/axl-cli.zip next to this script)
#   Remote: curl -sSL <install-script-url> | bash   (downloads the CLI zip)
set -euo pipefail

# Resolve the CLI archive URL. Defaults to the GitHub raw file on this branch.
ARCHIVE_URL="${AXL_CLI_URL:-https://raw.githubusercontent.com/iagr-hash/AXL/kilo/polar-sequoia-vpi/dist/axl-cli.zip}"

data_dir="${XDG_DATA_HOME:-$HOME/.local/share}/axl"
bin_dir="$HOME/.local/bin"
launcher="$data_dir/axl/bin/axl"

# ---------- Obtain the archive ----------
archive=""
if [[ -f "dist/axl-cli.zip" ]]; then
    archive="$(pwd)/dist/axl-cli.zip"
elif [[ -f "${BASH_SOURCE[0]}" && -f "$(dirname "${BASH_SOURCE[0]}")/dist/axl-cli.zip" ]]; then
    archive="$(dirname "${BASH_SOURCE[0]}")/dist/axl-cli.zip"
fi

if [[ -z "$archive" ]]; then
    tmp_dir="$(mktemp -d)"
    trap 'rm -rf "$tmp_dir"' EXIT
    archive="$tmp_dir/axl-cli.zip"
    echo "Downloading AXL CLI from $ARCHIVE_URL ..."
    if ! command -v curl >/dev/null 2>&1 && ! command -v wget >/dev/null 2>&1; then
        echo "curl or wget is required to download the AXL CLI." >&2
        exit 1
    fi
    if command -v curl >/dev/null 2>&1; then
        curl -fSL --retry 3 --connect-timeout 30 "$ARCHIVE_URL" -o "$archive"
    else
        wget -q --tries=3 --timeout=30 "$ARCHIVE_URL" -O "$archive"
    fi
fi

# ---------- Java check ----------
if ! command -v java >/dev/null 2>&1; then
    echo "Java 17 or newer is required. Install a JDK, then rerun this script." >&2
    echo "  Debian/Ubuntu: sudo apt install openjdk-17-jre-headless" >&2
    echo "  Fedora:        sudo dnf install java-17-openjdk" >&2
    echo "  Arch:          sudo pacman -S jre17-openjdk-headless" >&2
    exit 1
fi

java_version="$(java -version 2>&1 | awk -F '"' '/version/ { print $2; exit }')"
java_major="${java_version%%.*}"
if [[ "$java_major" == "1" ]]; then
    java_major="$(printf '%s' "$java_version" | cut -d. -f2)"
fi
if [[ ! "$java_major" =~ ^[0-9]+$ || "$java_major" -lt 17 ]]; then
    echo "Java 17 or newer is required; found ${java_version:-unknown}." >&2
    exit 1
fi

# ---------- Install ----------
mkdir -p "$data_dir" "$bin_dir"
unzip -oq "$archive" -d "$data_dir"

if [[ ! -x "$launcher" ]]; then
    echo "The CLI launcher was not found in the archive: $launcher" >&2
    exit 1
fi

if [[ -e "$bin_dir/axl" && ! -L "$bin_dir/axl" ]]; then
    echo "Refusing to replace an existing non-symlink: $bin_dir/axl" >&2
    exit 1
fi
if [[ -L "$bin_dir/axl" ]]; then
    current_target="$(readlink "$bin_dir/axl")"
    case "$current_target" in
        "$data_dir"/*) ;;
        *)
            echo "Refusing to replace an unrelated axl command at $bin_dir/axl" >&2
            exit 1
            ;;
    esac
fi
ln -sfn "$launcher" "$bin_dir/axl"

# ---------- PATH ----------
path_block='# Added by the AXL CLI installer
case ":$PATH:" in
    *":$HOME/.local/bin:"*) ;;
    *) export PATH="$HOME/.local/bin:$PATH" ;;
esac'
for profile in "$HOME/.profile" "$HOME/.bash_profile" "$HOME/.bashrc" "$HOME/.zprofile" "$HOME/.zshrc"; do
    case "$profile" in
        "$HOME/.profile"|"$HOME/.bashrc"|"$HOME/.zshrc") touch "$profile" ;;
        *) [[ -f "$profile" ]] || continue ;;
    esac
    if ! grep -Fq '# Added by the AXL CLI installer' "$profile"; then
        printf '\n%s\n' "$path_block" >> "$profile"
    fi
done

echo "AXL CLI installed."
echo "Open a new terminal (or run: export PATH=\"\$HOME/.local/bin:\$PATH\"), then:"
echo "  axl auth nvapi-your-key"
echo "  axl"
