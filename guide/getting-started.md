# Getting started

This page takes you from installing ExchangeZ to being ready for your first trade.

Want to look around first, with pretend coins? ExchangeZ comes with **ExchangeZ Practice**. See [Practice mode](practice.md).

## What you need

- **A computer** running Windows, macOS or Linux, which stays on while you trade.
- **A BitcoinZ node.** ExchangeZ keeps your BTCZ in the wallet of a BitcoinZ node (`bitcoinzd`) and uses it to check every trade on the blockchain. ExchangeZ comes with one and runs it for you, so there is nothing to set up. If you already run a node, you can use that instead.
- **Disk space** for the BitcoinZ blockchain, unless you turn on **Save disk space** (see step 3).
- **For atomic swaps only:** a way to reach the coin you swap: public servers (nothing to install) or a Bitcoin or Litecoin node. See [Atomic swaps](swaps.md).

## 1. Install ExchangeZ

Download ExchangeZ from the [Releases page](https://github.com/iheartshrooms/ExchangeZ/releases) on GitHub. Only download it from that page: copies from anywhere else could be changed to steal your coins.

Pick the file for your computer:

| Computer | File |
| --- | --- |
| Windows | `exchangez-v…-windows-x86_64-installer.exe` |
| Mac with Apple Silicon (M1 or newer) | `exchangez-v…-macos-aarch64-installer.dmg` |
| Mac with an Intel processor | `exchangez-v…-macos-x86_64-installer.dmg` |
| Linux: Ubuntu, Debian, Mint | `exchangez-v…-linux-x86_64-installer.deb` |
| Linux: Fedora, openSUSE | `exchangez-v…-linux-x86_64-installer.rpm` |
| Linux: any other, or without installing | `exchangez-v…-linux-x86_64.AppImage` |

Not sure which Mac you have? Click the Apple menu → **About This Mac**: it says **Chip: Apple M…** or **Processor: … Intel**. For a Linux computer with an ARM processor, such as a Raspberry Pi, choose the `aarch64` files when a release has them.

**Windows:** run the installer. Windows may warn that the publisher is unknown; click **More info**, then **Run anyway**.

**Mac:** open the `.dmg` and drag **ExchangeZ** into **Applications**. ExchangeZ isn't yet signed by Apple, so the first time you open it, macOS says it can't check the app. Click **Done** (or **OK**), then open **System Settings → Privacy & Security**, scroll down to the message about ExchangeZ and click **Open Anyway**. You only do this once.

**Linux, `.deb`:** in a terminal, in the folder you downloaded it to: `sudo apt install ./exchangez-v…-linux-x86_64-installer.deb` (with the file's full name). ExchangeZ and ExchangeZ Practice then appear in your applications menu.

**Linux, `.rpm`:** `sudo dnf install ./exchangez-v…-linux-x86_64-installer.rpm`

**Linux, AppImage:** make the file runnable (right-click it → **Properties → Permissions → Allow executing file as program**, or `chmod +x` in a terminal) and double-click it. It runs without installing.

### Check your download (optional, recommended)

Every installer on the Releases page has a signature file beside it, with the same name plus `.asc`. It proves the installer was made with the ExchangeZ release key and hasn't been changed since. Checking it takes a few minutes:

1. Download the installer's `.asc` file and the [ExchangeZ release key](https://github.com/iheartshrooms/ExchangeZ/raw/master/desktop/src/main/resources/keys/32028B3DF88C110983199CB2B092D7B505F49043.asc).
2. **Windows:** install [Gpg4win](https://www.gpg4win.org/), open **Kleopatra**, choose **Import** and pick the key file. Then choose **Decrypt/Verify** and pick the installer's `.asc` file, with the installer in the same folder. **Mac or Linux:** with GnuPG installed, run `gpg --import` with the key file, then `gpg --verify` with the `.asc` file and then the installer.
3. The check must say the signature is **good** (or **valid**) and made by the key with fingerprint `32028B3D F88C1109 83199CB2 B092D7B5 05F49043`. If it says anything else, don't install it, and tell the community.

A warning that the key isn't "certified" or "trusted" is normal: it only means you haven't told your own GnuPG to vouch for the key.

## 2. Choose a password

Go to **Account → Account password** and set a password. ExchangeZ then asks for it each time it starts, and again before it sends coins out of your wallet. It also encrypts the app's own keys on your computer.

There is no "forgot password" button, so keep your password somewhere safe.

## 3. Let your BitcoinZ node sync

When ExchangeZ starts, it starts its BitcoinZ node, and stops it when you close the app. You can follow it in the status bar at the bottom of the window:

- The first time, the node downloads about 770 MB of files BitcoinZ needs to work (the same files every Zcash-family wallet uses). ExchangeZ checks each file's fingerprint before using it.
- Then it downloads a copy of the BitcoinZ blockchain made by the BitcoinZ community (about 6.5 GB), which is much faster than getting it block by block from other nodes. ExchangeZ checks each piece's fingerprint, and the node checks every block in it as it reads it, so a bad copy can't slip anything past it. If you close ExchangeZ during the download, it carries on from where it stopped next time.
- The node then reads the copy, checks every block and adds it to its chain, and syncs the newest blocks from other nodes. This still takes a few hours, and the status bar shows roughly how long is left. You can trade once it says **synced**.
- If you come back after a long break (more than about five weeks), and the community copy has blocks you're missing, ExchangeZ downloads just the part of the copy after where your node stopped, instead of making it fetch every missed block from other nodes. As with the first copy, every block is checked.
- Each coin's logo in the status bar has a coloured ring: **green** when its node is synced, **yellow** while it starts or syncs, and **red** when it isn't running or can't be reached.
- You need about 15 GB free for the first start, even with **Save disk space** on: the copy and the node's own blocks are both on disk for a while, and the node keeps the whole blockchain until this first sync is done. **Save disk space** then deletes the old blocks the next time you start ExchangeZ. With less room, the node skips the copy and syncs from other nodes instead.

Go to **Settings → Network info** to see your nodes. Under **Your nodes** you see the BitcoinZ node and, if you set them up, the Bitcoin and Litecoin nodes, each with its status.

![Your nodes in Settings → Network info](images/nodes.png)

- **Save disk space** keeps only about 2 GB of recent blocks instead of the whole blockchain. Your wallet works the same. Turning it off later means downloading the whole blockchain again.
- **To use a node you run yourself,** fill in its host, RPC port, user name and password, then click **Save**. ExchangeZ uses it instead of its own node from the next start. Do the same for a Bitcoin or Litecoin node you want to use for atomic swaps, or choose public servers for them instead.

Saved settings are used the next time ExchangeZ starts.

## 4. Back up

Go to **Account → Backup**.

- **Back up your wallets** saves a copy of each node's wallet. Your coins live there. If ExchangeZ runs your BitcoinZ node, this just works. If you run your own node, it needs an `exportdir` folder set in `bitcoinz.conf`; the app tells you what to add if it is missing.
- **Back up app data** saves ExchangeZ's own data, including the keys of trades that are still open.

Make a new backup after each trade, and keep backups somewhere other than your computer, like a USB stick.

## 5. Add BTCZ to your wallet

Go to **Wallet → BitcoinZ**. Send BTCZ to the address shown under **Your BitcoinZ deposit address**, from another wallet or an exchange.

![The BitcoinZ wallet](images/wallet.png)

- The address starts with **t**. You can also send coins from a shielded (**z**) address to it.
- Every address the wallet shows stays yours. After an address receives coins, the wallet shows a new one, for your privacy.
- Coins show as **Incoming** until they are confirmed on the blockchain, which takes a few minutes.
- Click a transaction ID to open it on a block explorer, or right-click it to copy it.
- The top right of the window shows the price and your balance for one coin. Use the coin menu there to switch between BTCZ, BTC and LTC, and click a balance to open that wallet.

Sellers need the BTCZ they sell plus their trade bond and fee. Buyers need BTCZ for their trade bond and fee. See [Fees and trade bonds](fees.md).

## 6. Add a payment method

A payment method holds the details your trade partner needs to pay you, or that tell them how you will pay.

- **Money (fiat):** go to **Account → Payment methods: money (fiat)** and click **Add a payment method**. Read [Payment methods and privacy](payment-methods.md) first: your trade partner sees these details.
- **Crypto:** go to **Account → Payment methods: crypto**. For Bitcoin or Litecoin, the best choice is an [atomic swap](swaps.md), which needs no payment details at all.

You're ready. Next: [Buying BTCZ](buying.md) or [Selling BTCZ](selling.md).

## Keep ExchangeZ running (optional)

Trades move along only while ExchangeZ is open, so you hear about them only then too. Two switches under **Settings → Preferences** help:

- **Start when I log in to this computer:** ExchangeZ starts by itself, minimized, each time you log in. If your account has a password, click ExchangeZ in the taskbar to unlock it.
- **Keep running in the tray:** closing the window leaves ExchangeZ running, with its icon in the system tray. On Windows that's by the clock; you may need the **^** arrow to see it. Click the icon to open the window again, or right-click it and choose **Quit**.

With both on, ExchangeZ waits in the tray from the moment you log in.

![The start-at-login and tray switches](images/tray-settings.png)

## Updates

Once a day, ExchangeZ asks GitHub, through Tor, whether a newer version is out. ExchangeZ Practice asks too, unless ExchangeZ itself is open. If there is a newer version, a message shows what's new, with **Download** and **Later**.

- **Download** fetches the installer through Tor, then checks its signature against the ExchangeZ release key built into the app. If the check passes, choose **Close and install**: ExchangeZ closes and the installer starts. Your wallet, trades and settings stay as they are.
- ExchangeZ and ExchangeZ Practice are one installation, so one update covers both. If the other one is open, it closes by itself before the installer starts (this can take up to a minute).
- If the signature can't be checked, the download is deleted and nothing is installed.
- **Later** asks again the next day.
- To look straight away instead of waiting for the daily check, click **Check for updates now** under **Settings → Preferences**. It also works in practice mode, and it says so if you already have the latest version.
- To stop the daily check, switch off **Check for ExchangeZ updates** under **Settings → Preferences**. New versions are always listed on the [releases page](https://github.com/iheartshrooms/ExchangeZ/releases).

The app installs updates by itself on Windows for now. On a Mac or Linux, **Download** opens the releases page: download the new version there and install it the same way as the first time. Your wallet, trades and settings stay as they are.

![A new version is available](images/update-available.png)
