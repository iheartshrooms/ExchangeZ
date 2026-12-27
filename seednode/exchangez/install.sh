#!/usr/bin/env bash
# ExchangeZ seed node: install or update on a Debian or Ubuntu server.
#
#   curl -fsSLO https://raw.githubusercontent.com/iheartshrooms/ExchangeZ/master/seednode/exchangez/install.sh
#   sudo bash install.sh            # the latest ExchangeZ release
#   sudo bash install.sh v0.2.0     # a given release
#   sudo bash install.sh --build v0.2.0   # build it here from the source instead (or a branch, for testing)
#
# It also sets the server to update the seed node by itself: a timer runs a copy of this script
# (/opt/exchangez-seednode/install.sh --auto) a few times a day, which installs a newer release's
# ready-built seed node only if its signature checks out, and otherwise changes nothing.
#
# It downloads the release's ready-built seed node and checks its signature against the ExchangeZ release
# key, or builds the seed node from source if the release has none. Running it again updates the seed node
# to the newest (or given) release and keeps its .onion address. See docs/seed-nodes.md.
set -euo pipefail

REPO_URL="https://github.com/iheartshrooms/ExchangeZ"
# the ExchangeZ release key, as built into the app (desktop/src/main/resources/keys); kept in this script so
# checking a download needs nothing else from the network
RELEASE_KEY_FINGERPRINT=32028B3DF88C110983199CB2B092D7B505F49043
RELEASE_KEY=$(cat <<'KEY'
-----BEGIN PGP PUBLIC KEY BLOCK-----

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
utLw62A=
=tklQ
-----END PGP PUBLIC KEY BLOCK-----
KEY
)
API_LATEST="https://api.github.com/repos/iheartshrooms/ExchangeZ/releases"
NODE_PORT=2002
SERVICE=exchangez-seednode
SERVICE_USER=exchangez
INSTALL_DIR=/opt/exchangez-seednode
DATA_DIR=/var/lib/exchangez-seednode
ONION_FILE="$DATA_DIR/btcz_mainnet/tor/hiddenservice/hostname"

say() { printf '\n[ExchangeZ] %s\n' "$*"; }
fail() { printf '\n[ExchangeZ] ERROR: %s\n' "$*" >&2; exit 1; }

[ "$(id -u)" -eq 0 ] || fail "Run this as root: sudo bash install.sh"
. /etc/os-release 2>/dev/null || true
case "${ID:-}" in debian|ubuntu) ;; *) fail "This script is for Debian or Ubuntu (found: ${PRETTY_NAME:-unknown})." ;; esac
command -v systemctl > /dev/null || fail "This server has no systemd."

BUILD=false
AUTO=false
if [ "${1:-}" = "--build" ]; then
    BUILD=true
    shift
elif [ "${1:-}" = "--auto" ]; then
    # run by the update timer: only a newer release's signed, ready-built seed node, and nothing else
    AUTO=true
    shift
fi

if [ "$AUTO" = true ]; then
    for tool in java gpg curl; do
        command -v "$tool" > /dev/null || fail "$tool is missing; run the install script by hand once."
    done
else
    say "Installing what the seed node needs (Java 21)"
    export DEBIAN_FRONTEND=noninteractive
    apt-get update -q
    apt-get install -q -y openjdk-21-jre-headless curl ca-certificates gnupg ufw \
        || fail "Couldn't install Java 21. Use Ubuntu 24.04 (or 22.04), or Debian 13."
fi

# the seed node's memory: 512 MB on small servers, 1 GB from 3 GB of memory up (override with EXCHANGEZ_SEEDNODE_HEAP)
if [ "$(awk '/MemTotal/ {print $2}' /proc/meminfo)" -ge 3000000 ]; then HEAP=${EXCHANGEZ_SEEDNODE_HEAP:-1g}; else HEAP=${EXCHANGEZ_SEEDNODE_HEAP:-512m}; fi

id "$SERVICE_USER" > /dev/null 2>&1 || useradd --system --home-dir "$DATA_DIR" --shell /usr/sbin/nologin "$SERVICE_USER"
mkdir -p "$INSTALL_DIR" "$DATA_DIR"
chown "$SERVICE_USER:$SERVICE_USER" "$DATA_DIR"
chmod 700 "$DATA_DIR"

VERSION="${1:-}"
if [ -z "$VERSION" ]; then
    # the newest published release, pre-releases included (drafts aren't listed)
    releases=$(curl -fsSL --retry 5 --retry-delay 5 --retry-all-errors "$API_LATEST?per_page=1" || true)
    VERSION=$(awk -F'"' '/"tag_name"/ {print $4; exit}' <<< "$releases")
    [ -n "$VERSION" ] || fail "Couldn't find the latest ExchangeZ release. Give a version: sudo bash install.sh v0.2.0"
fi

if [ "$AUTO" = true ]; then
    installed=$(basename "$(readlink -f "$INSTALL_DIR/current" 2>/dev/null || echo none)")
    if [ "$installed" = "app-$VERSION" ]; then
        echo "[ExchangeZ] The seed node is up to date ($VERSION)."
        exit 0
    fi
    say "ExchangeZ $VERSION is out (this seed node runs ${installed#app-}); updating"
fi

# the ready-built seed node of a release, checked against the release key; returns 1 if the release has none
download_release() {
    local file="exchangez-$VERSION-seednode.tar.gz" dir="$INSTALL_DIR/download"
    rm -rf "$dir" && mkdir -p "$dir"
    curl -fsSL --retry 5 --retry-delay 5 --retry-all-errors -o "$dir/$file" "$REPO_URL/releases/download/$VERSION/$file" || return 1
    curl -fsSL --retry 5 --retry-delay 5 --retry-all-errors -o "$dir/$file.asc" "$REPO_URL/releases/download/$VERSION/$file.asc" \
        || fail "ExchangeZ $VERSION's seed node has no signature (.asc) yet, so it can't be checked. Try again once the release is signed."
    printf '%s\n' "$RELEASE_KEY" > "$dir/release-key.asc"
    export GNUPGHOME="$dir/gnupg"
    mkdir -m 700 "$GNUPGHOME"
    gpg --batch --quiet --import "$dir/release-key.asc"
    local keys
    keys=$(gpg --batch --with-colons --fingerprint)
    grep -q "^fpr:::::::::$RELEASE_KEY_FINGERPRINT:" <<< "$keys" \
        || fail "The release key file isn't the ExchangeZ release key."
    local status
    status=$(gpg --batch --status-fd 1 --verify "$dir/$file.asc" "$dir/$file" 2>/dev/null || true)
    # the release key's fingerprint, as the signing key or (when a subkey signed) as its primary key
    grep -q "^\[GNUPG:\] VALIDSIG .*$RELEASE_KEY_FINGERPRINT" <<< "$status" \
        || fail "The seed node's signature doesn't match the ExchangeZ release key. Nothing was installed."
    unset GNUPGHOME
    say "Signature checked: signed with the ExchangeZ release key ($(sha256sum "$dir/$file" | cut -d ' ' -f1))"
    tar xzf "$dir/$file" -C "$dir"
    BUILT="$dir/app"
}

build_from_source() {
    say "Building the seed node from source (10 to 30 minutes on a small server)"
    apt-get install -q -y openjdk-21-jdk-headless git || fail "Couldn't install the Java 21 development kit."
    # building needs about 3 GB of memory; small servers get a swap file for it
    local mem_kb swap_kb
    mem_kb=$(awk '/MemTotal/ {print $2}' /proc/meminfo)
    swap_kb=$(awk '/SwapTotal/ {print $2}' /proc/meminfo)
    if [ $((mem_kb + swap_kb)) -lt 3000000 ] && [ ! -f /swapfile-exchangez ]; then
        say "Adding a 2 GB swap file, since this server has little memory"
        fallocate -l 2G /swapfile-exchangez || dd if=/dev/zero of=/swapfile-exchangez bs=1M count=2048
        chmod 600 /swapfile-exchangez
        mkswap /swapfile-exchangez
        swapon /swapfile-exchangez
        grep -q swapfile-exchangez /etc/fstab || echo '/swapfile-exchangez none swap sw 0 0' >> /etc/fstab
    fi
    local src="$INSTALL_DIR/src"
    if [ -d "$src/.git" ]; then
        git -C "$src" fetch --quiet --tags --force origin
    else
        git clone --quiet "$REPO_URL" "$src"
    fi
    git -C "$src" -c advice.detachedHead=false checkout --quiet --force "$VERSION"
    git -C "$src" reset --quiet --hard "$( git -C "$src" rev-parse --verify "origin/$VERSION" 2>/dev/null || echo "$VERSION" )"
    chown -R "$SERVICE_USER:$SERVICE_USER" "$src"
    runuser -u "$SERVICE_USER" -- env HOME="$DATA_DIR" bash -c "cd '$src' && ./gradlew --no-daemon --max-workers=1 -q :seednode:installDist -x test < /dev/null"
    BUILT="$src/seednode/build/app"
}

if [ "$BUILD" = true ]; then
    build_from_source
else
    say "Getting ExchangeZ $VERSION's seed node"
    if ! download_release; then
        if [ "$AUTO" = true ]; then
            say "ExchangeZ $VERSION has no ready-built seed node; nothing changed (run the script by hand to build it)"
            exit 0
        fi
        say "ExchangeZ $VERSION has no ready-built seed node, so it's built here instead"
        build_from_source
    fi
fi
[ -x "$BUILT/bin/haveno-seednode" ] || fail "The seed node isn't there after getting it."

# each version in its own folder; 'current' points at the running one
rm -rf "$INSTALL_DIR/app-$VERSION"
cp -a "$BUILT" "$INSTALL_DIR/app-$VERSION"
rm -rf "$INSTALL_DIR/download"
ln -sfn "$INSTALL_DIR/app-$VERSION" "$INSTALL_DIR/current"

say "Setting up the $SERVICE service"
cat > "/etc/systemd/system/$SERVICE.service" <<UNIT
[Unit]
Description=ExchangeZ seed node (BitcoinZ mainnet)
After=network-online.target
Wants=network-online.target

[Service]
User=$SERVICE_USER
Group=$SERVICE_USER
# the start script asks for a 4 GB heap (as the desktop app does); these come later, so they win
Environment="JAVA_OPTS=-Xms128m -Xmx$HEAP"
ExecStart=$INSTALL_DIR/current/bin/haveno-seednode \\
  --baseCurrencyNetwork=BTCZ_MAINNET \\
  --useLocalhostForP2P=false \\
  --useDevPrivilegeKeys=false \\
  --btczRunNode=false \\
  --nodePort=$NODE_PORT \\
  --appDataDir=$DATA_DIR \\
  --hiddenServiceParams="PoWDefensesEnabled=1,PoWQueueRate=50,PoWQueueBurst=250"
Restart=always
RestartSec=10
TimeoutStopSec=60

# the seed node only needs its own folder
NoNewPrivileges=true
PrivateTmp=true
PrivateDevices=true
ProtectSystem=strict
ProtectHome=true
ReadWritePaths=$DATA_DIR
ProtectControlGroups=true
ProtectKernelTunables=true
ProtectKernelModules=true
RestrictSUIDSGID=true

[Install]
WantedBy=multi-user.target
UNIT
systemctl daemon-reload
systemctl enable --quiet "$SERVICE"
systemctl restart "$SERVICE"

if [ "$AUTO" = true ]; then
    find "$INSTALL_DIR" -maxdepth 1 -name 'app-*' -printf '%T@ %p\n' | sort -rn | tail -n +3 | cut -d ' ' -f2- | xargs -r rm -rf
    say "Updated to ExchangeZ $VERSION and restarted."
    exit 0
fi

say "Setting the seed node to update itself"
# the timer runs this copy, not one fetched each time, so only a script installed by hand runs as root
install -m 755 "$(readlink -f "$0")" "$INSTALL_DIR/install.sh"
cat > "/etc/systemd/system/$SERVICE-update.service" <<UNIT
[Unit]
Description=Update the ExchangeZ seed node to a newer signed release
After=network-online.target
Wants=network-online.target

[Service]
Type=oneshot
ExecStart=/bin/bash $INSTALL_DIR/install.sh --auto
UNIT
cat > "/etc/systemd/system/$SERVICE-update.timer" <<UNIT
[Unit]
Description=Check for a newer ExchangeZ release for the seed node, a few times a day

[Timer]
OnBootSec=15min
OnUnitActiveSec=6h
RandomizedDelaySec=30min
Persistent=true

[Install]
WantedBy=timers.target
UNIT
systemctl daemon-reload
systemctl enable --now --quiet "$SERVICE-update.timer"

say "Firewall: only SSH comes in (the seed node is reached through Tor, which connects outward)"
ufw allow OpenSSH > /dev/null
ufw --force enable > /dev/null

# the old versions' folders, except the running one and the one before it
find "$INSTALL_DIR" -maxdepth 1 -name 'app-*' -printf '%T@ %p\n' | sort -rn | tail -n +3 | cut -d ' ' -f2- | xargs -r rm -rf

say "Waiting for the seed node's .onion address (up to 5 minutes)"
for _ in $(seq 1 60); do
    [ -s "$ONION_FILE" ] && break
    sleep 5
done
if [ -s "$ONION_FILE" ]; then
    ADDRESS="$(cat "$ONION_FILE"):$NODE_PORT"
    say "Done. ExchangeZ $VERSION seed node is running."
    echo
    echo "    Its address (send this to whoever builds the app):"
    echo
    echo "    $ADDRESS"
    echo
    echo "    Back up this folder so the address survives a rebuilt server:"
    echo "    $DATA_DIR/btcz_mainnet/tor/hiddenservice"
else
    say "The seed node started, but its address isn't ready yet. Check again in a few minutes with:"
    echo "    sudo cat $ONION_FILE"
    echo "and its log with:  sudo journalctl -u $SERVICE -n 50"
fi
