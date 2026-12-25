# ExchangeZ

ExchangeZ is an open-source, peer-to-peer platform for trading [BitcoinZ (BTCZ)](https://getbtcz.com) for fiat currencies or other cryptocurrencies, without a central exchange.

> [!warning]
> **ExchangeZ is a preview for practice mode, and has not been fully tested.** The live network, for trading real coins, isn't running yet: it needs its own seed nodes and arbitrators, which come with version 0.2 and will be announced in the BitcoinZ community. Until then, use practice mode (pretend coins and robot traders on your own computer), and report problems on [GitHub](https://github.com/iheartshrooms/ExchangeZ/issues), [Telegram](https://t.me/bitcoinzcommunity) or [Discord](https://discord.gg/K59mxyf). No independent security review has been done yet.

## How it works

- **Peer-to-peer:** traders deal directly with each other. There is no company in the middle.
- **Non-custodial:** each trade locks BTCZ in a 2-of-3 multisig escrow on the BitcoinZ blockchain. The buyer, the seller and a randomly assigned arbitrator each hold one key, and any two are needed to move the funds.
- **Private:** all app traffic is routed through Tor. There are no accounts and no identity checks built into the software.
- **No token:** trades are secured by BTCZ itself.

## Project structure

The developers of this repository publish code only. They do not run a trading network, hold escrow keys, act as arbitrators or receive trading fees. Independent groups run networks using this software.

## Status

- **Working, in preview:** trading BTCZ for money (2-of-3 escrow, disputes with an arbitrator), atomic swaps with Bitcoin and Litecoin, the BitcoinZ node run by the app, practice mode, trade alerts by Telegram or Discord, updates inside the app, and installers for Windows, Linux and Mac.
- **Not running yet:** the live network (seed nodes, the network's keys and the first arbitrators), planned for 0.2.
- **Not tested yet:** complete trades on the live network, the Mac installer on a real Mac, and a whole trade on a pruned BitcoinZ node.
- **Still to do:** BTCZ ⇄ Monero trades, offers with several payment methods, swaps without your own Bitcoin or Litecoin node, swap watchers, automatic confirmation of Bitcoin and Litecoin payments, an independent security and legal review, and a phone app (after 1.0).

## Download and install

Installers for Windows, macOS (Apple Silicon and Intel) and Linux (`.deb`, `.rpm` and AppImage) are on the [releases page](https://github.com/iheartshrooms/ExchangeZ/releases). Each one comes with a signature (`.asc`) so you can check it was made by the ExchangeZ release key. The guide's [Getting started](https://iheartshrooms.github.io/ExchangeZ/getting-started.html) page says which file to choose, how to install it and how to check the signature.

The installer includes everything ExchangeZ needs, including the BitcoinZ node, which the app runs for you. Your first start downloads the BitcoinZ blockchain, which takes a while.

## The guide

The [ExchangeZ guide](https://iheartshrooms.github.io/ExchangeZ/) explains everything in plain words: getting started, practice mode, buying and selling, atomic swaps, payment methods, fees, disputes, trade alerts, staying safe and being an arbitrator. The app's help links open it too.

## Building from source

You need [Java 21](https://adoptium.net/) (a JDK), `git` and `make`. Then:

```
git clone https://github.com/iheartshrooms/ExchangeZ.git
cd ExchangeZ
make skip-tests
./haveno-desktop
```

`make` builds and runs every test; `make skip-tests` builds faster without them. The app needs a BitcoinZ node program (`bitcoinzd`, from [BitcoinZ's releases](https://github.com/btcz/bitcoinz/releases)): installers include one, and a build from source is told where it is with `--btczNodeBinary=/path/to/bitcoinzd`. Start with `--practice=true` to try practice mode.

The developer documents are in [docs/](docs/README.md). [DESIGN.md](DESIGN.md) describes the design (how trades, escrow, arbitration and governance work) and [PORTING.md](PORTING.md) records how ExchangeZ was ported from Haveno, step by step, with every decision made along the way.

## Reporting problems

- **Bugs and questions:** open an [issue on GitHub](https://github.com/iheartshrooms/ExchangeZ/issues), or ask in the BitcoinZ community on [Telegram](https://t.me/bitcoinzcommunity) or [Discord](https://discord.gg/K59mxyf).
- **Security problems** (anything that could put coins or privacy at risk): please report them privately, never in public. [SECURITY.md](SECURITY.md) explains how.

Never share your wallet files, private keys or passwords with anyone, including people offering help.

## Contributing

Help is welcome: code, testing, translations and the guide. See [CONTRIBUTING.md](docs/CONTRIBUTING.md).

## Credits and license

ExchangeZ is a fork of [Haveno](https://github.com/haveno-dex/haveno), which is itself a fork of [Bisq](https://github.com/bisq-network/bisq). Thanks to both projects and their contributors.

ExchangeZ is licensed under the [GNU Affero General Public License v3.0](LICENSE), the same license as Haveno and Bisq.
