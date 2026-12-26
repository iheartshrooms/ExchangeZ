# Running an ExchangeZ seed node

Seed nodes are the live network's phone book and notice board. A new or returning ExchangeZ app
asks a seed node which apps are online and what's on offer, then talks to those apps directly. Seed
nodes hold no coins and don't need the blockchain. The network needs at least **two**, running all the
time, ideally with two different hosting companies. If every seed node is down, traders already
connected keep trading, but nobody new can join.

A seed node is reached through Tor, so its server's address stays private and no ports need opening.

## 1. Rent a server

- **System:** Ubuntu 24.04 (Ubuntu 22.04 or Debian 13 work too). Arm servers should work too (the seed node comes with Tor for Arm Linux), but Intel or AMD ones are the tested choice.
- **Size:** 2 GB of memory, 1 CPU and 20 GB of disk are plenty. A 1 GB server works too: the script
  adds swap space so it can build, which then just takes longer.
- **Where:** any company that rents small Linux servers (often called a VPS). Use a different company
  for each seed node, so one company's outage can't take both down.
- When the company asks how you'll log in, choose a password or an SSH key. You'll need the server's
  **IP address** and that login.

## 2. Connect to it

On Windows, open **PowerShell** and type (with your server's IP address):

```
ssh root@203.0.113.10
```

Type `yes` the first time, then the password. (Some companies log you in as `ubuntu` instead of
`root`; then use `ssh ubuntu@…`, and the commands below work the same thanks to `sudo`.)

## 3. Install the seed node

Paste these two lines:

```
curl -fsSLO https://raw.githubusercontent.com/iheartshrooms/ExchangeZ/master/seednode/exchangez/install.sh
sudo bash install.sh
```

The script installs Java, downloads the latest ExchangeZ release from GitHub, builds the seed node from
it (10 to 30 minutes on a small server), sets it up to start by itself, turns on the firewall (only SSH
comes in), and starts it. At the end it prints the seed node's **address**, like:

```
abcdefghijklmnopqrstuvwxyz234567abcdefghijklmnopqrstuvwx.onion:2002
```

Send that address to whoever builds the app. It's safe to share: it's how apps find the seed node.

## 4. Back up its address

The address belongs to a key the seed node keeps. If the server is ever rebuilt without it, the seed
node gets a new address, and apps can't find it until a new app version lists that address. To keep a
copy, run this on the server:

```
sudo tar czf /root/seednode-key.tgz -C /var/lib/exchangez-seednode/btcz_mainnet/tor hiddenservice
```

Then, in a **new** PowerShell window on your computer (not the server), download it:

```
scp root@203.0.113.10:/root/seednode-key.tgz .
```

Keep the file private, like the network keys: anyone with it could pretend to be this seed node.
Then delete the copy on the server with `sudo rm /root/seednode-key.tgz`.

## Updating

After each ExchangeZ release, connect to the server and run the install script again:

```
curl -fsSLO https://raw.githubusercontent.com/iheartshrooms/ExchangeZ/master/seednode/exchangez/install.sh
sudo bash install.sh
```

It builds the new version and restarts the seed node, keeping its address. `sudo bash install.sh v0.2.0`
installs a given version.

## Checking on it

- Is it running? `sudo systemctl status exchangez-seednode` (look for **active (running)**).
- Its recent log: `sudo journalctl -u exchangez-seednode -n 50`
- Its address: `sudo cat /var/lib/exchangez-seednode/btcz_mainnet/tor/hiddenservice/hostname`
- Restart it: `sudo systemctl restart exchangez-seednode`

The seed node restarts itself once a day (as Haveno's do), and the server starts it again after a
reboot.

## Adding a seed node to the app

Apps find seed nodes from the list in `core/src/main/resources/btcz_mainnet.seednodes`, one per line,
with a name for whoever runs it (any name; it's shown publicly):

```
abcdefghijklmnopqrstuvwxyz234567abcdefghijklmnopqrstuvwx.onion:2002 (@operator)
```

A seed node added there reaches traders with the next app version. Once the list isn't empty, the app
stops saying the live network isn't running.
