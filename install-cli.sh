#!/usr/bin/env bash
set -euo pipefail

project_dir="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
archive="$project_dir/dist/axl-cli.zip"
data_dir="${XDG_DATA_HOME:-$HOME/.local/share}/axl"
bin_dir="$HOME/.local/bin"
launcher="$data_dir/axl/bin/axl"

if [[ ! -f "$archive" ]]; then
    echo "AXL CLI archive not found: $archive" >&2
    exit 1
fi

if ! command -v java >/dev/null 2>&1; then
    echo "Java 17 or newer is required. Install a JDK, then rerun this script." >&2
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

echo "AXL CLI installed. Open a new terminal, then run: axl"
