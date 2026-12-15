# Porting ExchangeZ from Monero to BitcoinZ

This document is the working plan for replacing Haveno's Monero layer with BitcoinZ (BTCZ). It is written for contributors.

## Findings so far

- **Escrow:** BTCZ supports Bitcoin-style P2SH multisig on transparent (t-) addresses, so Haveno's 2-of-3 escrow model fits. Shielded (z-) addresses do not support scripts and cannot hold escrow.
- **Time locks:** BTCZ enforces `OP_CHECKLOCKTIMEVERIFY` at consensus (`src/main.cpp` in [btcz/bitcoinz](https://github.com/btcz/bitcoinz)). It does not have `OP_CHECKSEQUENCEVERIFY`, so any time-locked refund path must use absolute block heights or times.
- **Transaction signing:** BTCZ is a Zcash fork. Its transactions use Zcash's transaction format and signature-hash rules, not Bitcoin's, so standard Bitcoin libraries cannot sign BTCZ transactions as-is.
- **Leftover Bisq code:** `core/.../xmr/wallet/TradeWalletService.java` and `BtcWalletService.java` still contain Bisq's bitcoinj-based multisig code. It is a useful reference for Bitcoin-style multisig flows, but it must be adapted to Zcash-format transactions before it can be reused.
- **Trade fees:** Haveno charges maker and taker fees, and with `ARBITRATOR_ASSIGNS_TRADE_FEE_ADDRESS = true` (in `HavenoUtils.java`) the fees go to the arbitrator's address. ExchangeZ keeps fees away from the developers; whether arbitrators receive them is a network-operator decision.
- **Monero dependencies:** the Monero library is `io.github.woodser:monero-java` (`gradle/libs.versions.toml`), and `build.gradle` downloads Monero binaries during the build. Both are replaced by a BTCZ node connection.
- **Signing by the node:** because of the Zcash transaction format, the wallet layer lets `bitcoinzd` build and sign transactions (`createrawtransaction`, `signrawtransaction`) instead of signing in Java. Keys never leave the node's wallet.
- **Watching escrow addresses:** `bitcoinzd` only treats a multisig address as its own if it holds every key (`src/script/ismine.cpp`). For a 2-of-3 escrow, each party must run `addmultisigaddress` (so the node can sign) and `importaddress` (watch-only, so it sees the escrow's funds). `BtczWalletService.addMultisigAddress()` does both.
- **Transaction expiry:** BTCZ transactions expire after 20 blocks by default (`DEFAULT_TX_EXPIRY_DELTA` in `src/main.h`). Escrow payouts, which are signed by two parties at different times, should be built with `expiryheight` 0 (no expiry). Confirmed on regtest: a payout with the default expiry was rejected when the second signature came 25 blocks later; the same payout with `expiryheight` 0 went through.
- **Wallet updates lag slightly:** `bitcoinzd` adds new blocks and transactions to its wallet on a background thread (`ThreadNotifyWallets` in `src/validationinterface.cpp`). Right after `sendrawtransaction`, `gettransaction` usually still says the transaction is unknown. `BtczWalletService.getConfirmations()` falls back to the mempool for this. Code that checks wallet state right after a block or broadcast should expect a short delay.
- **RPC ports:** 1979 on mainnet, 11979 on testnet and regtest (`src/chainparamsbase.cpp`).
- **Network fees:** the standard fee is 1,000 units (0.00001 BTCZ, ZIP 313). `bitcoinzd` always relays and mines a transaction paying at least that, whatever its size (`DEFAULT_FEE` in `src/policy/fees.h`, `CFeeRate::GetFeeForRelay` in `src/amount.cpp`). `sendrawtransaction` rejects fees above 0.1 BTCZ as "absurdly-high-fee", and outputs below 54 units are dust. These are in `BtczFees`. Haveno splits the payout fee evenly between buyer and seller; in disputes the arbitrator chooses who pays (`Trade.getBuyerSellerPayoutTxFee`).
- **Reorgs:** when a block is undone, `bitcoinzd` does not always put its transactions back in the mempool. On regtest, escrow deposits from an undone block were left neither confirmed nor waiting (`gettransaction` reports -1 confirmations), although they were still valid. Peers that saw a transaction before do not ask for it again, so each party should rebroadcast dropped escrow transactions (`BtczWalletService.rebroadcastTransaction()`). The trade protocol must watch for this.
- **Locks are in memory only:** `lockunspent`, which keeps funds reserved for open offers from being spent, is forgotten whenever `bitcoinzd` stops (its own help text says so; confirmed on regtest). The app must apply its locks again at startup, as Haveno's `fixReservedOutputs()` does for Monero.
- **Keep escrow keys out of deposit addresses:** `getnewaddress` puts a key in the wallet's list of receiving addresses, so a deposit screen could offer an escrow key's address, linking deposits to trades on-chain. Escrow keys come from `getrawchangeaddress` instead, which uses the same pre-generated keys (so backups cover them) but stays out of that list. Trade payout and refund addresses should do the same, or a deposit screen could show one of them.
- **Unconfirmed incoming coins:** `getbalance "*" 0` leaves out unconfirmed coins received from others; only `getunconfirmedbalance` counts them.
- **No seed words for escrow keys:** BTCZ transparent keys are random, not derived from a seed (`CWallet::GenerateNewKey` in `src/wallet/wallet.cpp`). Backups are copies of the node's wallet file (`backupwallet`, which needs the node's `-exportdir` option). The node pre-generates 100 keys, so a backup also covers the next addresses; on regtest a restored backup held an address made 51 addresses later.
- **No `testmempoolaccept`:** BTCZ cannot check whether a transaction would be accepted without broadcasting it. Haveno's proof-of-funds "reserve transaction" check will need another method (see the switch-over plan).
- **Wallet encryption is experimental:** `encryptwallet` only works with `-experimentalfeatures -developerencryptwallet` (`src/experimental_features.cpp`), so most users' node wallets, which hold their escrow keys, are not password-protected. Haveno encrypts its own wallet with the app password. How ExchangeZ protects keys at rest is an open design question.

## Approach

1. **Wallet layer.** Write a BTCZ wallet service that talks to a local `bitcoinzd` node over JSON-RPC (default RPC port 1979). It must cover balances, addresses, sending, transaction history, and creating, funding and co-signing 2-of-3 multisig spends. It replaces `XmrWalletService` and related classes in `core/xmr`.
   - Done: `core/src/main/java/haveno/core/btcz` has the RPC client (`rpc/BtczRpcClient`), exact amount conversion (`BtczAmounts`), and `wallet/BtczWalletService` covering all of the above. It is not wired into the app yet, so nothing uses it.
   - Tested on three regtest `bitcoinzd` 2.3.1 nodes (seller, buyer, arbitrator, each with its own wallet): escrow creation, funding by both traders, a normal payout signed by seller then buyer 25 blocks later, a dispute payout signed by arbitrator and buyer, and rejection of payouts with only one signature.
   - Fees and payout checks: `createPayoutTransaction()` refuses a payout unless the escrow total equals the outputs plus a valid fee exactly. `checkPayoutTransaction()` lets each signer confirm a payout matches what was agreed before signing: same escrow inputs, outputs and fee, no expiry or time lock, no shielded parts.
   - Also tested on regtest: tampered payouts (shifted amounts, extra output, hidden fee, expiry, partial spend) are caught before signing; the smallest allowed output (54 units); an escrow funded by four payments, worth about 1.4 million BTCZ, paid out exactly; a node stopped mid-trade and restarted; an arbitrator who joins after funding (rescan); and a reorg that drops the deposits, recovered by rebroadcasting.
   - Node settings and wiring: `btczNode*` and `btczNetwork` options in `Config`, and `BtczModule`, which provides `BtczWalletService` to the rest of the app (see "BitcoinZ node settings" below). Nothing uses it yet.
   - Next: follow the switch-over plan below.
2. **Trade protocol.** Rewrite the escrow tasks in `core/trade/protocol/tasks`. Monero multisig needs several rounds of key exchange between traders; Bitcoin-style multisig is simpler: share public keys, build the P2SH address, fund it, then co-sign the payout.
3. **Offers and API.** Swap Monero amount types and wallet calls in `core/offer` and `core/api`.
4. **Desktop screens.** Replace Monero-specific views (deposit, withdrawal, transactions, seed words, node settings).
5. **Build.** Remove the `monero-java` dependency and the Monero binary download. (BTCZ node configuration is done; see "BitcoinZ node settings".)
6. **Rename.** User-facing names change from Haveno to ExchangeZ. Java package names (`haveno.*`) stay as they are for now, so fixes from upstream Haveno can still be merged.

## BitcoinZ node settings

The app reads these options from the command line or from `haveno.properties` in its data folder, like the Monero node options. Put the password in `haveno.properties` rather than on the command line, where other programs on the computer can see it.

| Option | Default | Meaning |
| --- | --- | --- |
| `btczNodeHost` | `127.0.0.1` | Machine running `bitcoinzd` |
| `btczNodePort` | 1979 on mainnet, 11979 on testnet and regtest | `bitcoinzd` RPC port |
| `btczNodeUsername` | empty | `rpcuser` from `bitcoinz.conf` |
| `btczNodePassword` | empty | `rpcpassword` from `bitcoinz.conf` |
| `btczNetwork` | follows `baseCurrencyNetwork`: `XMR_MAINNET` → `mainnet`, `XMR_STAGENET` → `testnet`, `XMR_LOCAL` → `regtest` | Network the node is on |

A mainnet app only accepts a mainnet node, and a test app never accepts one, so test builds cannot touch real coins. `BtczWalletService.checkNode()` also refuses a node whose chain differs from `btczNetwork`.

Example `haveno.properties` for a local regtest node:

```
baseCurrencyNetwork=XMR_LOCAL
btczNodePort=11979
btczNodeUsername=exchangez
btczNodePassword=change-this
```

## Switch-over plan

How each part of Haveno that uses Monero maps to BitcoinZ:

| App feature | Monero today | BitcoinZ replacement | Status |
| --- | --- | --- | --- |
| Node connection and sync status | `XmrConnectionService` (1,672 lines: public node lists, Tor, fallbacks) | One configured node; sync from `getblockchaininfo` (`BtczChainInfo.isSynced()`) | Done: `BtczConnectionService`, shown in the status bar |
| Receiving addresses per offer and trade | Subaddresses, `XmrAddressEntry` | A new t-address per offer and trade (`getNewAddress()`), same bookkeeping | To write |
| Funds reserved by open offers | `freezeOutputs()` / `thawOutputs()`, `fixReservedOutputs()` | `BtczReservedFundsService`: locks saved per offer and applied again whenever the node has forgotten them | Done and tested; not yet used by offers |
| Proof of funds for offers | Reserve transaction, key image checks (`XmrKeyImagePoller`) | Signed but unbroadcast reserve transaction (`createReserveTransaction()`); arbitrator checks it with `verifyReserveTransaction()` and watches its inputs with `getSpentOutputs()` | Wallet methods done and tested; not yet used by offers |
| Balances and updates | Wallet listeners | Poll the node, or use `-walletnotify` / `-blocknotify` | Done for the BitcoinZ tab (polls every 3 seconds); the top bar still shows Monero |
| Sending and withdrawing | `createTx()`, `createSweepTxs()` | `send()`, `sendAll()`, `createRawTransaction()` | Done in the BitcoinZ tab |
| History and transaction details | `MoneroTxWallet` (31 imports) | `BtczWalletTx`, `gettransaction` | Done in the BitcoinZ tab |
| Network fees | `getFeeEstimate()` | `BtczFees.DEFAULT_FEE` | Done |
| Escrow | Monero multisig and its trade tasks | 2-of-3 P2SH in `BtczWalletService` | Wallet done; protocol is step 2 |
| Backup and restore | 25 seed words, `restoreWalletFromSeed()` | Wallet file backup (`backupWallet()`), restore by starting the node from it | Wallet done and tested; screens to write |
| Wallet password | Monero wallet encrypted with the app password | Experimental in BTCZ | Open question in `DESIGN.md` |

Order of work. Each stage keeps the app compiling, with the Monero code still in place until the last stage:

1. **Settings and wiring** (done): node options, `BtczModule`, output locks and wallet backup.
2. **Node status** (done): `BtczConnectionService` checks the node every 10 seconds (2 on regtest) and reports not set up, connecting, starting, syncing, synced, wrong network, not reachable or error. `HavenoSetup` starts it and the status bar shows it beside the Monero status, in red when there is a problem; the node, network and problem are in its tooltip.
3. **Funds screens and balances** (done): a **BitcoinZ** tab under Wallet (`BtczWalletView`) with balances (available, pending, reserved), a deposit address with QR code, sending (with "send all") and transaction history. It sits beside the Monero tabs, because offers and trades still use Monero until stages 4 and 5; at that point Haveno's own Receive, Send and Transactions tabs switch to BitcoinZ and this tab folds into them, along with the balances in the top bar.
4. **Offers:** reserved funds (locks, re-applied at startup), proof of funds, and amounts in `core/offer`. In steps:
   - **4a. Reserve transactions** (done): wallet methods to build, check and watch the proof of funds. See "Proof of funds" below.
   - **4b. Reserved-funds bookkeeping** (done): `BtczReservedFundsService` reserves funds per offer id and saves them in the app's data folder (`BtczReservedFundsList`). While the node is usable it checks every 10 seconds (2 on regtest): it locks again any reserved output the node has forgotten (after a node restart), finishes unlocks that failed while the node was down, and reports offers whose reserved funds were spent, so step 4d can cancel them.
   - **4c. Fee and limit rules** (done): `BtczTradeRules` holds every number in the ExchangeZ fee document (fees, deposits, penalties, trade size limits, who receives what). See "Fees, amounts and prices" below. Switching the app's own amounts and prices to BitcoinZ happens in 4d, because it stops Monero offers from working.
   - **4d. Offers in BitcoinZ**, in steps:
     - **4d-1. Units per coin** (done): `TradeCoin` (common) gives each coin its decimals (Monero 12, BitcoinZ 8). `HavenoUtils` converts and formats amounts with the network's coin (`BaseCurrencyNetwork.getCoin()`) instead of fixed Monero values. Every network is still Monero, so nothing changes yet. Done per coin, not by replacing Monero's values, so the other coin in a swap or escrow can use its own units too (DESIGN.md, "Other coins in BTCZ trades").
     - **4d-2. Prices per coin** (done): `TradeCoin.getPriceDecimals()` sets how many decimals prices of 1 coin keep: 8 for Monero (unchanged), 14 for BitcoinZ, which keeps BTC and LTC prices of BTCZ (a third of a billionth of a bitcoin) and still fits prices of up to 92,233 per BTCZ. `TraditionalMoney` and `CryptoMoney` carry their own decimals, `Price` creates prices with the coin's decimals and converts amounts to volumes so volumes keep their usual 8. Code that turned market prices into stored prices uses `Price.getPriceExponent()`. Left for the create-offer screens (4e): the price input field and its 4- or 8-decimal checks, how BTCZ prices are shown, and the BSQ-era averages in `AveragePriceUtil`.
     - **4d-3. BitcoinZ networks** (done): `BaseCurrencyNetwork` has `BTCZ_MAINNET`, `BTCZ_TESTNET` and `BTCZ_LOCAL`, whose coin is BTCZ, each with its own P2P network id (3, 4, 5), data folder (`btcz_mainnet` and so on), seed node list and BitcoinZ chain (the `btczNetwork` option must match). On them the Monero connection and wallet do not start, startup does not wait for a Monero wallet, the Funds screen shows only the BitcoinZ wallet, the footer shows only the BitcoinZ node, and prices come from the BitcoinZ price servers (iheartshrooms.com and smashedflat.com). The desktop app starts on `BTCZ_LOCAL` with a regtest node (`make seednode-btcz-local`, `make user1-desktop-btcz-local`). Still to do: offers (4d-4); header balances, Monero icons and other screens (4e); alert, filter and arbitrator keys and seed nodes for BitcoinZ testnet and mainnet, chosen by whoever runs those networks. Transaction links use explorer.getbtcz.com (`https://explorer.getbtcz.com/#/tx/<txid>`; addresses at `#/address/` and blocks at `#/blocks/`), which shows mainnet only.
     - **4d-4a. Posting and signing offers** (done): on BitcoinZ networks an offer carries ExchangeZ's fee rates and fixed security deposits (`BtczOfferService`, from `BtczTradeRules`). The maker picks a random arbitrator that registered a BitcoinZ address (arbitrators now register one, in their registration's extra data) and reserves funds with a signed, unsent reserve transaction whose penalty (25% of the maker's deposit) goes 97.5% to the float fund and 2.5% to that arbitrator. The arbitrator checks the transaction against its own node and float fund address before signing. The offer lists its reserved outputs (`txid:vout`) where Monero offers list key images. Cancelling or closing an offer releases its funds; offers wait for funds and are processed again on each new BitcoinZ block. The float fund address is the `btczFloatFundAddress` option (default: the published mainnet address; required on testnet and regtest, and the same for every node of a network). Not yet for BitcoinZ: offers that share funds (clones), and editing an offer.
     - **4d-4b. Watching reserved funds** (done): on BitcoinZ networks the key image poller (`XmrKeyImagePoller`) checks the reserved outputs listed in offers with the BitcoinZ node (`gettxout`, counting spends in the mempool) instead of a Monero node, as often as the node is checked (10 seconds, 2 on regtest), and only while the node is synced. So the existing code applies: the maker cancels an offer whose reserved outputs are spent, the arbitrator drops its record of the signed offer (also when it was offline during the spend), and other traders take the offer off their offer book.
     - **4d-4c. Dollar limits** (done): a BitcoinZ offer saves the BTCZ price in US dollars it was made at (its reference price, in the offer's extra data). Fees, security deposits and the trade size limits of the offer are worked out from that price, so maker, arbitrator and taker get the same amounts: the two fees together between $0.05 and $7, deposits at least $1, trades between $1 and the payment method's maximum ($2000 crypto, $1000 cash, $500 money transfer, $250 bank and apps, $50 without a buyer deposit). The arbitrator only signs an offer whose reference price is within 10% of its own current price. The current price is the USD price from the price servers, used for up to 24 hours like the price server itself. On BitcoinZ these limits replace Haveno's trade limits. Haveno's protection for new payment accounts stays, as a percentage: a buyer paying with a method that can be charged back (banks and apps) gets half the maximum until their payment account has been signed for two months (`BtczTradeRules.NEW_ACCOUNT_LIMIT_PCT`). Accounts are signed after trades, so until the trade protocol (stage 5) every such buyer has the half limit. An offer whose reference price has drifted more than 10% by the time it must be signed again is not signed; the maker makes a new offer.
   - **4e. Create-offer screens** (done): on BitcoinZ networks the desktop app makes offers end to end. Prices show every decimal they have (`FormattingUtils.formatBtczMarketPrice`: 0.0000245 USD, 0.00000000027 BTC for 1 BTCZ) and price fields accept them (`PriceDecimalsValidator`). The create-offer screen shows the fixed security deposit (15% for crypto, 30% buyer and 15% seller otherwise, at least $1) and the maker fee within the $0.05 to $7 range, and is funded from the whole BitcoinZ wallet at an unused address (payment link `bitcoinz:<address>?amount=<BTCZ>`), with no output-splitting option. The header shows the BitcoinZ wallet's available, incoming and reserved balances (reserved: the whole outputs locked for offers) and the Buy/Sell buttons carry a BitcoinZ mark (a Z in a ring) in place of the Monero one. Not done yet: a warning about the price's age or source; editing BitcoinZ offers has not been tried, and cloning them is refused. The command-line client (`haveno-cli`) still converts amounts with Monero's 12 decimals and labels them XMR; it is fixed with the API in stage 8.
5. **Trade protocol** (Approach step 2), in steps:
   - **5a. Trade escrow transactions** (done): `BtczTradeService` works out a trade's amounts from the offer and its reference price (the seller locks the amount plus their deposit, the buyer their deposit; trade fees 85% to the arbitrator and 15% to the float fund) and builds its transactions: the 2-of-3 escrow of buyer, seller and arbitrator (same address whatever order the keys come in), each trader's deposit (`BtczWalletService.createDepositTransaction()`: spends exactly the outputs they reserved, so their reserve tx can no longer be mined, pays the escrow and trade fee outputs, returns the change), the arbitrator's check of a deposit against its own node (`verifyDepositTransaction()`: the reserved inputs, exact escrow and fee amounts, at most one change output, valid SIGHASH_ALL signatures) and its broadcast of both, and the payout when the trade completes (the buyer gets the amount and their deposit, the seller their deposit, each paying half the network fee), signed by one trader and checked and completed by the other.
   - **5b. Taking an offer** (done): the trade protocol tasks branch to BitcoinZ where they used the Monero wallet. The taker reserves its deposit and taker fee in the node's wallet (`TakerReserveTradeFunds`), with the penalty going to the float fund and the offer's arbitrator; the maker always sends the trade to the arbitrator that signed its offer, since both reserve txs pay that arbitrator (a BitcoinZ offer cannot be taken while its arbitrator is offline). The arbitrator checks the maker's reserve against the offer and the taker's against the trade amount (`ArbitratorProcessReserveTx`). In place of Monero's multisig rounds, the three parties share one public key each as their "prepared multisig hex" and each builds the same 2-of-3 escrow address (`ProcessInitMultisigRequest`). Each trader signs a deposit spending exactly its reserved outputs (`MaybeSendSignContractRequest`); payout addresses are node wallet addresses (the maker's is the address its reserve tx returns funds to), and the arbitrator checks each deposit against the contract's deposit tx id and the reserved outputs before broadcasting both (`ArbitratorProcessDepositRequest`). Traders then release their reserved outputs, which the deposit has spent; a take that fails first releases the taker's outputs, and a stale reservation from an earlier failed attempt is replaced. Taking offers no longer needs a Monero wallet or Monero node (`TakeOfferModel`, `OfferAvailabilityProtocol`, `OpenOfferManager`), and trades start again after a restart without a Monero trade wallet. Tested on regtest with BitcoinZ 2.3.1 nodes, taking offers in both directions through `haveno-cli` until the arbitrator broadcast both deposits.
   - **5c. Payment and payout** (done): each app watches the deposits and payout through its own node's wallet, which watches the escrow address (`Trade.pollBtczChain()`, every 15 seconds and whenever the protocol asks to update the wallet). Deposits count as confirmed at 1 confirmation and unlocked at **5 confirmations** (`Trade.BTCZ_DEPOSIT_CONFIRMATIONS`, decided for ExchangeZ): only then can the buyer mark the payment sent. Deposits are finalized at 10 confirmations (`Trade.getNumBlocksDepositsFinalized()`, the recommended wait of 5e; Haveno uses 30), and the trade period starts from that block's time. When marking the payment sent, the buyer builds the payout from the two deposits' escrow outputs and signs it (`BtczTradeService.createAndSignPayout()` with the deposit tx ids, so it is still found after the payout spends them). When confirming the payment received, the seller checks it against the contract (the buyer gets the amount and their deposit, the seller their deposit, each paying half the network fee), adds the second signature and broadcasts it; the buyer and arbitrator check the signed payout and broadcast it again. A deposit or payout the node has lost is broadcast again. The Monero trade-wallet steps (multisig hex export and import, deleting the trade wallet) are skipped. Tested on regtest with BitcoinZ 2.3.1 nodes: trades in both directions through `haveno-cli`, payment sent refused before 5 confirmations, a restart of all apps between payment sent and payment received, and payouts followed to finalized.
   - **5d. Disputes and penalties** (done; a time-locked refund for when the arbitrator disappears and a trader stops cooperating is left out for now, as decided for ExchangeZ): when the arbitrator closes a dispute it builds the payout the ruling calls for from the deposits' escrow outputs and signs it (`Trade.createBtczDisputePayoutTx()`); the trader who receives it checks it against the ruling, adds the second signature and broadcasts it. Each trader pays its share of the network fee as in Haveno. Both traders receive the arbitrator-signed payout, and their two signed versions have different ids, so a trader whose escrow was already paid out checks and adopts the other's payout instead of broadcasting its own (`BtczTradeService.findEscrowSpend()`); the arbitrator's app likewise finds the payout the traders broadcast. Each trader's security deposit is now ExchangeZ's fixed deposit (not Haveno's percentage), so the arbitrator's payout suggestions match what the escrow holds. Dispute and trader chat messages no longer wait for a Monero wallet (`SupportManager.isReady()`), and a dispute can be opened without Monero multisig data. Penalties: when a trade fails before its deposits are published, the arbitrator keeps it in failed trades with both traders' reserve txs, and its existing menus ("Penalize Maker/Taker by publishing reserve tx", and the maker's penalty on signed offers) broadcast the chosen reserve tx through the BitcoinZ node, showing the actual BitcoinZ penalty. A trader whose trade fails after sending its deposit watches for 2 blocks whether the arbitrator published the deposits before removing the trade. Reserve txs no longer pick an output the node already sees spent, which the wallet can briefly list while a new block is added. Tested on regtest with BitcoinZ 2.3.1 nodes: a dispute won by the seller (buyer never paid) and one won by the buyer (seller never confirmed), each paid out per the ruling and seen by all three apps; and a taker frozen mid-setup, after which the arbitrator kept the failed trade and its desktop app broadcast the taker's reserve tx (97.5% of the penalty to the float fund, 2.5% to the arbitrator, the rest back to the taker).
   - **5e. Trade screens** (done): the desktop app runs a whole BitcoinZ trade, including a dispute. The take-offer screen shows ExchangeZ's taker fee and the funds needed (not Haveno's), and no longer says funds came from an earlier attempt. The trade screens count BitcoinZ confirmations of each deposit and the payout live, and time them at 2.5 minutes a block. The buyer may pay at 5 confirmations, but is advised to wait for **10** (about 25 minutes, `Trade.BTCZ_RECOMMENDED_DEPOSIT_CONFIRMATIONS`, decided for ExchangeZ) where Haveno advises 30, and the trade period starts at that same block (decided for ExchangeZ, so the screens show one number: before, the trade period still started at Haveno's 30); the payment details appear at 10, or earlier if the buyer chooses to pay at 5. The "Payment sent" button no longer waits for a Monero wallet. The seller and arbitrator now send their "deposits confirmed" message as soon as the deposits confirm (before, only after a restart, so the buyer did not get the seller's payment details). The arbitrator's dispute window builds the BitcoinZ payout and shows its amounts before publishing. Labels that said XMR in the payment instructions and remove-offer windows show the coin's code. Tested on regtest with BitcoinZ 2.3.1 nodes in three desktop apps: an offer made by the seller and taken by the buyer through to completion, and a dispute opened by the buyer and ruled for the buyer, with screenshots of each screen.
   - **5f. Robustness** (done): **reorgs:** when a reorg drops a deposit or payout, every app broadcasts it again to its own node, and the trade carries on. Each app now also keeps a copy of the other trader's deposit once its node sees it (before, a trader had only its own, so its node could miss the other deposit after a reorg). **Coins sent to the escrow beyond the deposits** (decided for ExchangeZ: the arbitrator decides where they go): a trader opens a dispute, the arbitrator's window shows the extra coins (with at least 5 confirmations) and what a payout of everything in the escrow adds up to, and a ruling that adds up to that total spends them too (`BtczTradeService.createAndSignDisputePayout()`); each trader checks every extra input against its own node before signing (`getDisputePayoutEscrowOutputs()`). A ruling that pays out only the deposits leaves them in the escrow. Tested on regtest with BitcoinZ 2.3.1 nodes: deposits and then the payout dropped by a reorg on all three nodes (`invalidateblock`) and the trade completed; and 777 BTCZ sent to an escrow by mistake, returned through a dispute ruling for the buyer that spent both deposits and the extra coins. Coins sent to an escrow after its trade has been paid out get no recovery tool (decided for ExchangeZ: too unlikely); instead, once a trade closes the app hides its escrow address behind a "Show" button, with a warning never to send coins there (step 11). Leftover Monero wording ("multisig wallet", Haveno and Matrix names) is part of step 10.
   - **5g. Proof of a crypto payment** (done, requested for ExchangeZ): when a buyer pays with crypto and clicks "Payment sent", a "Proof of payment" window asks for the payment's transaction ID. It is optional; leaving it empty shows "Are you sure you want to continue without a transaction ID? Without proof of payment, if there is a dispute you are likely to lose your funds", with "Continue without proof" or "Go back and add it". An ID that does not have the coin's form (64 hex characters for BTC, BCH, LTC and TRC20 tokens, 0x plus 64 for ETH and ERC20 tokens, 8 to 99 characters for other coins; `BtczPaymentProof`) is refused with a note to copy it again. The ID travels in Haveno's existing `counterCurrencyTxId` field of the payment-sent message. The seller's trade screen shows "Buyer's payment transaction ID" (or that the buyer added none) with a "Check the payment on a block explorer" link, the buyer's own screen shows it while waiting, and the arbitrator's ruling window shows it with the same link. Explorers, chosen for ExchangeZ: mempool.space (BTC), blockchair.com (BCH, LTC), etherscan.io (ETH, ERC20), tronscan.org (TRC20); other coins show the ID without a link. Tested in the three desktop apps on regtest with BitcoinZ 2.3.1 nodes: one trade with an ID (wrong form refused, then a valid one, seen by seller and arbitrator in a dispute) and one without (warning, then the seller saw that none was added).
6. **Built-in atomic swaps** (BTC, LTC): the recommended way to trade BTCZ for other crypto (DESIGN.md, "Crypto-for-crypto trades inside ExchangeZ"). The swapped coins are locked by hash locks and time locks on their own chains and never touch the arbitrator; the arbitrator only ever handles the traders' security deposits.
   - **How a swap runs** (BTCZ for BTC; LTC the same):
     1. Both traders lock a security deposit in a 2-of-3 escrow with the arbitrator, as in stage 5. **Each trader chooses whether their deposit is in BTCZ or in the swap's other coin** (decided for ExchangeZ); Bitcoin and Litecoin hold 2-of-3 escrows like BitcoinZ. Deposit sizes are those of crypto trades (15% each, at least $1).
     2. The trader paying with the other coin (the BTCZ buyer) makes a secret and locks their BTC in a swap address that pays the BTCZ seller with the secret, or refunds the buyer after **12 hours** (decided for ExchangeZ). They lock first because Bitcoin's slow blocks need the longer deadline.
     3. Once that lock has enough confirmations (2 for BTC, 6 for LTC), the BTCZ seller locks their BTCZ in a swap address with the same secret hash, which pays the buyer with the secret or refunds the seller after **6 hours** (decided for ExchangeZ).
     4. After 10 confirmations of the BTCZ lock (the recommended wait of 5e), the buyer claims the BTCZ, which reveals the secret on the BitcoinZ chain; the seller's app reads it and claims the BTC. Both deposits are then paid back.
     5. If a trader walks away (does not lock or claim in time), the other trader's coins come back at the refund deadline, and the arbitrator can give the walk-away's deposit to the other trader through a dispute.
   - **Keys:** swap and deposit keys on the other chain, and swap keys on BitcoinZ, are made and held by the app for each trade, since node wallets cannot sign a claim that reveals a secret. The app signs those transactions itself (bitcoinj for BTC and LTC, BIP 143; own code for BitcoinZ, ZIP 243). The nodes fund the locks, watch the chains, broadcast, and receive the claimed coins in their own wallet. These keys are security-critical and part of the audit.
   - **Sub-steps:**
     - **6a. Bitcoin and Litecoin node connections** (done): options `btcNodeHost`, `btcNodePort`, `btcNodeUsername`, `btcNodePassword` and the same for `ltcNode`; their network follows `btczNetwork` (default ports 8332, 18332, 18443 for Bitcoin and 9332, 19332, 19443 for Litecoin on mainnet, testnet and regtest), and a mainnet app refuses a test node. A coin without a password is not used. `SwapNodeService` (one per coin, in `SwapNodes`) checks the node like the BitcoinZ one, and once it is synced loads or creates two wallets on it: `exchangez`, which holds the app's coins, and `exchangez-watch`, a watch-only wallet for swap and escrow addresses the app has no node key for (descriptor wallets on Bitcoin Core; Litecoin Core 0.21 has only legacy wallets, so it falls back to those and watches with `importaddress`). It gives balances, new addresses (native SegWit), sending, watching an address, the unspent outputs and confirmations of watched payments, raw transactions, and broadcasting. The status bar shows each set-up node beside the BitcoinZ one. Balances, receive and send screens for these coins come with the swap screens (6e). Tested against Bitcoin Core 28.1 and Litecoin Core 0.21.5.8 in regtest: syncing and wallet creation, receiving, sending to a watched address and finding it, broadcasting, wallets loaded again, and a mainnet app, an unreachable node and a wrong password refused; and the desktop app showing both nodes.
     - **6b. Swap scripts and signing** (done): `SwapScript` is the lock, the same script on all three chains: the claim key spends it with the secret (exactly 32 bytes, whose SHA-256 the lock holds: a secret of another length, which one chain might accept and the other not, is refused), the refund key from the refund block height on (`OP_CHECKLOCKTIMEVERIFY`, absolute heights, since BitcoinZ has no `OP_CHECKSEQUENCEVERIFY`). On BitcoinZ it is paid to as pay-to-script-hash, on Bitcoin and Litecoin as pay-to-witness-script-hash. `SwapSpend` builds and signs the claim and the refund with the trade's own keys: BitcoinZ as Zcash version 4 transactions signed per ZIP 243, with the consensus branch id of the next block read from the node (so a network upgrade is followed); Bitcoin and Litecoin as SegWit transactions signed per BIP 143. It also reads the secret back out of a claim, from its input script or witness. The nodes give the lock's address, an address's output script and a claim's input data (`BtczWalletService`, `SwapNodeService`). Keys are made per trade (bitcoinj `ECKey`); storing them with the trade comes with the protocol (6d). Tested on regtest with BitcoinZ 2.3.1, Bitcoin Core 28.1 and Litecoin Core 0.21.5.8, on each chain: the lock address matches the script, a wrong secret and the refund key cannot claim, a refund before the refund height (and one block early) is refused by the node, a claim is mined and its secret read back, a refund at the refund height is mined and reveals no secret.
     - **6c. Deposits on the other chain** (done): `SwapEscrow` is the 2-of-3 escrow of buyer, seller and arbitrator on Bitcoin or Litecoin (`OP_2 <keys> OP_3 OP_CHECKMULTISIG`, keys sorted per BIP 67 so all three build the same escrow, paid to as pay-to-witness-script-hash), with app-held keys like the swap locks. A trader's deposit is funded and signed by its node wallet but not sent (`SwapNodeService.createDepositTransaction()`): it pays the deposit to the escrow and the trader's share of the trade fee to the fee addresses, and keeps its coins locked until it is broadcast or released (`releaseInputs()`). The arbitrator checks it pays exactly the deposit and each fee, and that its node would accept it now (`verifyDepositTransaction()`, with `testmempoolaccept`), before broadcasting both. `SwapEscrowPayout` pays the escrow out: each party builds the same payout from the trade's data and signs every input (BIP 143), checks another party's signatures against that very payout, and any two parties' signatures complete it. Tested on regtest with Bitcoin Core 28.1 and Litecoin Core 0.21.5.8, a completed trade and a dispute on each: the same escrow whatever order the keys come in; a deposit accepted, and one short of its amount or of a fee refused; a dropped deposit's coins unlocked; both deposits broadcast; an outside key, one party alone, and signatures of a different payout all refused; the payout signed by buyer and seller (completed) or by arbitrator and buyer (dispute) mined, leaving the escrow empty.
     - **6d. Swap trade protocol**, in five parts:
       - **6d-1. Swap offers** (done): a new payment method, "Atomic swap in ExchangeZ" (`ATOMIC_SWAP`, BTC and LTC), whose account (`AtomicSwapAccount`) holds no payment details, only the coin the trader's security deposits are in (BTCZ by default, or the swap's other coin). The account's data goes into every trade's contract, so both traders and the arbitrator know which chain each deposit is on, and a swap offer carries the maker's choice (`OfferPayload.SWAP_DEPOSIT_COIN`). Swaps are their own payment group: maker 0.1%, taker 0.25% (the fee document's "Crypto within ExchangeZ"), deposits and size limits as for crypto (15% each, $1 to $2,000), and no offers without a buyer deposit, since deposits are what covers a walk-away. The fee and deposit rates now depend on the payment method, not only the currency.
       - **6d-2. Swap data in trades:** each trade's swap keys and secret, the deposit escrows' keys, the locks and their deadlines, kept with the trade and exchanged in the trade's messages.
       - **6d-3. Deposits:** each trader's deposit on the chain they chose, through the arbitrator as in stage 5; the BTCZ seller's BTCZ goes into the swap lock, not the escrow.
       - **6d-4. The swap steps:** the buyer locks, the seller checks it and locks, the buyer claims, the seller reads the secret and claims, and the deposits are paid back.
       - **6d-5. Deadlines and problems:** refunds at the deadlines, restarts at any step, and disputes over the deposits when a trader walks away.
     - **6e. Swap screens:** create and take swap offers, a trade screen that shows each lock and claim and its deadline.
     - **Later:** reaching the Bitcoin (or Litecoin) chain without a full node. Offer the user two options (in the installer, see step 12): a **pruned node**, which keeps only a few GB but still downloads the whole history once; or **connecting to public servers**, which is easy but less private (the servers can see which addresses the user watches).
   - **Fees and who needs which node** (decided for ExchangeZ): swaps have their own, lower taker fee, as planned in the fee document ("Crypto within ExchangeZ"): maker 0.1%, taker 0.25%, both together 0.35% and still $0.05 to $7 (2/7 of the total to the maker, 5/7 to the taker; the $0.05 minimum applies under $14.29, the $7 maximum over $2,000). A deposit's share of the trade fee is paid in the deposit's coin. So everyone in a swap runs a node for each coin it involves: both traders for the swap's other coin (they lock or claim it anyway), the arbitrator for every coin a deposit can be in, with an address for it in its registration, and the float fund has a BTC and an LTC address as well as its BTCZ one. An arbitrator without those nodes takes only BTCZ-escrow trades. This applies only to swaps inside ExchangeZ, where both coins are locked; crypto as a payment method (stage 5), where only the BTCZ is in escrow, needs no other node. Swaps are safer than crypto as a payment method, at the cost of running the extra node.

7. **BTCZ ⇄ XMR:** escrow on both chains, reusing Haveno's Monero escrow beside the BitcoinZ escrow.
8. **API:** the daemon's gRPC services (`GrpcWalletsService`, `GrpcXmrConnectionService`, `GrpcXmrNodeService`).
9. **Startup and settings screens:** seed words become wallet backup, the wallet password, the node settings view.
10. **Remove Monero as the main coin:** rename `BaseCurrencyNetwork` (its `XMR_*` names also name the app's data folders, so this needs a migration) and user-facing names. The Monero wallet code stays for step 7.
11. **Easy to understand** (requested for ExchangeZ): every screen and field explains itself in plain words, e.g. what an offer's "minimum amount" means, through short help text and tooltips where a trader needs them; a step-by-step tutorial for new traders (posting an offer, taking one, paying, confirming, disputes); and clear instructions for arbitrators (registering, checking offers, handling disputes, applying penalties). The screenshot walkthrough of 5e is the starting point for deciding what needs explaining. Clear steps and warnings wherever a mistake could cost a user funds, for example: an escrow address is labelled "Trade escrow – never send coins here" and hidden behind a "Show" button after the trade closes, and the help says support never asks anyone to send coins to an escrow.
12. **Installer with bundled nodes** (requested for ExchangeZ): the installer can install and run the BitcoinZ node for the user in the background, so nobody has to set one up by hand; installing it is an option, for people who already run their own node. Check boxes let the user also install nodes (or choose the public-server option of step 6) for other coins, with a note that they can add them later from the app if needed. The user keeps control of their coins: the node's wallet can be backed up, and its private keys exported and imported (step 9 covers how the app presents backups).
13. **Trade alerts** (requested for ExchangeZ), switched on or off in the app's settings (off by default):
    - **On the computer:** real Windows (and macOS/Linux) notifications with a sound and a flashing taskbar icon, in place of today's notices that show only inside the app window.
    - **Telegram and Discord DMs through iheartshrooms.com:** a PHP alert service on the user's website (IONOS) holds the Telegram and Discord bot tokens in a private config file, like the price API keys, so no copy of the app holds them. Sign-up runs on the same site: Telegram sends the bot's messages to a PHP webhook, so `/start` replies with a personal alert code; Discord sends the `/alerts` slash command to a PHP interactions endpoint (requests checked with Discord's Ed25519 signature, PHP's sodium functions). A small database on the hosting maps each code to its Telegram chat or Discord user. The user pastes the code into ExchangeZ, and a "send test alert" button checks it. When an alert fires, the app sends only the code and the trade step to the alert service (e.g. `alert.php`) over Tor, so the site never sees the user's IP address; the service then DMs the user. Messages name the step only, never amounts, addresses or payment details; the site still sees when each code gets an alert. Each code is long and secret, limited to a few alerts a minute, and the user can delete it or get a new one at any time. If the site is down, the alert is missed and the trade is unaffected. The IONOS hosting already runs a Telegram/Discord relay bot in PHP, so outgoing calls to both work.
    - **Events, each switchable:** an offer taken, the deposits confirmed and the payment can be sent, the buyer marked the payment sent, the payment received and the trade completed, a new chat or dispute message, a dispute closed, the trade period half over and over.
    - **Installer option** (step 12): start ExchangeZ when the computer starts, minimized to the tray, so alerts keep coming while the window is closed. Alerts come only while the app runs.


14. **Offers with several payment methods** (requested for ExchangeZ): the maker of any BTCZ offer, buying or selling, ticks every payment method they accept (for example Zelle, cash by mail, BTC and an atomic swap) in one offer, and the taker picks one of them when taking it; the trade then runs as a trade with that one method. A maker who is not picky posts one offer instead of several. What it involves, as Haveno ties each offer to one payment account and one currency:
    - **Price:** each method's currency needs a price. An offer priced a percentage from the market price works in every currency at once; a fixed price would have to be set for each currency.
    - **Funds set aside:** fees, deposits and limits differ by method (taker fee 1.5% for bank, 0.5% for crypto, 0.25% for swaps; buyer deposit 30% for bank and cash, 15% for crypto; at most $250 to $2,000 a trade). The offer sets aside enough for the method that needs the most, and each method's amount range keeps to that method's limit.
    - **Offer book:** the offer shows in the list of each method and currency it accepts; taking it from one list takes it everywhere.
    - **Taking:** the taker's chosen method, and the maker's account for it, go into the contract, so the arbitrator knows which method the trade used.

## Fees, amounts and prices

**Rules.** `BtczTradeRules` implements the ExchangeZ fee document: maker fee 0.1%; taker fee 1.5% (bank, cash and transfers) or 0.5% (crypto); both fees together $0.05 to $7, split between maker and taker in proportion to their rates; 85% of fees to the arbitrator and 15% to the community float fund; fixed deposits (15% each for crypto; 30% buyer and 15% seller otherwise; at least $1); penalty 25% of the deposit, 2.5% to the arbitrator and 97.5% to the float fund; trades from $1 up to $2,000 (crypto), $1,000 (cash in person or by mail), $500 (money transfer services) or $250 (bank transfers, payment apps and everything else); no-deposit offers only as private crypto offers of at most $50. Dollar values are converted to BTCZ with a price the caller passes in, rounding minimums up and maximums down. Haveno payment methods are sorted into the four groups by id; any method not named (including cash deposits and cash at ATMs, which go through a bank) counts as bank and apps.

**Amounts must switch to 8 decimals.** Haveno stores amounts as 64-bit numbers of Monero's smallest unit (12 decimals), for example `amount` and `min_amount` in `OfferPayload`. At 12 decimals the largest storable amount is about 9.2 million BTCZ, roughly $280 at $0.00003, which is below the $2,000 crypto trade limit. At BitcoinZ's own 8 decimals the largest storable amount is about 92 billion BTCZ, above the 21 billion supply. So BitcoinZ amounts cannot be carried in Haveno's 12-decimal unit: each coin now has its own (step 4d-1, `TradeCoin`).

**Crypto prices need more decimals.** Haveno stores a crypto price as the amount of the other crypto per 1 Monero, with 8 decimals (`CryptoMoney`). One BTCZ is worth about a third of a billionth of a bitcoin, which rounds to 0 at 8 decimals, and about 4 hundred-millionths of a Litecoin, which keeps only 1 or 2 digits. Prices in dollars and other national currencies (`TraditionalMoney`, 8 decimals) keep 3 or 4 digits at today's BTCZ price, which matches the decision to show prices per 1 BTCZ with 8 decimals. Prices of BitcoinZ are therefore stored with 14 decimals (step 4d-2, `TradeCoin.getPriceDecimals()`).

## Price server

`price-server/` holds a small PHP price server for ordinary web hosting (see its README). It asks CoinGecko and CoinMarketCap for the BTCZ price at most every 5 minutes, publishes their average when the US dollar prices are within 100% of each other (BTCZ trades thinly and the two sites use different sources) (other currencies are CoinGecko's, scaled the same way), one source alone when the other fails, and nothing new when they disagree. The last good price is published for up to 24 hours, then nothing, so the app pauses market-price offers. It answers `getAllMarketPrices` in the format Haveno's `PriceProvider` reads, with BTCZ as the base currency; `PriceProvider` now compares the base currency with the network's coin instead of "XMR". Tested with simulated CoinGecko and CoinMarketCap responses (20 checks) and under Apache with its `.htaccess` rules; not yet against the live sites.

## Proof of funds

Haveno makes an offer maker prove they hold the funds by building a Monero "reserve transaction" that is signed but not broadcast. The arbitrator checks it by handing it to its Monero node without relaying it. BitcoinZ has no such "check without relaying" call (no `testmempoolaccept`), so the check is put together from calls it does have (`BtczWalletService`, tested on regtest by a 38-check scenario):

- **Building** (`createReserveTransaction()`): the maker's wallet picks confirmed outputs of its own ordinary addresses, largest first, locks them, and signs a transaction that pays the penalty outputs and returns everything else, less the standard fee, to the maker's own return address. It never expires and has no time lock, so the penalty can be applied at any later time. Mining rewards are never picked: on mainnet they can only be spent to a shielded address.
- **Checking** (`verifyReserveTransaction()`), done by the arbitrator with only its own node:
  - every input is unspent, even counting the mempool (`gettxout` with `includemempool`), has enough confirmations, is an ordinary pay-to-public-key-hash output and is not a mining reward;
  - every signature is valid: `signrawtransaction` with an empty private key list signs nothing but still checks each input's signature against the coins it spends, and reports `complete` only if all are valid;
  - every signature signs the whole transaction (`SIGHASH_ALL`), so nobody holding it can change where the money goes;
  - it pays exactly the expected penalty outputs plus one return output of at least the reserved amount, with a fee within the network's limits.
- **Watching** (`getSpentOutputs()`): once any input is spent, the reserve can no longer be mined. Monero needs a key image poller for this; here it is a `gettxout` call per input. A spend is seen once it reaches the arbitrator's node, which takes a few seconds on the network.
- **Applying the penalty:** the arbitrator broadcasts the reserve transaction as-is with `sendRawTransaction()`.

The penalty outputs are a list of addresses and amounts, so where the penalty goes (Haveno burns it; a community float fund with a share for the arbitrator has been proposed) is a setting decided in step 4d, not part of the wallet code.

Unlike Monero, the reserve transaction shows the arbitrator which of the maker's addresses hold the funds and how much they hold in total.

## Ground rules

- Follow `AGENTS.md`: match existing style, run `checkstyleMain` and compilation for changed modules.
- Every change that touches funds, keys or signing needs review by a second developer before merging.
- Nothing ships to mainnet before a professional security audit.

## Files that use the Monero library

These 84 files import `monero.*` directly. Tick each one off as it is ported. Other files may use Monero types indirectly; the compiler will find those once the dependency is removed.

### Core: wallet and node connection (9 files)

- [ ] `core/src/main/java/haveno/core/xmr/Balances.java`
- [ ] `core/src/main/java/haveno/core/xmr/model/EncryptedConnectionList.java`
- [ ] `core/src/main/java/haveno/core/xmr/nodes/XmrNodes.java`
- [ ] `core/src/main/java/haveno/core/xmr/setup/MoneroWalletRpcManager.java`
- [ ] `core/src/main/java/haveno/core/xmr/wallet/WalletPasswordChange.java`
- [ ] `core/src/main/java/haveno/core/xmr/wallet/WalletPasswordRecovery.java`
- [ ] `core/src/main/java/haveno/core/xmr/wallet/WalletService.java`
- [ ] `core/src/main/java/haveno/core/xmr/wallet/XmrWalletBase.java`
- [ ] `core/src/main/java/haveno/core/xmr/wallet/XmrWalletService.java`

### Core: trade protocol (escrow steps) (14 files)

- [ ] `core/src/main/java/haveno/core/trade/HavenoUtils.java`
- [ ] `core/src/main/java/haveno/core/trade/Trade.java`
- [ ] `core/src/main/java/haveno/core/trade/TradeManager.java`
- [ ] `core/src/main/java/haveno/core/trade/protocol/ProcessModel.java`
- [ ] `core/src/main/java/haveno/core/trade/protocol/TradePeer.java`
- [ ] `core/src/main/java/haveno/core/trade/protocol/tasks/ArbitratorProcessDepositRequest.java`
- [ ] `core/src/main/java/haveno/core/trade/protocol/tasks/ArbitratorProcessReserveTx.java`
- [ ] `core/src/main/java/haveno/core/trade/protocol/tasks/BuyerPreparePaymentSentMessage.java`
- [ ] `core/src/main/java/haveno/core/trade/protocol/tasks/MakerRecreateReserveTx.java`
- [ ] `core/src/main/java/haveno/core/trade/protocol/tasks/MaybeSendSignContractRequest.java`
- [ ] `core/src/main/java/haveno/core/trade/protocol/tasks/ProcessInitMultisigRequest.java`
- [ ] `core/src/main/java/haveno/core/trade/protocol/tasks/ProcessSignContractRequest.java`
- [ ] `core/src/main/java/haveno/core/trade/protocol/tasks/SellerPreparePaymentReceivedMessage.java`
- [ ] `core/src/main/java/haveno/core/trade/protocol/tasks/TakerReserveTradeFunds.java`

### Core: offers (3 files)

- [ ] `core/src/main/java/haveno/core/offer/OfferBookService.java`
- [ ] `core/src/main/java/haveno/core/offer/OpenOfferManager.java`
- [ ] `core/src/main/java/haveno/core/offer/placeoffer/tasks/MakerReserveOfferFunds.java`

### Core: API (12 files)

- [ ] `core/src/main/java/haveno/core/api/CoreApi.java`
- [ ] `core/src/main/java/haveno/core/api/CoreWalletsService.java`
- [ ] `core/src/main/java/haveno/core/api/XmrConnectionListener.java`
- [ ] `core/src/main/java/haveno/core/api/XmrConnectionService.java`
- [ ] `core/src/main/java/haveno/core/api/XmrKeyImageListener.java`
- [ ] `core/src/main/java/haveno/core/api/XmrKeyImagePoller.java`
- [ ] `core/src/main/java/haveno/core/api/XmrLocalNode.java`
- [ ] `core/src/main/java/haveno/core/api/XmrLocalNodeListener.java`
- [ ] `core/src/main/java/haveno/core/api/model/XmrDestination.java`
- [ ] `core/src/main/java/haveno/core/api/model/XmrIncomingTransfer.java`
- [ ] `core/src/main/java/haveno/core/api/model/XmrOutgoingTransfer.java`
- [ ] `core/src/main/java/haveno/core/api/model/XmrTx.java`

### Core: other (3 files)

- [ ] `core/src/main/java/haveno/core/app/WalletAppSetup.java`
- [ ] `core/src/main/java/haveno/core/user/Preferences.java`
- [ ] `core/src/main/java/haveno/core/util/RecoverPassword.java`

### Desktop app screens (23 files)

- [ ] `desktop/src/main/java/haveno/desktop/components/TxIdTextField.java`
- [ ] `desktop/src/main/java/haveno/desktop/main/account/content/seedwords/SeedWordsView.java`
- [ ] `desktop/src/main/java/haveno/desktop/main/funds/deposit/DepositListItem.java`
- [ ] `desktop/src/main/java/haveno/desktop/main/funds/deposit/DepositView.java`
- [ ] `desktop/src/main/java/haveno/desktop/main/funds/transactions/DisplayedTransactions.java`
- [ ] `desktop/src/main/java/haveno/desktop/main/funds/transactions/DummyTransactionAwareTradable.java`
- [ ] `desktop/src/main/java/haveno/desktop/main/funds/transactions/TransactionAwareOpenOffer.java`
- [ ] `desktop/src/main/java/haveno/desktop/main/funds/transactions/TransactionAwareTradable.java`
- [ ] `desktop/src/main/java/haveno/desktop/main/funds/transactions/TransactionAwareTrade.java`
- [ ] `desktop/src/main/java/haveno/desktop/main/funds/transactions/TransactionListItemFactory.java`
- [ ] `desktop/src/main/java/haveno/desktop/main/funds/transactions/TransactionsListItem.java`
- [ ] `desktop/src/main/java/haveno/desktop/main/funds/transactions/TransactionsView.java`
- [ ] `desktop/src/main/java/haveno/desktop/main/funds/withdrawal/WithdrawalView.java`
- [ ] `desktop/src/main/java/haveno/desktop/main/offer/OfferViewUtil.java`
- [ ] `desktop/src/main/java/haveno/desktop/main/overlays/windows/DisputeSummaryWindow.java`
- [ ] `desktop/src/main/java/haveno/desktop/main/overlays/windows/TxDetailsWindow.java`
- [ ] `desktop/src/main/java/haveno/desktop/main/overlays/windows/TxHeroWindow.java`
- [ ] `desktop/src/main/java/haveno/desktop/main/overlays/windows/WalletPasswordWindow.java`
- [ ] `desktop/src/main/java/haveno/desktop/main/portfolio/pendingtrades/steps/TradeDepositView.java`
- [ ] `desktop/src/main/java/haveno/desktop/main/portfolio/pendingtrades/steps/TradeStepView.java`
- [ ] `desktop/src/main/java/haveno/desktop/main/settings/network/MoneroNetworkListItem.java`
- [ ] `desktop/src/main/java/haveno/desktop/main/settings/network/NetworkSettingsView.java`
- [ ] `desktop/src/main/java/haveno/desktop/util/GUIUtil.java`

### Daemon (headless server) (3 files)

- [ ] `daemon/src/main/java/haveno/daemon/grpc/GrpcWalletsService.java`
- [ ] `daemon/src/main/java/haveno/daemon/grpc/GrpcXmrConnectionService.java`
- [ ] `daemon/src/main/java/haveno/daemon/grpc/GrpcXmrNodeService.java`

### P2P networking (2 files)

- [ ] `p2p/src/main/java/haveno/network/Socks5ProxyProvider.java`
- [ ] `p2p/src/main/java/haveno/network/http/HttpClientImpl.java`

### Tests (15 files)

- [ ] `core/src/test/java/haveno/core/crypto/AbstractAccountTest.java`
- [ ] `core/src/test/java/haveno/core/crypto/AccountCreationTest.java`
- [ ] `core/src/test/java/haveno/core/crypto/EncryptionTest.java`
- [ ] `core/src/test/java/haveno/core/crypto/PasswordRecoveryTest.java`
- [ ] `core/src/test/java/haveno/core/crypto/SeedRestoreTest.java`
- [ ] `core/src/test/java/haveno/core/crypto/WalletRpcProcessTest.java`
- [ ] `core/src/test/java/haveno/core/offer/OfferTest.java`
- [ ] `core/src/test/java/haveno/core/offer/OpenOfferManagerTest.java`
- [ ] `core/src/test/java/haveno/core/trade/TradeTest.java`
- [ ] `core/src/test/java/haveno/core/user/PreferencesTest.java`
- [ ] `core/src/test/java/haveno/core/xmr/nodes/XmrNodesTest.java`
- [ ] `desktop/src/test/java/haveno/desktop/main/funds/transactions/DisplayedTransactionsTest.java`
- [ ] `desktop/src/test/java/haveno/desktop/main/funds/transactions/TransactionAwareTradableFactoryTest.java`
- [ ] `desktop/src/test/java/haveno/desktop/main/funds/transactions/TransactionAwareTradeTest.java`
- [ ] `desktop/src/test/java/haveno/desktop/main/overlays/OverlayTest.java`
