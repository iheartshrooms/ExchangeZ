# Arbitrator guide

Arbitrators are trusted BitcoinZ community members who keep trades safe. This page is for people who are, or want to become, an ExchangeZ arbitrator.

## What an arbitrator does

Most of the work is automatic. While your ExchangeZ app runs, it:

- **Checks and signs offers.** Every new offer comes with a proof of funds: a signed, unsent payment of the maker's set-aside coins. Your app checks it against your own node and signs the offer. An offer can only be taken while its arbitrator is online.
- **Holds one key to every escrow** of the trades it serves, and checks and broadcasts each trader's payment into the escrow.
- **Follows each trade** on the blockchain until it's paid out.

What needs you:

- **Disputes:** reading the evidence and deciding how an escrow is paid out.
- **Penalties:** deciding whether a trader who backed out before a trade started pays the penalty.

## What you earn

- **85% of the trade fees** of every trade you serve.
- **2.5% of each penalty** on those trades. The rest goes to the community float fund. This share is small on purpose, so applying a penalty is never worth more than serving honest trades.

You are paid the same whatever a dispute's outcome. Payments go to addresses in your own node wallets, which ExchangeZ sets up when you register.

## What you need

- **A computer that's always on**, with ExchangeZ running. If your app is offline, the offers you signed can't be taken.
- **A BitcoinZ node.**
- **A Bitcoin node and a Litecoin node**, to serve [atomic swaps](swaps.md) whose trade bonds are in BTC or LTC. Arbitrators need real nodes, not public servers, because they check each payment against their own node (an arbitrator can still trade through public servers, but then doesn't arbitrate swaps with a deposit in that coin: other arbitrators take them). Without them you only serve trades whose bonds are in BTCZ.
- **A registration key** from the network's key holders. Only approved arbitrators can register. To offer to be one, get to know ExchangeZ (you can try arbitrating in practice mode: choose **Practice as an arbitrator** in the yellow banner), then ask in the community's [Discord](https://discord.gg/K59mxyf) or [Telegram](https://t.me/bitcoinzcommunity). A new arbitrator's key starts working with the next app version, or straight away if they're given one already listed.
- **Time to answer disputes** promptly: traders are waiting for their coins.

## Registering

1. Set up your nodes under **Settings → Network info → Your nodes**, and wait until they're synced.
2. Go to **Account** and press **Ctrl+R** (or **Alt+R**; **Cmd+R** on a Mac). An **Arbitrator registration** tab opens.
3. Enter your registration key, choose the languages you speak, and click **Register**.

ExchangeZ registers your BitcoinZ payout address, and your Bitcoin and Litecoin ones once those nodes are ready.

If you run ExchangeZ as a background service (the daemon), use the `registerdisputeagent` command instead.

## Handling a dispute

Disputes appear under **Disputes**, in your arbitrator tab.

1. **Read the trade.** Open the dispute's contract to see the amount, price, payment method and both traders' payment details.
2. **Read the chats.** The trader chat between the two traders, and the dispute chat with you.
3. **Ask for evidence.** For money (fiat): a bank statement screenshot or PDF showing the payment, its date, amount and the payer's name. For crypto: the transaction ID, which ExchangeZ shows with a link to a block explorer.
4. **Decide.** Click to close the dispute. The window shows the escrow's amounts and lets you choose:
   - the **buyer** or the **seller** gets the trade amount, with the trade bonds paid as you decide, or
   - a **custom payout**, when both share the blame.

   A trader who didn't do their part loses their trade bond to the other trader. In an atomic swap, the escrow holds only the two trade bonds, so the winner gets both.
5. **Write the reason** in the summary. Both traders see it.

Your app signs the payout. A trader's app checks it against your ruling, adds its signature, and broadcasts it.

**Extra coins in an escrow:** if someone sent coins to an escrow by mistake, the dispute window shows them (once they have 5 confirmations) and what a payout of everything adds up to. A ruling that adds up to that total sends them on too.

## Penalties

When a trade fails before both trade bonds are in escrow, for example because a trader walked away during setup, your app keeps it under **My trades → Failed**.

Right-click it and choose **Penalize … by publishing reserve tx** for the trader at fault. This broadcasts their proof of funds: 25% of their trade bond goes as the penalty (97.5% to the float fund, 2.5% to you), and the rest goes back to them.

The same menu is under **Disputes → Signed offers**, for a maker who spent the coins their offer had set aside.

Only apply a penalty when a trader really backed out or cheated. A network problem isn't cheating.

## Your rules

- **Never ask anyone to send coins** anywhere. You never need to.
- **Never ask for passwords or wallet backups.**
- Keep personal details you see in disputes private. Use them only to settle that dispute.
- Be neutral: decide on the evidence alone.
- **If you stop**, revoke your registration, then stay available for **15 days**: trades you serve can run up to 8 days, and disputes can take up to 7 more.
- Back up your app data and node wallets regularly. Your keys are needed to finish every open trade you serve.

## Keeping your registration alive

Your registration stays on the network while ExchangeZ runs: the app renews it every few days by itself. If ExchangeZ stays closed for **7 days**, the registration lapses. Offers that use you can then no longer be taken, and new offers go to other arbitrators. Opening ExchangeZ again registers you again automatically. So open ExchangeZ at least every few days, and keep it running when you can, since traders in a dispute need you online anyway.

## Trading as an arbitrator

You can trade with the same app, like anyone else. You are just never the arbitrator of your own trade: offers you make go to another arbitrator, and offers you'd arbitrate are greyed out, and clicking one tells you why. So you can only trade once at least one other arbitrator is registered.
