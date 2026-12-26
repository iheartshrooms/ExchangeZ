#!/usr/bin/env bash
# ExchangeZ seed node: install or update on a Debian or Ubuntu server.
#
#   curl -fsSLO https://raw.githubusercontent.com/iheartshrooms/ExchangeZ/master/seednode/exchangez/install.sh
#   sudo bash install.sh            # the latest ExchangeZ release
#   sudo bash install.sh v0.2.0     # a given release tag (or a branch name, for testing)
#
# Running it again updates the seed node to the newest (or given) release and keeps its .onion address.
# See docs/seed-nodes.md.
set -euo pipefail

REPO_URL="https://github.com/iheartshrooms/ExchangeZ"
API_LATEST="https://api.github.com/repos/iheartshrooms/ExchangeZ/releases"
NODE_PORT=2002
SERVICE=exchangez-seednode
SERVICE_USER=exchangez
INSTALL_DIR=/opt/exchangez-seednode
DATA_DIR=/var/lib/exchangez-seednode
HEAP=${EXCHANGEZ_SEEDNODE_HEAP:-1g}
ONION_FILE="$DATA_DIR/btcz_mainnet/tor/hiddenservice/hostname"

say() { printf '\n[ExchangeZ] %s\n' "$*"; }
fail() { printf '\n[ExchangeZ] ERROR: %s\n' "$*" >&2; exit 1; }

[ "$(id -u)" -eq 0 ] || fail "Run this as root: sudo bash install.sh"
. /etc/os-release 2>/dev/null || true
case "${ID:-}" in debian|ubuntu) ;; *) fail "This script is for Debian or Ubuntu (found: ${PRETTY_NAME:-unknown})." ;; esac
command -v systemctl > /dev/null || fail "This server has no systemd."

say "Installing what the seed node needs (Java 21, git)"
export DEBIAN_FRONTEND=noninteractive
apt-get update -q
apt-get install -q -y openjdk-21-jdk-headless git curl ca-certificates ufw \
    || fail "Couldn't install Java 21. Use Ubuntu 24.04 (or 22.04), or Debian 13."

# building needs about 3 GB of memory; small servers get a swap file for it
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

id "$SERVICE_USER" > /dev/null 2>&1 || useradd --system --home-dir "$DATA_DIR" --shell /usr/sbin/nologin "$SERVICE_USER"
mkdir -p "$INSTALL_DIR" "$DATA_DIR"
chown "$SERVICE_USER:$SERVICE_USER" "$DATA_DIR"
chmod 700 "$DATA_DIR"

VERSION="${1:-}"
if [ -z "$VERSION" ]; then
    # the newest published release, pre-releases included (drafts aren't listed)
    releases=$(curl -fsSL "$API_LATEST?per_page=1" || true)
    VERSION=$(awk -F'"' '/"tag_name"/ {print $4; exit}' <<< "$releases")
    [ -n "$VERSION" ] || fail "Couldn't find the latest ExchangeZ release. Give a version: sudo bash install.sh v0.2.0"
fi

say "Getting ExchangeZ $VERSION"
SRC="$INSTALL_DIR/src"
if [ -d "$SRC/.git" ]; then
    git -C "$SRC" fetch --quiet --tags --force origin
else
    git clone --quiet "$REPO_URL" "$SRC"
fi
git -C "$SRC" -c advice.detachedHead=false checkout --quiet --force "$VERSION"
git -C "$SRC" reset --quiet --hard "$( git -C "$SRC" rev-parse --verify "origin/$VERSION" 2>/dev/null || echo "$VERSION" )"
chown -R "$SERVICE_USER:$SERVICE_USER" "$SRC"

say "Building the seed node (10 to 30 minutes on a small server)"
runuser -u "$SERVICE_USER" -- env HOME="$DATA_DIR" bash -c "cd '$SRC' && ./gradlew --no-daemon --max-workers=1 -q :seednode:installDist -x test < /dev/null"
BUILT="$SRC/seednode/build/app"
[ -x "$BUILT/bin/haveno-seednode" ] || fail "The build didn't make the seed node."

# each version in its own folder; 'current' points at the running one
rm -rf "$INSTALL_DIR/app-$VERSION"
cp -a "$BUILT" "$INSTALL_DIR/app-$VERSION"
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
Environment=JAVA_OPTS=-Xmx$HEAP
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
