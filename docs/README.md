# ExchangeZ documentation

For people using ExchangeZ, the [ExchangeZ guide](https://iheartshrooms.github.io/ExchangeZ/) is the place to start. These documents are for developers and for the people who make releases.

## ExchangeZ

- [CONTRIBUTING.md](CONTRIBUTING.md) - how to help: testing, translations, the guide and code
- [network-keys.md](network-keys.md) - the live network's keys (notices, filter, arbitrator registration): making them, adding them, approving arbitrators
- [seed-nodes.md](seed-nodes.md) - running an ExchangeZ seed node on a small Linux server (`seednode/exchangez/install.sh`), backing up its address, updating it, adding it to the app
- [releasing.md](releasing.md) - how a release is made and signed, and the checklist before each release
- [prerelease-review.md](prerelease-review.md) - the review before 0.1.0: what was found and what was done about it
- [../DESIGN.md](../DESIGN.md) - the design: trades, escrow, arbitration, privacy and governance
- [../PORTING.md](../PORTING.md) - the plan: work still to do, in order. How ExchangeZ was ported from Haveno, step by step with the decisions made, is in [PORTING.md as of 0.2.1](https://github.com/iheartshrooms/ExchangeZ/blob/v0.2.1/PORTING.md)
- [../SECURITY.md](../SECURITY.md) - how to report a security problem privately
- [../desktop/package/README.md](../desktop/package/README.md) - building the installers yourself

## From Haveno

Kept for developers; each starts with a note on how far it applies to ExchangeZ.

- [developer-guide.md](developer-guide.md) - Haveno's developer guide
- [installing.md](installing.md) - running a local Haveno network on Monero's test networks
- [trade-protocol.md](trade_protocol/trade-protocol.md) - Haveno's trade protocol, which ExchangeZ's follows with BitcoinZ escrow
- [import-haveno.md](import-haveno.md) - importing the project into Eclipse or IntelliJ IDEA
- [data-stores.md](data-stores.md) - updating the data stores
- [tor-upgrade.md](tor-upgrade.md) - upgrading the Tor libraries
- [external-tor-usage.md](external-tor-usage.md) - using a Tor you run yourself
- [password-recovery.md](password-recovery.md) - recovering from an interrupted password change
- [deployment-guide.md](deployment-guide.md) and [create-mainnet.md](create-mainnet.md) - running a Haveno network on Monero; an ExchangeZ version comes with launch infrastructure (PORTING.md step 23)

Haveno's bounty program, Flatpak notes and user guide were removed: ExchangeZ has no bounty program or Flatpak, and the ExchangeZ guide replaces the user guide.
