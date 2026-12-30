# Practice mode

Practice mode lets you try ExchangeZ with pretend coins, on your own computer. Nothing you do there can lose real coins, and it works without an internet connection.

## Starting it

- **Windows:** open **ExchangeZ Practice** from the Start menu or the desktop shortcut that the installer adds next to ExchangeZ.
- **Linux (`.deb` or `.rpm`):** open **ExchangeZ Practice** from your applications menu.
- **Mac, Linux AppImage, or any system:** in ExchangeZ, go to **Settings → Preferences** and click **Open ExchangeZ Practice**. It opens in its own window, beside your real ExchangeZ.

Practice mode has its own wallet and data, separate from your real ExchangeZ. A yellow banner at the top of every screen tells you that you are in practice mode.

![Practice mode, with its banner](images/practice.png)

The first time, it gets BitcoinZ ready the same way the real app does (see [Getting started](getting-started.md)), but its practice blockchain is tiny, so it is ready within a minute after that.

## What you get

- **1,000,000 practice BTCZ** in your wallet, a few seconds after it starts. **Get more practice coins** in the banner adds 250,000 more, until the practice network has given out all of its coins (about 3.5 million in all). Then **Start practice over** gives you a fresh start.
- **1 practice BTC and 50 practice LTC** for [atomic swaps](swaps.md) (see below). **Get more practice coins** adds a quarter of that too.
- **A new block every 15 seconds**, so confirmations take minutes instead of hours (see [Practice mode is faster](#practice-mode-is-faster) below).
- **Fixed practice prices**, shown as "Fixed practice price" under the price at the top.

Practice addresses start with **tm**. They only exist in practice mode: you can't send practice coins to a real wallet, or real coins to practice mode.

### Practice mode is faster

Everything in practice mode is sped up, so a whole trade takes minutes. The steps and buttons are the same as in a real trade; only the waiting is shorter.

| | Practice mode | Real trade |
| --- | --- | --- |
| A new BitcoinZ block | every 15 seconds | about every 2.5 minutes |
| Waiting for the escrow (10 confirmations) | about 2½ minutes | about 25 minutes |
| Payment deadline | 1 minute for each day (Zelle's 4 days: 4 minutes) | the real days (see [How long a trade takes](payment-methods.md#how-long-a-trade-takes)) |
| The money itself | pretend: the robot "pays" in about 20 seconds | a real payment, from minutes to days |
| Your trade partner | a robot that answers in about 20 seconds | a person, who may take minutes or hours |
| An arbitrator's decision | about a minute | often hours, sometimes a day or more |
| Swap deadlines | in blocks, so they pass in minutes | the real hours (6 and 24) |


## Starting over

**Start practice over** in the banner deletes your practice wallet, offers and trades, and closes practice mode. Open it again for a fresh start with new practice coins. Your real ExchangeZ wallet is not touched.

## Trading with robots

A robot trader and a robot arbitrator run in practice mode with you. Within a couple of minutes of starting, the robot posts offers to buy and to sell 100,000 BTCZ for US dollars by Zelle, and atomic swap offers for Bitcoin (BTC) and Litecoin (LTC).

![Robot offers in practice mode](images/practice-offers.png)

- **Take a robot's offer** to try buying or selling. You need a payment method first, as in a real trade: see [Getting started](getting-started.md#6-add-a-payment-method). Any made-up details will do in practice mode.
- **Post your own offer** for US dollars by Zelle, or a swap for BTC or LTC, and the robot takes it after about 20 seconds.
- **The robot plays its part:** it says hello in the trade chat, "pays" when it is the buyer, and confirms your payment when it is the seller, each after a short wait so you can follow along. Nothing really moves outside the app: when you are the buyer, just click **Payment sent**.

A whole trade takes about two minutes, since practice blocks come every 15 seconds.

## When things go wrong: disputes

The menu in the banner sets how the robots behave:

- **Robots always trade perfectly** (the start).
- **Robots sometimes behave badly**, in about one trade in four.
- **Robots always behave badly**, to practice disputes.

![Choosing how the robots behave](images/practice-robots.png)

A robot that behaves badly does one of the things real traders sometimes do: as a buyer, it never pays, marks the payment sent without paying, or pays too little; as a seller, it never confirms your payment; or it simply stops answering. It decides when the trade starts, so changing the setting affects new trades.

When that happens, open a dispute, as in a real trade (see [Disputes](disputes.md)). In practice mode a "day" of the trade period lasts one minute, so a Zelle trade's period is over after about four minutes, and the trade screen then shows **Open dispute**. You can also open one sooner with **Ctrl+O** (**Cmd+O** on a Mac) on the trade under **My trades → Open trades**.

The robot arbitrator greets you in the dispute chat under **Disputes → My disputes**, and decides about a minute later. It explains why, and the trader who broke the rules loses their trade bond to the other, as with a real arbitrator.

It works the other way too: if you don't do your part in time (pay, or confirm the robot's payment), a well-behaved robot opens a dispute itself, and the robot arbitrator rules for the robot.

## Atomic swaps

Practice mode has its own pretend Bitcoin and Litecoin chains, so you can try [atomic swaps](swaps.md) without those networks. You don't need to set up a Bitcoin or Litecoin node: in practice mode, ExchangeZ answers for one itself, and checks every swap step the way a real node would, signatures included.

Add an **Atomic swap** payment method for BTC or LTC (see [Atomic swaps](swaps.md)), then take one of the robot's swap offers or post your own. Both apps lock and claim the coins by themselves; the trade screen shows each step and says that the Bitcoin or Litecoin side is simulated. A practice swap takes about 10 minutes for BTC and about 6 for LTC.

Robots always behave well in swaps for now.

## Practicing as an arbitrator

Arbitrators settle disputes on ExchangeZ. To try it, choose **Practice as an arbitrator** in the banner. Switching starts practice over (your practice wallet, offers and trades are deleted, and practice mode closes); open it again and you are the practice network's arbitrator. Choose **Practice as a trader** to switch back.

![Choosing to practice as an arbitrator](images/practice-arbitrator-role.png)

As the arbitrator, you don't trade. Two robot traders trade with each other instead, and your app signs their offers and checks their trade bonds, as a real arbitrator's app does. Set **Robots always behave badly** in the banner to get disputes sooner: in each trade, one robot breaks a rule (as in the list above) and the other keeps to the rules.

When a robot opens a dispute, it shows under **Disputes → Arbitrator's disputes**, once for each trader (you settle the trade once, then close the other trader's copy too). Each robot tells you its side in the dispute chat:

- The one that kept to the rules gives its evidence, such as a payment confirmation or a screenshot of its account.
- The one that broke the rules makes vague claims without proof, or says nothing at all.

Read both sides, then choose **Close ticket**, pick the winner and the payout, and send your ruling. A popup then tells you whether your ruling was right, and what really happened. The dispute rules say the trader who broke the rules loses their trade bond to the other, so the popup also says if you gave some of it back.

![Practice feedback on a ruling](images/practice-arbitrator-feedback.png)
