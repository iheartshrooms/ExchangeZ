# Getting started

This page takes you from installing ExchangeZ to being ready for your first trade.

## What you need

- **A computer** running Windows, macOS or Linux, which stays on while you trade.
- **A BitcoinZ node.** ExchangeZ keeps your BTCZ in the wallet of a BitcoinZ node (`bitcoinzd`) and uses it to check every trade on the blockchain. The installer will be able to set one up for you. If you already run a node, you can use that instead.
- **For atomic swaps only:** a Bitcoin or Litecoin node for the coin you swap. See [Atomic swaps](swaps.md).

## 1. Install ExchangeZ

Download ExchangeZ from the [Releases page](https://github.com/iheartshrooms/ExchangeZ/releases) on GitHub, then run the installer.

Only download ExchangeZ from that page. Copies from anywhere else could be changed to steal your coins.

## 2. Choose a password

Go to **Account → Account password** and set a password. ExchangeZ then asks for it each time it starts, and again before it sends coins out of your wallet. It also encrypts the app's own keys on your computer.

There is no "forgot password" button, so keep your password somewhere safe.

## 3. Connect your nodes

Go to **Settings → Network info**. Under **Your nodes** you see the BitcoinZ node and, if you set them up, the Bitcoin and Litecoin nodes, each with its status.

![Your nodes in Settings → Network info](images/nodes.png)

For each node, fill in its host, RPC port, user name and password, then click **Save**. ExchangeZ uses the new settings the next time it starts. The status bar at the bottom of the window shows whether each node is ready.

A new node first downloads the whole BitcoinZ blockchain, which can take hours. You can trade once the status bar says the node is synced.

## 4. Back up

Go to **Account → Backup**.

- **Back up your wallets** saves a copy of each node's wallet. Your coins live there. For the BitcoinZ wallet, your node needs an `exportdir` folder set in `bitcoinz.conf`; the app tells you what to add if it is missing.
- **Back up app data** saves ExchangeZ's own data, including the keys of trades that are still open.

Make a new backup after each trade, and keep backups somewhere other than your computer, like a USB stick.

## 5. Add BTCZ to your wallet

Go to **Wallet → BitcoinZ**. Send BTCZ to the address shown under **Your BitcoinZ deposit address**, from another wallet or an exchange.

![The BitcoinZ wallet](images/wallet.png)

- The address starts with **t**. You can also send coins from a shielded (**z**) address to it.
- Every address the wallet shows stays yours. After an address receives coins, the wallet shows a new one, for your privacy.
- Coins show as **Incoming** until they are confirmed on the blockchain, which takes a few minutes.

Sellers need the BTCZ they sell plus their trade bond and fee. Buyers need BTCZ for their trade bond and fee. See [Fees and trade bonds](fees.md).

## 6. Add a payment method

A payment method holds the details your trade partner needs to pay you, or that tell them how you will pay.

- **Money (fiat):** go to **Account → Payment methods: money (fiat)** and click **Add a payment method**. Read [Payment methods and privacy](payment-methods.md) first: your trade partner sees these details.
- **Crypto:** go to **Account → Payment methods: crypto**. For Bitcoin or Litecoin, the best choice is an [atomic swap](swaps.md), which needs no payment details at all.

You're ready. Next: [Buying BTCZ](buying.md) or [Selling BTCZ](selling.md).
