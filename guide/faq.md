# FAQ

## Is ExchangeZ a company? Who runs it?

No. ExchangeZ is free, open-source software for the BitcoinZ community. There's no company and no central server holding coins. Trades run directly between the two traders' apps, with a community arbitrator holding the third escrow key. Fees go to arbitrators and the community float fund. See [Fees and trade bonds](fees.md).

## Do I need to prove who I am?

No. ExchangeZ has no sign-up and no identity checks. But a money (fiat) payment shares some personal details with your trade partner, like your name. See [What your trade partner sees](payment-methods.md#what-your-trade-partner-sees).

## Will my trade partner see my name?

For most money (fiat) payment methods, yes, once the trade starts. They need it to pay you or check your payment. Atomic swaps and other crypto share nothing personal. See [Payment methods and privacy](payment-methods.md).

## Can ExchangeZ or the arbitrator take my coins?

No one can move escrow coins alone. The escrow needs two of three keys: yours, your trade partner's and the arbitrator's. An honest trade is paid out by the two traders. The arbitrator only signs a payout in a dispute, together with one of the traders.

## Can I keep my coins in my usual wallet, like Coinomi?

Not while you trade. ExchangeZ needs its own wallet (your node's wallet) to lock coins in a trade's escrow. Send coins from your usual wallet to ExchangeZ when you want to trade, and back afterwards. For atomic swaps, you can have claimed coins sent straight to your own address. See [Getting your coins out faster](swaps.md#getting-your-coins-out-faster).

## Why does my wallet show a new address every time?

For privacy. Every address it has shown you stays yours and never expires. Your balance is all of them added up.

## Why can't I pay right away after taking an offer?

The coins first have to be safely in the escrow. ExchangeZ shows the payment details after 10 BitcoinZ confirmations, about 25 minutes. See [Wait for the escrow](buying.md#3-wait-for-the-escrow).

## The fee says more than 1.5%. Why?

Both trade fees together are at least $0.05 per trade. On a very small trade, that minimum is a large percentage. See [Fees and trade bonds](fees.md).

## What happens if I close ExchangeZ during a trade?

Nothing is lost: the coins stay in the escrow, and the trade continues when you start ExchangeZ again. But your trade partner may be waiting for you, and deadlines keep running. Keep ExchangeZ running until your trades are done. Your offers are hidden while it's closed.

## What happens if my trade partner disappears?

Wait for the deadline, then open a dispute. The arbitrator can give you their trade bond. See [Disputes](disputes.md).

## I sent coins to an escrow address by mistake. Can I get them back?

While the trade is open, open a dispute: the arbitrator can return extra coins in the escrow. After the trade is over, they can't be recovered. That's why the app hides escrow addresses.

## Someone in chat asked me to send coins to an address. Should I?

**No.** Nobody will ever ask you to send coins anywhere. The app moves trade coins by itself. It's a scam. See [Staying safe](safety.md).

## Can I trade BTCZ for Monero (XMR)?

Yes, with XMR as the payment method: your trade partner sends XMR by hand, like any other crypto. Trades with the XMR locked in escrow too are planned.

## What happens to my offers when BitcoinZ has a network upgrade?

Nothing you need to do. A network upgrade changes how BitcoinZ transactions are signed, so ExchangeZ signs your offer's reserved funds again when the upgrade arrives and sends the offer back to its arbitrator. Your offer may disappear from the offer list for a moment while that happens. Keep ExchangeZ open around an upgrade so this can happen; if it was closed, it happens when you start it again.

## Can I use ExchangeZ in my language?

Yes, but for now only English is fully up to date. The other languages came with the app ExchangeZ was built from: some of their texts still describe that app, and newer ones are in English. That's why ExchangeZ starts in English and marks the others "(partly translated)" under **Settings → Preferences → Language**. If anything is unclear in another language, switch back to English. If you'd like to help translate, see [Contributing](https://github.com/iheartshrooms/ExchangeZ/blob/master/docs/CONTRIBUTING.md#translations).

## Can I use a public node for Bitcoin and Litecoin instead of downloading them?

Yes, from version 0.3.0, for trading. Choose **Public servers** for Bitcoin or Litecoin under **Settings → Network info → Your nodes** and restart: swaps can start about a minute later, with no download. ExchangeZ keeps a wallet of its own for that coin and checks everything the servers say against the block chain itself, so a server can't fake a payment. It's a little less private than your own node. See [Atomic swaps](swaps.md#what-you-need).

Arbitrators will still need their own nodes, because their app checks every offer's proof of funds and every trade bond against their own node, and a public server could give wrong answers. An arbitrator only needs a Bitcoin or Litecoin node for swaps whose trade bond is in that coin. With just the BitcoinZ node, you can arbitrate every trade whose trade bonds are in BTCZ, including all trades for money, while the other nodes keep syncing in the background.

## Can a program or bot trade on ExchangeZ by itself?

Yes. ExchangeZ can run without its window, and another program can then trade through its API or command line, atomic swaps included, with the same rules and fees as in the app. See [Running ExchangeZ without a screen](headless.md).

## Where do I get help?

The **Help** button at the top right of ExchangeZ has links to this guide, the community chats and bug reports, and opens your log file.

Ask on [Telegram](https://t.me/bitcoinzcommunity) or [Discord](https://discord.gg/K59mxyf), or report a bug on [GitHub](https://github.com/iheartshrooms/ExchangeZ/issues).
