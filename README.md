# ExchangeZ

ExchangeZ is an open-source, peer-to-peer platform for trading [BitcoinZ (BTCZ)](https://getbtcz.com) for fiat currencies or other cryptocurrencies, without a central exchange.

> [!warning]
> ExchangeZ is in early development and **does not work yet**. It is being ported from Haveno, which trades Monero. Do not use it with real funds.

## How it works

- **Peer-to-peer:** traders deal directly with each other. There is no company in the middle.
- **Non-custodial:** each trade locks BTCZ in a 2-of-3 multisig escrow on the BitcoinZ blockchain. The buyer, the seller and a randomly assigned arbitrator each hold one key, and any two are needed to move the funds.
- **Private:** all app traffic is routed through Tor. There are no accounts and no identity checks built into the software.
- **No token:** trades are secured by BTCZ itself.

## Project structure

The developers of this repository publish code only. They do not run a trading network, hold escrow keys, act as arbitrators or receive trading fees. Independent groups run networks using this software.

## Status

| Step | Status |
| --- | --- |
| 1. Fork Haveno and map the port | In progress |
| 2. BTCZ wallet layer | In progress |
| 3. BTCZ multisig escrow in the trade protocol | Not started |
| 4. Screens and settings | Not started |
| 5. Test trades and disputes on BTCZ testnet | Not started |
| Security audit and legal review | Not started |

See [DESIGN.md](DESIGN.md) for the design (how trades, escrow, arbitration and governance work) and [PORTING.md](PORTING.md) for the technical plan and the list of files that need to change.

## Contributing

Help is welcome, especially from Java developers and people who know the BitcoinZ node. Start with [DESIGN.md](DESIGN.md) and [PORTING.md](PORTING.md), then reach out in the BitcoinZ community Telegram or Discord.

## Credits and license

ExchangeZ is a fork of [Haveno](https://github.com/haveno-dex/haveno), which is itself a fork of [Bisq](https://github.com/bisq-network/bisq). Thanks to both projects and their contributors.

ExchangeZ is licensed under the [GNU Affero General Public License v3.0](LICENSE), the same license as Haveno.
