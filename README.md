# ExchangeZ

ExchangeZ is an open-source, peer-to-peer platform for trading [BitcoinZ (BTCZ)](https://getbtcz.com) for fiat currencies or other cryptocurrencies, without a central exchange.

> [!warning]
> **ExchangeZ 0.1.0 is a preview and has not been fully tested.** Try it first in practice mode (pretend coins and robot traders on your own computer). If you use real coins, use only small amounts you can afford to lose, and report problems on [GitHub](https://github.com/iheartshrooms/ExchangeZ/issues), [Telegram](https://t.me/bitcoinzcommunity) or [Discord](https://discord.gg/K59mxyf). No independent security review has been done yet.

## How it works

- **Peer-to-peer:** traders deal directly with each other. There is no company in the middle.
- **Non-custodial:** each trade locks BTCZ in a 2-of-3 multisig escrow on the BitcoinZ blockchain. The buyer, the seller and a randomly assigned arbitrator each hold one key, and any two are needed to move the funds.
- **Private:** all app traffic is routed through Tor. There are no accounts and no identity checks built into the software.
- **No token:** trades are secured by BTCZ itself.

## Project structure

The developers of this repository publish code only. They do not run a trading network, hold escrow keys, act as arbitrators or receive trading fees. Independent groups run networks using this software.

## Status

- **Working, in preview:** trading BTCZ for money (2-of-3 escrow, disputes with an arbitrator), atomic swaps with Bitcoin and Litecoin, the BitcoinZ node run by the app, practice mode, trade alerts by Telegram or Discord, updates inside the app, and installers for Windows, Linux and Mac.
- **Not tested yet:** complete trades on the live network, the Mac installer on a real Mac, and a whole trade on a pruned BitcoinZ node.
- **Still to do:** BTCZ ⇄ Monero trades, offers with several payment methods, swaps without your own Bitcoin or Litecoin node, swap watchers, automatic confirmation of Bitcoin and Litecoin payments, an independent security and legal review, and a phone app (after 1.0).

The [ExchangeZ guide](https://iheartshrooms.github.io/ExchangeZ/) explains how to use it. See [DESIGN.md](DESIGN.md) for the design (how trades, escrow, arbitration and governance work) and [PORTING.md](PORTING.md) for the technical plan and the list of files that need to change.

## Contributing

Help is welcome, especially from Java developers and people who know the BitcoinZ node. Start with [DESIGN.md](DESIGN.md) and [PORTING.md](PORTING.md), then reach out in the BitcoinZ community Telegram or Discord.

## Credits and license

ExchangeZ is a fork of [Haveno](https://github.com/haveno-dex/haveno), which is itself a fork of [Bisq](https://github.com/bisq-network/bisq). Thanks to both projects and their contributors.

ExchangeZ is licensed under the [GNU Affero General Public License v3.0](LICENSE), the same license as Haveno.
