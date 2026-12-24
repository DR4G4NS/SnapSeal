#!/usr/bin/env bash
# Optional bootstrap in an otherwise empty, user-owned MSYS2 workspace.
# Only adds build tools under ./tools, no pacman changes.
set -euo pipefail
case "$(uname -s)" in
    MSYS*|MINGW*) ;;
    *) echo "This helper requires MSYS2 x86_64" >&2; exit 2 ;;
esac
mkdir -p src tools
tool() {
    local archive="src/$1.pkg.tar.zst"
    if [[ ! -f "$archive" ]]; then
        curl -q --fail --show-error --location --proto '=https' --proto-redir '=https' \
            --retry 2 --output "$archive.download" "https://repo.msys2.org/msys/x86_64/$1.pkg.tar.zst"
        printf '%s  %s\n' "$2" "$archive.download" | sha256sum --check -
        mv "$archive.download" "$archive"
    fi
    printf '%s  %s\n' "$2" "$archive" | sha256sum --check -
    bsdtar -xf "$archive" -C tools usr/bin
}
tool make-4.4.1-2-x86_64     2408af61717dae87b00c855b132769a125c708907fc94a46bb16dae076113e5c
tool pkgconf-2.5.1-1-x86_64 38efd4928ac0cb06e9bd558baa533fc923c0592115bf9bd44970250f3ae2cb7e
tool diffutils-3.12-1-x86_64 7902c8ce3d4dd69a0f5e98dc9d5c83c17b23314ba486169db57ef6e2835ce3b6
