# BitcoinZ P2P Exchange — Design Document (Draft)

Dec 8, 2026 · @iheartshrooms

> This file is a copy of the project's working design draft. Discuss changes in the BitcoinZ Telegram or Discord, or open an issue or pull request.

## Summary

We will build an open-source, peer-to-peer trading app for BitcoinZ (BTCZ) by forking [Haveno](https://github.com/haveno-dex/haveno), an existing open-source exchange app for Monero, and replacing its Monero wallet layer with a BTCZ one.

Each user runs the app on their own computer. Traders lock coins in a 2-of-3 multisig escrow on the BTCZ blockchain, so no company, server or developer ever holds anyone's funds. Offers spread across a peer-to-peer network rather than a central order book.

Why fork instead of build: Haveno already solves the hard parts (trade screens, offer network, escrow flow, disputes). Starting from working, battle-tested code cuts years off the project and lowers the risk of losing user funds to new bugs.

This is a draft for the BTCZ community. Its purpose is to agree on the plan and recruit the developers who will build it.

## Design principles

Every design choice is checked against these six principles:

- **Non-custodial:** funds sit only in user wallets or in multisig escrow that the traders control. No developer, server or company can move them.
- **Privacy-focused:** no identity checks built into the protocol. Traffic runs over Tor.
- **Open source:** all code is public, under the same license as Haveno (AGPL-3.0).
- **Decentralized:** no single server is needed for trades to work. Anyone can run a seed node.
- **Trust-minimized:** the blockchain and cryptography enforce the rules wherever possible. People are trusted only in disputes.
- **Permissionless:** anyone can trade or contribute without the project's approval.

### What the project will never do

- Hold, control or have keys to user funds.
- Let any one person, developer or not, decide alone how trade fees are spent.
- Process fiat payments. Traders pay each other directly.
- Run the only network, appoint arbitrators, or keep a kill switch or forced-update mechanism.
- Market the software as a way to avoid laws or KYC.

## Approach

The project runs in two phases, the simpler and safer one first.

**Phase 1: crypto-for-crypto atomic swaps.** BTCZ trades against coins like BTC or LTC through an atomic swap, which either completes for both sides or not at all. No arbitrators, no fiat, nothing to dispute. The fastest route is to get BTCZ added to an existing atomic-swap wallet, such as the Komodo/Gleec wallet. BTCZ was previously listed on Komodo's older BarterDEX, so the groundwork may already exist.

**Phase 2: BTCZ trades on a Haveno fork.** This is the main build. Buyers and sellers agree on a trade, the seller's BTCZ goes into multisig escrow, the buyer pays the seller directly (bank transfer, cash by mail, another crypto and so on), and the escrow releases once payment is confirmed. Built-in atomic swaps then let the app lock and check the other coin too, which becomes the recommended way to trade BTCZ for other crypto.

### Why Haveno and not Bisq

|  | Haveno | Bisq |
| --- | --- | --- |
| Escrow model | 2-of-3 multisig, no time locks needed | 2-of-2 multisig plus time-locked transactions |
| Built for | A privacy coin (Monero) | Bitcoin |
| Wallet layer | Isolated Monero wallet, replaceable | Tied closely to bitcoinj, a Bitcoin-only library |
| Fit for BTCZ | Strong: BTCZ supports multisig today | Weaker: needs time-lock support and a Zcash-format transaction library |

Haveno's escrow needs only multisig, which BTCZ already supports. Bisq's approach would also need confirmed time-lock support and a rewrite of its Bitcoin-specific wallet code.

### Crypto-for-crypto trades inside ExchangeZ

Every ExchangeZ trade has BTCZ on one side. Other coins are added only to make BTCZ trades easier and safer: the goal is for the app to lock and check the other coin as well, so nothing has to happen on a third-party platform. Built-in atomic swaps are the recommended way to trade BTCZ for BTC, LTC and similar coins, and escrow on both chains is the way to trade BTCZ for Monero. Until those are built, crypto is a payment method in the normal escrow, where the escrow never sees the other coin and relies on the seller confirming, with the arbitrator as backstop.

| Option | How it works | Trust needed | Work for ExchangeZ |
| --- | --- | --- | --- |
| Crypto as a payment method in the escrow | Seller's BTCZ is in 2-of-3 escrow; buyer sends BTC or LTC from their own wallet; seller confirms; disputes use the other chain's transaction ID as evidence | Seller confirms honestly; arbitrator in disputes | Small: Haveno already supports crypto payment methods |
| BTCZ on an existing swap wallet (Phase 1) | Komodo/Gleec wallet runs the atomic swap | None: both chains enforce it | None in this codebase: needs the Komodo/Gleec team to list BTCZ |
| Atomic swaps built into ExchangeZ | Coins on both chains locked by a hash lock (claimed by revealing a secret) and a time lock (refunded after a deadline) | None: both chains enforce it | Large: new trade flow, wallets for other chains, own signing code. Recommended for BTC, LTC and similar coins |
| 2-of-3 escrow on both chains | Each trader locks their coin in a multisig escrow on their own chain | Arbitrator holds keys on both sides | Medium: reuses Haveno's Monero escrow and the BTCZ escrow. The way to trade BTCZ for Monero, which cannot do hash-lock swaps |

BTCZ has what built-in atomic swaps need: its script engine supports `OP_SHA256`, `OP_HASH160`, `OP_IF` and `OP_CHECKLOCKTIMEVERIFY` (`src/script/interpreter.cpp` in [btcz/bitcoinz](https://github.com/btcz/bitcoinz)). Refunds must use absolute block heights or times, since BTCZ has no `OP_CHECKSEQUENCEVERIFY`. BTC and LTC support the same scripts.

What built-in swaps would take:

- **Wallets for other chains:** a Bitcoin and a Litecoin wallet connection beside the BTCZ node.
- **Own signing code:** `bitcoinzd` signs escrow payouts, but cannot sign a swap claim that reveals the secret. ExchangeZ would need Zcash-style transaction signing (ZIP 243) in Java, which is security-critical.
- **A new trade flow:** swap steps, deadlines and refunds, separate from Haveno's escrow. The offer network and screens can be reused.
- **Protection against walk-aways:** whoever starts a swap can wait and abandon it if the price moves, then take a refund. Short deadlines and deposits limit this.
- **Monero:** Monero cannot do hash-lock swaps. BTCZ ⇄ XMR uses escrow on both chains instead, reusing Haveno's Monero escrow code.

Order of work: crypto as a payment method comes with the escrow trade protocol, so crypto trades work as soon as escrow trading does. Built-in atomic swaps for BTC and LTC come straight after, ahead of the remaining cleanup work, because they reuse the offers, deposits and chain-watching built for escrow trades. BTCZ ⇄ XMR escrow on both chains follows. The Komodo/Gleec listing runs alongside throughout.

### Other coins in BTCZ trades

Other coins appear in ExchangeZ only as the other side of a BTCZ trade. Treating Monero as a second main coin, tradeable for cash like BTCZ, is a bonus only if it turns out to be easy.

- **Each coin has its own units.** Amount decimals and price precision are set per coin (stage 4d), which the other coin in a swap or escrow also needs: BTC has 8 decimals, XMR 12.
- **Monero code is kept.** BTCZ ⇄ XMR escrow on both chains reuses Haveno's Monero escrow, so the Monero code is set aside rather than deleted.
- **More bitcoind-style coins are cheap.** BTC, LTC, DOGE and ZEC use the same kind of node connection as BTCZ, so once swaps work, adding one of them is mostly configuration and testing.

## Architecture

Most of the app is reused from Haveno. The main new work is the BTCZ wallet layer, plus adapting the trade protocol's escrow steps.

```mermaid
flowchart LR
    subgraph computer["One trader's computer"]
        direction TB
        screens["App screens (kept from Haveno)<br/>Browse offers, manage trades, open disputes"]
        protocol["Trade protocol (adapted)<br/>Escrow steps rewritten for BTCZ 2-of-3 multisig"]
        p2p["P2P network over Tor (kept from Haveno)<br/>Shares offers and trade messages, no central server"]
        wallet["BTCZ wallet layer (new)<br/>Replaces the Monero wallet; talks to a BTCZ node"]
        screens --- protocol --- p2p --- wallet
    end
    peers["Other traders and arbitrators<br/>Plus seed nodes, all reached over Tor"]
    chain["BTCZ node and blockchain<br/>Holds funds in 2-of-3 multisig escrow"]
    p2p <--> peers
    wallet <--> chain
    style wallet stroke-width:3px
```

Each trader runs the full app and their own BTCZ node (or a trusted light-wallet server). Nothing in the picture is a central server run by the project.

## Trade protocol

Each trade locks funds in a 2-of-3 multisig address on BTCZ's transparent (t-address) layer. The buyer, the seller and a randomly assigned arbitrator each hold one key. Any two keys can move the funds; no single key can.

1. **Offer.** A maker posts an offer to buy or sell BTCZ: amount, price, payment method and the security deposit required.
2. **Take.** A taker accepts. The network assigns an arbitrator at random from the registered pool. Neither trader chooses.
3. **Lock.** The seller deposits the BTCZ being sold plus a security deposit. The buyer deposits a security deposit. All of it goes into the multisig address, and the trade waits for confirmations.
4. **Pay.** The buyer sends payment directly to the seller, outside the app, and marks it as sent.
5. **Release.** The seller confirms the payment arrived. Buyer and seller sign together: the buyer gets the BTCZ, and both get their deposits back.
6. **Timeout or dispute.** If the trade isn't finished within the payment method's time window, either side can open a dispute. The arbitrator reviews the evidence and signs a payout with the honest party.

### BTCZ-specific changes

- Escrow uses P2SH multisig on t-addresses, because shielded z-addresses don't support scripts. Users move funds out of shielded addresses to trade and back in afterwards.
- Confirmation counts, fees and trade time windows need values tuned to BTCZ's block time.
- Haveno's Monero multisig steps are replaced by standard Bitcoin-style multisig, which is simpler: create the address, fund it, and co-sign a spending transaction.

## Arbitration and abuse prevention

The weak point of 2-of-3 escrow is collusion: a dishonest arbitrator and one trader together hold two keys. These measures make that unlikely and costly:

| Risk | Protection |
| --- | --- |
| Arbitrator colludes with a trader | Random assignment; arbitrators post a bond they lose if caught; public track record |
| Buyer falsely claims they paid | Seller never releases until payment arrives; buyer's security deposit is forfeited in disputes |
| Payment reversed after release (chargeback) | Only allow payment methods that are hard to reverse; lower limits on riskier methods |
| New account scams | Low trade limits for new accounts, rising with completed trades |
| Arbitrator disappears | Arbitrators can be replaced; time-locked refund path as a later upgrade if BTCZ supports it |

Arbitrators are independent community members, not the developers. How they join the pool, who verifies their bonds and how bad actors are removed is the biggest open design question (see Governance).

## Privacy

Trades are private at the network level but visible on-chain while in escrow.

- **Network:** all app traffic runs over Tor, as in Haveno. No accounts, emails or phone numbers.
- **On-chain:** escrow transactions use transparent addresses, so amounts and addresses are public during a trade. Users should shield coins before and after trading, and the app should make this easy (one-click shield after a trade completes).
- **Payment details:** fiat payment info is shared only between the two traders, encrypted, and with the arbitrator only if a dispute opens.
- **Future work:** research whether a shielded escrow method becomes possible as Zcash's protocol evolves.

## Governance and legal posture

The developers publish code; independent operators run networks. This separation is the core of the legal design, following Haveno's own model: its project publishes the code and doesn't operate or endorse any live network.

| Role | Who | What they control |
| --- | --- | --- |
| Developers | Open-source contributors | The code only. No keys, no fees, no network admin rights |
| Network operators | Independent groups | Seed nodes and arbitrator registration for their own network |
| Arbitrators | Independent, bonded individuals | One key per assigned trade, used only in disputes |
| Traders | Anyone | Their own funds and keys |

### Rules for the developers

- No developer holds escrow keys, acts as an arbitrator, or runs or administers a live network.
- Trade fees that go to the community float fund are spent only by transfer to the BTCZ community funds or with a BTCZ community vote, and every payment is published. Whether the fund may pay for ExchangeZ development is still open (see Open questions).
- No kill switch or forced updates.
- Public messaging describes a privacy-respecting, non-custodial trading tool, never a way to evade laws.

### Legal status

US law on non-custodial developers is unsettled. Federal protections for developers were proposed in the Blockchain Regulatory Certainty Act, but it has not become law. The project lead should get advice from a crypto-focused lawyer before any public mainnet release. Nothing in this document is legal advice.

## Roadmap

The build moves through four steps, and each gate must pass before the next step starts. Dates will be set once developers have joined.

```mermaid
flowchart LR
    subgraph phase2["Phase 2: the Haveno fork"]
        direction LR
        s1["1. Prove escrow<br/>Test 2-of-3 multisig on BTCZ testnet<br/>Check time locks"]
        s2["2. Build<br/>Fork Haveno<br/>BTCZ wallet layer<br/>Test trades and disputes on testnet"]
        s3["3. Harden<br/>Security audit<br/>Lawyer review<br/>Public testnet beta"]
        s4["4. Release<br/>Publish v1.0 code<br/>Independent groups run the networks"]
        s1 -->|"Gate: escrow works on testnet"| s2
        s2 -->|"Gate: full trade and dispute pass"| s3
        s3 -->|"Gate: audit passed, legal review done"| s4
    end
    p1["Phase 1, in parallel: atomic swaps<br/>Ask Komodo/Gleec to list BTCZ; little new code"]
```

Built-in atomic swaps for BTC and LTC are built straight after escrow trading works on testnet, and pass the same security audit before mainnet. BTCZ ⇄ XMR escrow on both chains follows. Phase 1 (a swap wallet that already exists listing BTCZ) runs alongside and can give the community non-custodial trading early.

## Roles needed

The project needs four kinds of help:

| Role | Skills | What they do |
| --- | --- | --- |
| Core developer (1 to 2) | Java, Gradle; Bisq or Haveno experience is a big plus | Port Haveno, replace the wallet layer, maintain the fork |
| BTCZ integration developer | BTCZ/Zcash node, RPC, transaction formats | Build the wallet connection and multisig transaction handling |
| Testers | None needed beyond care | Run test trades on testnet, report bugs |
| Security auditor | Professional wallet or protocol auditing | Review escrow and wallet code before mainnet (paid) |

AI coding assistants will draft code, documentation and tests to speed up the work. Every change touching funds or keys is reviewed by a human developer before merging.

To get involved, reply in the BitcoinZ Telegram or Discord.

## Open questions

- [x] Does BTCZ's script engine support time locks? Answered: yes. BTCZ enforces CHECKLOCKTIMEVERIFY at the consensus level (src/main.cpp in the btcz/bitcoinz repo). It does not have CHECKSEQUENCEVERIFY, so time locks must use absolute block heights or times.
- [ ] Will the Komodo/Gleec team add BTCZ to their atomic-swap wallet?
- [ ] How are arbitrators admitted, bonded and removed, and who verifies the bonds?
- [ ] Which payment methods are allowed at launch?
- [ ] How many confirmations should escrow wait for, given BTCZ's block time?
- [ ] Who will be the first independent network operator?
- [ ] How is development funded: donations, community grants, or the community float fund by community vote?
- [ ] Should every escrow include a time-locked refund, signed by both traders when the escrow is funded, so funds are never stuck if a trader disappears and the arbitrator's key is lost? BTCZ supports CHECKLOCKTIMEVERIFY. How long should the wait be?
- [ ] How are deposits checked and broadcast so neither trader can fund late, short or out of order? Haveno has the arbitrator check both deposits and broadcast them together. What refund applies if a trader cancels their deposit after handing it over?
- [ ] How are escrow keys, especially arbitrators', protected and backed up, given that BTCZ node wallet encryption is experimental and off by default?
- [ ] Is a full BTCZ node required for version 1, or is there a safe light-wallet option? The current wallet code needs a full node, and light-wallet servers can see which addresses a user watches.
- [ ] How does a trade recover when a block with its deposits or payout is undone (reorg)? On regtest, deposits from an undone block had to be re-sent.
- [ ] How large must an arbitrator's bond be compared with the trades they handle, and should each trade's size be capped by the bond?
- [ ] What evidence rules do arbitrators follow, including partial payments, payments from someone else's account and missing payment references?
- [ ] How are users told that escrow amounts are public on-chain and that trades on a small chain may be linkable?
- [ ] What protects the offer network from spam and attacks while it has few nodes?
- [x] Which coins come first in built-in swaps, and how long are the swap deadlines and refund times? Answered: BTC and LTC; the first lock (the other coin) refunds after 12 hours and the BTCZ lock after 6 hours. Walk-aways are covered by security deposits in a 2-of-3 escrow, in BTCZ or the other coin as each trader chooses (PORTING.md, step 6).
- [ ] Can the community float fund, which is fed by trade fees and spent by community vote, pay for ExchangeZ development without weakening the developers' legal position? Ask a crypto lawyer before mainnet.
