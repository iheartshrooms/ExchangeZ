# Atomic swaps

An **atomic swap** trades BTCZ for Bitcoin (BTC) or Litecoin (LTC) inside ExchangeZ. It is the safest way to trade BTCZ for other crypto, and the cheapest: the person who posts the offer pays no fee, and the person who takes it pays 0.2%.

## Why a swap is safer

In a normal crypto trade, only the BTCZ is locked in escrow, and the buyer sends their Bitcoin by hand. In an atomic swap, **both** coins are locked, each on its own blockchain, by the same secret:

1. The BTCZ buyer locks their BTC (or LTC) first.
2. Once that lock is confirmed, the BTCZ seller locks their BTCZ.
3. The buyer claims the BTCZ. Claiming reveals the secret on the BitcoinZ blockchain.
4. The seller's app reads the secret and claims the BTC.

Either both traders get the other coin, or both get their own coin back. Neither can run off with both. ExchangeZ does all four steps by itself: there is no payment to send and nothing to click until the trade is done.

The arbitrator never touches the coins being swapped. It only holds the two traders' **trade bonds**, as in any trade.

## What you need

- **A way to reach the other coin.** To swap BTCZ for BTC, ExchangeZ needs to reach Bitcoin; for LTC, Litecoin. Choose one of these under **Settings → Network info → Your nodes** (or with the buttons shown when you add a swap payment method), then restart ExchangeZ:
  - **Public servers (the quickest).** Nothing to install: swaps can start about a minute after restarting. ExchangeZ keeps a Bitcoin or Litecoin wallet of its own and reaches the coin through public Electrum servers, over Tor. It checks what the servers say against the block chain itself (proof of work, and a Merkle proof for each transaction), so a server can't make up a payment or a lock. It's a little less private than a node: the servers can see which addresses your wallet watches, though not who you are. **Write down the wallet's 12 seed words** (**Show seed words** in the same place): with them you can get your coins back in another wallet, such as Electrum or Sparrow, if this computer is lost. If you are or plan to be an arbitrator, keep a node for each coin you want to arbitrate swaps in; see [Arbitrators](arbitrators.md).
  - **Let ExchangeZ run a pruned node for you.** The most private, but the first sync takes hours (Bitcoin, from a snapshot) to days (see below).
  - **Your own node.** If you already run one, fill in its RPC user and password.

![Public servers chosen for Bitcoin](images/swap-public-servers.png)

  If you choose to let ExchangeZ run a node, it downloads the official Bitcoin Core (from bitcoincore.org) or Litecoin Core (from download.litecoin.org) once, checks it against a fingerprint built into the app, and runs it while ExchangeZ is open. The bottom of the window shows the download and the node catching up.
  - The first time, the node downloads the coin's whole block history: from several hours to a few days. It keeps only recent blocks, so it needs about 15 GB of disk space for Bitcoin and about 5 GB for Litecoin.
  - **Bitcoin starts faster from a snapshot**, if you have about 26 GB free: ExchangeZ downloads a 9.4 GB snapshot of Bitcoin's coins at block 935,000 while the node fetches block headers, and the node loads it. It's then usable once it has caught up from that block (usually a few hours), and checks the older history in the background over the next days. Bitcoin Core only accepts a snapshot whose fingerprint is built into it, so a wrong file can't slip in. With less room, it syncs from the start as before.
  - It starts once your BitcoinZ node is synced, so the two don't slow each other down; until then the bottom of the window says it is waiting for BitcoinZ.

  You can switch later, but not while you have open offers or swaps in that coin, since they rely on the wallet you use now. Each choice has its own wallet: coins left in the old one aren't shown after switching, and appear again if you switch back. When you switch between public servers and your own node, ExchangeZ offers to **move the coins to the new wallet** for you, in one payment with a small network fee. (When switching to a node ExchangeZ runs, which doesn't exist until it has downloaded the chain, move them yourself afterwards.) Your node's RPC settings stay saved while you use public servers.

- **Coins in that wallet**, if you are buying BTCZ (you pay with BTC or LTC). The Bitcoin and Litecoin tabs under **Wallet** show them, with a receive address and a send button.
- **ExchangeZ running** until the swap is done. Each step needs your app online. See [If an app goes offline](#if-an-app-goes-offline).

## Trading a swap

There's no payment method to set up: ExchangeZ creates **Atomic swap using BTC** and **Atomic swap using LTC** by itself for each coin that is set up (public servers or a node). Pick one when you create or take an offer under **Crypto**.

When you create or take a swap offer, choose which coin your **trade bond** is in:

- **BTCZ (recommended).** BitcoinZ network fees are tiny.
- **The swap's other coin.** Its network fees come out of your bond twice: once to lock it, once to get it back. On a small trade that can eat much of a BTC bond. The screen warns you when fees would take more than 10% of it, with a link to use BTCZ instead.
- **A bond in Bitcoin must be worth at least $10**, so it can always pay Bitcoin's network fee when it comes back. Since the bond is 15% of the trade, a swap with a Bitcoin bond must be at least **$67**. For a smaller swap, use BTCZ for your bond; the screen tells you if your amount is too small. Litecoin bonds have no extra minimum, since Litecoin's fees are tiny.

The screen lists every cost before you confirm: the trade fee, the trade bond, and the network fees to lock, claim, and put your bond in and get it back. It also shows how much of the swap's coin your wallet has available, and any that is still incoming.

## How long it takes

- The buyer's lock needs **2 Bitcoin** confirmations (about 20 minutes) or **6 Litecoin** confirmations (about 15 minutes).
- The seller's BTCZ lock needs **10 BitcoinZ** confirmations (about 25 minutes) before the buyer claims it.
- Then each side claims, and both trade bonds come back.

The trade screen shows each lock and claim, its transaction, and the network fee you paid.

## If an app goes offline

Each lock has a **deadline**. If the swap doesn't finish in time, each trader takes their own coins back:

- The seller's BTCZ lock can be taken back after **6 hours**.
- The buyer's BTC or LTC lock can be taken back after **24 hours**. The buyer locks first, and gets the much longer deadline so the seller always has time to claim the BTC or LTC after the buyer claims the BTCZ.

Your app does this by itself, as soon as it's running again after the deadline. A trader who walks away and doesn't lock or claim in time can lose their trade bond to the other trader through a [dispute](disputes.md).

Keep ExchangeZ running during a swap. In particular, a buyer must claim the BTCZ before the seller's 6-hour deadline. To keep both sides safe, the seller's app only locks BTCZ while the buyer's lock has at least 18 hours left, and the buyer's app only claims while its own lock has at least 6 hours left.

## Getting your coins out faster

In **Settings → Preferences → Atomic swap payouts**, you can give your own BTC, LTC or BTCZ address. Claimed coins, refunds and returned trade bonds then go straight there, so you don't pay a second network fee to move them out of the app.

You can also tell ExchangeZ to use a wallet that's already on your Bitcoin or Litecoin node (in the node settings), so coins you keep there need no transfer. That wallet must not be locked with a passphrase, because ExchangeZ signs swap steps by itself.
