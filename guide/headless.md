# Running ExchangeZ without a screen

ExchangeZ can run without its window, controlled by another program through its API or from a command line. This is for people who want a program to trade for them: a bot, a market maker, or a service that connects to ExchangeZ. **Most people never need this page:** the normal app does everything.

Everything here works on the real network the same way as in the app. The same rules, fees, security deposits and arbitrators apply, and the program holds its own wallets, just like the app.

## What you need

- **Java 21.** The app comes with its own Java, but the version without a screen doesn't. Any Java 21 works, for example Temurin from adoptium.net.
- **The ExchangeZ daemon file** from the [releases page](https://github.com/iheartshrooms/ExchangeZ/releases): `daemon-windows.jar` for Windows, or `daemon-linux-x86_64.jar` for Linux. Each has a `.SHA-256` file next to it, so you can check the download.
- **A BitcoinZ node.** Either:
    - the `bitcoinzd` program installed with the ExchangeZ app, which ExchangeZ runs for you when you point to it with `--btczNodeBinary`; on Windows it's in the `bitcoinz` folder where the app is installed (unless you chose another folder when installing, `ExchangeZ` in your `AppData\Local` folder), or
    - a BitcoinZ node you run yourself (version 2.3.1 or later), given with `--btczNodePort`, `--btczNodeUsername` and `--btczNodePassword` (its `rpcport`, `rpcuser` and `rpcpassword`).
- **For swaps in Bitcoin or Litecoin:** public servers (nothing to install), or a node, exactly as in the app's **Settings → Network info**. See [Atomic swaps](swaps.md).

## Starting it

On Windows, in PowerShell (one line, shown on several for easier reading):

```
java -jar daemon-windows.jar --appName=ExchangeZ-Bot
    --apiPassword=choose-a-long-password
    --btczNodeBinary="$env:LOCALAPPDATA\ExchangeZ\bitcoinz\bitcoinzd.exe"
    --btcSwapNode=public --ltcSwapNode=public
```

- **`--appName`** gives this copy its own data folder (here `ExchangeZ-Bot`), so it never mixes with the app you use yourself. It holds its wallets: back the folder up, and never run two copies on the same one.
- **`--apiPassword`** protects the API: anyone who can reach it with the password can spend this copy's coins. The API listens on port 9998 on this computer only (`--apiPort` changes it). Don't open the port to the internet.
- **`--btcSwapNode` and `--ltcSwapNode`** choose how swaps reach Bitcoin and Litecoin: `public` (public servers), `run` (a pruned node ExchangeZ runs for you), `own` (your node, with `--btcNodePort`, `--btcNodeUsername` and `--btcNodePassword`), or `none`.

The first start takes as long as in the app: the BitcoinZ node has to catch up with the chain first.

## Controlling it

- **The API** uses gRPC. Its full description is [`proto/src/main/proto/grpc.proto`](https://github.com/iheartshrooms/ExchangeZ/blob/master/proto/src/main/proto/grpc.proto), from which gRPC makes a client for most programming languages. It's the same API as Haveno's, so Haveno's tools and examples mostly apply.
- **The command line tool** (`haveno-cli`) calls the API for you. For now it comes only with the source code: with Java 21, run `./gradlew :cli:installDist` in a copy of the [ExchangeZ code](https://github.com/iheartshrooms/ExchangeZ), then `./haveno-cli --password=choose-a-long-password getversion`. Each command has `--help`.

## A swap from start to finish

These are the commands of a whole swap, tested in practice mode (BTCZ and Bitcoin here; Litecoin works the same with `LTC`):

1. **Check the balances:** `getcoinbalance` for BTCZ, `getcoinbalance --coin=BTC` for Bitcoin. `getcoinaddress` (with `--coin`) gives an address to fund the wallet.
2. **The swap accounts are ready:** ExchangeZ makes an "Atomic swap using BTC" and an "Atomic swap using LTC" account by itself. `getpaymentaccts` lists them with their ids.
3. **Find an offer:** `getoffers --direction=sell --currency-code=BTC` lists offers to sell BTCZ for Bitcoin (`buy` for the other way).
4. **Take it:** `takeoffer --offer-id=<id> --offer-hash=<hash> --payment-account-id=<swap account id>`. The hash comes from the same `getoffers` row, so an offer whose terms changed since you looked isn't taken.
5. **Or post your own offer:** `createoffer --payment-account-id=<swap account id> --direction=sell --currency-code=BTC --amount=100000 --market-price-margin=0 --security-deposit=0.15`. `getmyoffers` lists it and `canceloffer --offer-id=<id>` takes it down.
6. **Wait.** Nothing else is needed: ExchangeZ locks, waits for confirmations, claims and pays the security deposits back by itself, as in the app. `gettrades --category=open` and `gettrade --trade-id=<id>` show the trade.
7. **Finish it:** once the deposits are paid back, `completetrade --trade-id=<id>` moves the trade to the closed ones (`gettrades --category=closed`).

## What a program that trades must know

- **Keep it running until every swap is done.** A swap only moves forward while ExchangeZ runs, and the seller of BTCZ has a deadline to claim the other coin once the buyer has claimed the BTCZ. An ExchangeZ that is off past that deadline can lose the coins it was owed. [Atomic swaps](swaps.md) explains the deadlines.
- **Disputes need people.** A program can open one (`opendispute`), but an arbitrator decides it, and answers may be needed.
- **Try it in practice mode first,** in the app, to see how a swap goes step by step.
- **Payment accounts other than swaps:** `getpaymentacctform --payment-method-id=<id>` saves a form to fill in, and `createpaymentacct --payment-account-form=<file>` makes the account from it.
