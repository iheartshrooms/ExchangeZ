# ExchangeZ plan

This is the list of planned work for ExchangeZ, in the order we expect to do it. It is written for contributors and the BitcoinZ community. Discuss changes in the BitcoinZ Telegram or Discord, or open an issue or pull request.

Finished work is not listed here: each step is described in its pull request, and the full record of how ExchangeZ was ported from Haveno (every finished step, the decisions made, and notes on fees, prices, proof of funds and the BitcoinZ node) is in [PORTING.md as of version 0.2.1](https://github.com/iheartshrooms/ExchangeZ/blob/v0.2.1/PORTING.md). Older pull requests, code comments and documents that mention a "step" number refer to that version.

## Where things stand

ExchangeZ 0.2 runs on the live BitcoinZ network: trading BTCZ for money (2-of-3 escrow with an arbitrator), atomic swaps with Bitcoin and Litecoin, the BitcoinZ node run by the app (with the community chain copy for a fast first sync), practice mode, trade alerts, updates inside the app, and installers for Windows, macOS and Linux. 0.2.2 added a faster and safer first sync (one node syncing at a time, the computer kept awake, progress with time left, more frequent saves), offers with several payment methods, automatic confirmation of BTC and LTC payments, and clearer wallet and trade screens. The [README](README.md) has the current status.

## Now, alongside the next release: live-network shakedown

Testing, no new features: the checks that only the live network can do, before more people trade.
- The first complete real trades between testers, with a registered arbitrator, including a dispute.
- A whole trade on a pruned BitcoinZ node (Save disk space on), where old blocks are really deleted.
- The Mac installers on real Macs (Apple Silicon and Intel).
- Trade alerts seen live for the two steps not yet seen outside practice mode: payment sent (the seller's side) and half the trade period used.
- The price server against the live CoinGecko and CoinMarketCap sites (tested so far with simulated answers and under Apache).
- Anything these turn up is fixed in 0.2.x releases.

## Next release (0.3.0)

1. **Swap traders without a Bitcoin or Litecoin node** (requested for ExchangeZ; decided on 29 December 2026 for 0.3.0, since a first Bitcoin node sync takes days): a trader can reach the swap coin's chain through public Electrum servers instead of running a node, chosen in the settings. Arbitrators keep full nodes, since they check deposits with the node (whether it would accept them). What it involves: the app holds that coin's wallet itself (keys, coin selection, signing, which the swap code already does for its locks and escrows) instead of the node's wallet; locks, claims, deposits and payouts are found and followed through the servers by address; and, so a dishonest server cannot make a trader lock BTCZ against a Bitcoin lock that is not there, every lock and transaction the app relies on is checked against the chain's block headers (proof of work) with the server's Merkle proof, asking more than one server. The servers can see which addresses a trader watches, so the screens say it is less private than a node.
    - Stages, each its own pull request:
        1. Done: talking to Electrum servers (`core/swap/electrum`): connecting through Tor (TLS, self-signed certificates accepted, since nothing a server says is trusted on its own), block headers from a checkpoint checked here (each follows the one before, its target, its proof of work: double SHA-256 for Bitcoin, scrypt for Litecoin), the chain with the most work across servers, reorganizations up to 100 blocks, and transactions checked by their Merkle proof. Bitcoin starts from bitcoinj's newest checkpoint (block 556416, end of 2018) until a newer one is added to `electrum-checkpoints.txt`; Litecoin needs a line there first (from a synced node at release time), so it stays off on mainnet until then.
        2. Done: a wallet held by ExchangeZ for the swap coin (`ElectrumWallet`): 12 seed words of its own (BIP 39) and native SegWit addresses (BIP 84), so the words restore it in other wallets too; its transactions found through the servers, each one's id computed here and confirmed ones counted only once their Merkle proof holds; balance (available, and pending until confirmed, except its own change), coin selection, fees from the servers' estimates, BIP 143 signing and sending to any address type (SegWit, Taproot, legacy, P2SH). A server caught sending another transaction than the one asked for is dropped for the others. The seed words are kept in the app's folder like the nodes' wallet files (readable by this user only). Still to come: comparing several servers' histories, as one server can still hide a transaction.
        3. Done: swaps through it (`ElectrumSwapNode`): a stand-in that answers the swap code the way the coin's node would (on this computer only, with a random password), so the swap code is unchanged: reserves, deposits, locks and escrows it watches, spends of them, balances and sending, from the wallet above. Checked against real Bitcoin Core and Litecoin Core nodes as the arbitrator: they accept the reserves and deposits it builds. The one thing it can't do is ask a node whether it would accept a transaction, which only arbitrators need. It asks the servers little, so busy public servers don't slow it down: it subscribes to its addresses and asks for a history again only when the server says it changed, sends its questions together, and keeps the answers (and checked proofs) in the wallet file, so a restart is quick. Still to come: switching to it in the app (stage 4).
        4. Settings (own node or public servers, the server list, default public servers including .onion ones), the privacy note, the guide, and a tool to add checkpoints from synced nodes at release time.

## The release after (0.4.0)

1. **BitcoinZ traders without their own BitcoinZ node** (decided on 30 December 2026): the same as 0.3.0's public servers, for BitcoinZ itself, so a new trader can start within minutes of installing instead of syncing the BitcoinZ chain. ElectrumX, the server software, already supports BitcoinZ, and the community has run BitcoinZ Electrum servers before (at least one may still be running). What it involves: checking BitcoinZ headers here (Equihash proof of work, and Zcash's difficulty adjustment at every block), reusing 0.3.0's client and wallet; and moving the BitcoinZ wallet, trade bonds, the offer funding check and trade escrows onto it for traders. Arbitrators and seed nodes keep full BitcoinZ nodes.

## Also next (with 0.3.0 or after): bigger sync improvements

1. **The chain copy for nodes that are far behind,** not only empty ones: a node thousands of blocks behind the copy imports it instead of fetching block by block from BitcoinZ's few peers (blocks it already has are skipped).
2. **Keep the chain copy up to date:**
    - Ask DADzCore, who made the copy in use (github.com/DADzCore/bitcoinz-bootstrap-march-2026), about newer ones; if they publish them, ExchangeZ points to the newest.
    - Our own additions: done. Ctrl+B in ExchangeZ makes an addition to the copy, the blocks since it ends, from the app's node (even a pruned one, if made every few months), in parts with their SHA-256, for a release of our own repository; see [docs/chain-copy.md](docs/chain-copy.md). Next: make the first addition and list it in a release.
    - A signed list instead of fingerprints written into the app: the list of the current copy's files and fingerprints is signed with the release key (in Kleopatra, like the release files), so ExchangeZ can use the newest copy without an app update. Every node still checks every block itself; the fingerprints only stop a broken or swapped file wasting a download.
3. **Bitcoin from a snapshot ("assumeutxo"):** Bitcoin Core can start from a snapshot of the chain whose fingerprint it knows, so the Bitcoin node is usable in hours instead of days while it checks the old history in the background.
4. **An automatic Windows check before releases** (optional): CI installs the new Windows installer, starts ExchangeZ in practice mode and checks that the node starts and stops cleanly. Screen tests like this can fail now and then for no real reason, so it's only worth it if it stays reliable.

## Later

1. **Float fund page** (requested for ExchangeZ), on iheartshrooms.com (PHP on the IONOS hosting, like the price service; can be built at any time, since it does not touch the app):
    - **Public page:** the float fund's BTCZ, BTC and LTC addresses with QR codes; their balances and incoming and outgoing transactions; and the spending log. The page reads the chain data from public block explorers (a BitcoinZ explorer, mempool.space for BTC, a Litecoin explorer), checking a second explorer where one exists. It caches the results for a few minutes, so visitors don't slow it down.
    - **Spending log:** for each approved spend, the date, coin, amount, transaction ID (linked to the explorer), what it paid for, and a link to the community vote or approval.
    - **Check:** the page flags any outgoing transaction with no log entry as "not yet explained", so the log can't silently miss a spend.
    - **Updating it:** a password-protected admin form on the same site adds, edits or hides a log entry. The password hash is kept in the private config file with the price API keys, and no keys are ever needed for the page.
    - **History:** the log is a small data file outside the public web folder, backed up daily. Each change can also be saved as a dated copy, so the log's history is public too.
    - **Wording:** the page presents the float fund as the BitcoinZ community's, never as owned by any one person, with spending approved by community vote (DESIGN.md).
    - **Links:** the app's fee screens, the fee document and the guide link to it.

2. **Swap watchers** (requested for ExchangeZ, after comparing with Komodo's DEX, which has them): a swap still completes, or is refunded, while a trader's app is off. Each trader hands a watcher what it needs, signed in advance: the buyer its claim of the seller's BTCZ lock and the refund of its own lock; the seller its claim of the buyer's lock (to be completed with the secret once the buyer's claim reveals it, since the secret sits in the part of the transaction a signature does not cover) and the refund of its own lock. Every one of them pays only that trader, so a watcher can broadcast them but not redirect them. The watcher broadcasts a claim when a trader's app has not done so well before the deadline, and a refund once its refund height has passed. The arbitrator of the trade is the natural first watcher, since it already follows the trade on both chains; other traders' apps could offer to watch too. Points to settle when it is built: the buyer's claim carries the secret, so a watcher holding it early could pass it to the seller, who could then claim the buyer's lock before the buyer has claimed (the watcher can still claim for the buyer, so the buyer is not left without its BTCZ, but this needs checking end to end), and whether watchers are paid for this.

3. **BTCZ ⇄ XMR:** escrow on both chains, reusing Haveno's Monero escrow beside the BitcoinZ escrow. The largest step left; until then BTCZ ⇄ XMR works with XMR as a payment method, where only the BTCZ is in escrow. Decided for when it is built: the traders' and arbitrator's Monero wallets reach the network through public Monero nodes, as Haveno's do, with the trader's own node as an option; each trader's trade bond is in the coin it deposits (the BTCZ seller's in BTCZ, the XMR seller's in XMR), so nobody needs a coin they do not hold yet.

4. **Security and legal review** (before launch; the README already lists it): an independent review of the escrow, swap and reserve code, and a check of what the guide, the fee document and the float fund page promise.

5. **Phone app** (decided for ExchangeZ on 24 December 2026: after the 1.0 release): a phone app that works as a remote control for the trader's own ExchangeZ, which keeps running on their computer (the BitcoinZ node, wallet and trades stay there). The phone connects to it privately over Tor, through the ExchangeZ daemon's API (Haveno's gRPC API, already built by the CI as the daemon jar), to see trades, chat, mark payments sent or received and get trade alerts. A full app that runs only on the phone is not planned: a phone can't reasonably run a BitcoinZ node, and phones pause apps in the background. To work out then: pairing the phone with the computer safely (the daemon's password and its .onion address), which phone systems first, and what the Apple and Google app stores allow for peer-to-peer exchange apps (otherwise a direct download on Android). Haveno's community tried the same idea (Kewbit's Haveno App, Android alpha builds, connecting to a Haveno daemon over Tor; the funding proposal ended unfinished), which is worth reading first.

6. **A backup arbitrator for every escrow** (an idea for some day, once there are enough arbitrators): so a dispute's coins never stay stuck if an arbitrator stops doing the job, each escrow gets a second, backup arbitrator chosen when the trade starts. The escrow can then be unlocked two ways: by any 2 of buyer, seller and arbitrator, as now, or, after a waiting period, by any 2 of buyer, seller and the backup arbitrator (BitcoinZ's CHECKLOCKTIMEVERIFY). The wait is fixed when the escrow is made: the trade's time limit plus about a week, so a backup can't step in while a trade is going normally. It changes how escrows are built, so it applies to new trades with both traders on the new version, and needs testing on the test network and the security review. Until then, an arbitrator offline for 7 days drops off the arbitrator list (no new trades), and the filter can remove one by hand; automatic removal for "not doing the job" isn't planned, since the network can't tell an absent arbitrator from a false complaint.

## Ongoing

- **Keep up with Haveno:** ExchangeZ merges Haveno's `master` (remote `upstream`, https://github.com/haveno-dex/haveno) rather than copying single commits, so each update brings only what is new. Check Haveno every month, and at once when Haveno announces a security fix; each update is its own pull request, noted below with the last Haveno commit reviewed. Monero-only changes come along too and do no harm, since Monero stays in the code for BTCZ ⇄ XMR (item 3 under "Later").

    | Date | Haveno commit reviewed | Notes |
    | --- | --- | --- |
    | 27 December 2026 | `63ca3fb6c` (Haveno 1.15.0) | Nothing new since the 26 December merge. |

- **Before every release:** the documentation check in [docs/releasing.md](docs/releasing.md) ("Before a release"), so the README, the guide and the release notes match the app.
- **Translations:** the other languages still have Haveno-era wording, and many newer texts are English in every language. Until community translators refresh them, the app starts in English and marks the other languages "(partly translated)" (CONTRIBUTING.md asks for help).
- **Windows code signing** (optional): a code-signing certificate, so Windows SmartScreen doesn't warn about the installer. It costs a yearly fee.
- **Open design questions:** listed in [DESIGN.md](DESIGN.md) ("Open questions"), for example how arbitrators are bonded and removed, and how a trade recovers when a block with its deposits is undone.

## Ground rules

- Follow `AGENTS.md`: match existing style, run `checkstyleMain` and compilation for changed modules.
- Every change that touches funds, keys or signing needs review by a second developer before merging.
- Each change that alters what a trader or arbitrator sees or does updates the matching `guide/` page, and its screenshots where they changed, in the same pull request.
