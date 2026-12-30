# Buying BTCZ

This page walks you through buying BTCZ with money (fiat), for example US dollars by Zelle. Buying with crypto works the same way, except that you send crypto instead of money.

Before you start, you need [your node connected](getting-started.md#3-let-your-bitcoinz-node-sync), [a payment method](getting-started.md#6-add-a-payment-method), and enough BTCZ in your wallet for your trade bond and fee. See [Fees and trade bonds](fees.md).

## 1. Find an offer

Click **Buy BTCZ**. Pick **Money (fiat)**, **Crypto** or **Other** at the top, then choose a currency and payment method to narrow the list.

![Offers to buy BTCZ](images/offer-book.png)

For each offer you see:

- **Price** per BTCZ, and how far it is **above or below the market price**. A lock icon means a fixed price. Otherwise the price moves with the market.
- **BTCZ (min - max):** how much you can buy. You choose any amount in that range.
- **Payment method** the seller accepts.
- **Trade bond:** what each trader locks as a promise to finish the trade, with its share of the trade amount. Small trades use a set minimum.
- **Account info:** whether the seller's payment method is **trusted** or a **new account**. See [Trusted accounts](payment-methods.md#trusted-accounts).

Click **Buy BTCZ** on the offer you want.

## 2. Take the offer

Enter the amount you want to buy, then click **Next step**. For money (fiat) trades, ExchangeZ rounds the money amount to the cent, so the BTCZ amount may change very slightly.

![Taking an offer](images/take-offer.png)

The next screen lists everything up front:

- **Trade fee:** your fee as the person taking the offer. Fees are never less than $0.05 per trade, so on a very small trade the percentage looks large.
- **Trade bond:** returned to you when the trade completes.

Click **Review: Take offer to buy BTCZ with …** (it names the payment method), check the details, and confirm. ExchangeZ sets the funds aside and starts the trade.

## 3. Wait for the escrow

Go to **My trades → Open trades**. The trade screen shows each step.

First, both traders' coins go into the **trade escrow**. The screen counts **confirmations**: each new BitcoinZ block, about every 2.5 minutes, adds one.

- After **5 confirmations** you *can* pay.
- After **10 confirmations** (about 25 minutes) the payment details appear, and ExchangeZ shows a window saying it's time to send the payment. Waiting for 10 is safer, because by then the escrow is very hard to undo.

![Waiting for confirmations](images/trade-confirmations.png)

Your **payment deadline** starts at 10 confirmations. It depends on the payment method, from 1 day to 8 days (see [How long a trade takes](payment-methods.md#how-long-a-trade-takes)). The trade screen shows how much time you have left.

## 4. Send the payment

When the payment details appear, send exactly the amount shown, using exactly the method shown, to the details shown.

![Time to send the payment](images/trade-pay-popup.png)

![The seller's payment details](images/trade-pay.png)

- Send the payment **from an account in your own name**, the one in your payment method.
- **Leave the payment's note or reference empty.** Don't write the trade ID or anything about BitcoinZ, crypto or ExchangeZ: some banks block such payments. If you both want a reference, agree on one in trader chat.
- If you pay with crypto, copy the payment's **transaction ID**. ExchangeZ asks for it as proof of payment. Without it, you are likely to lose a dispute, and a seller who has ExchangeZ confirm BTC and LTC payments automatically has to check yours by hand.

Then click **Payment sent** and confirm.

## 5. Wait for the seller

The seller checks that your payment arrived and confirms receipt. ExchangeZ then releases the escrow: you receive the BTCZ you bought plus your trade bond.

![Trade completed](images/trade-complete.png)

Bank payments can take a while to show up for the seller. If the seller doesn't respond, use **Open trader chat** on the trade screen to ask them. If the deadline passes and you still have no answer, open a dispute. See [Disputes](disputes.md).

## After the trade

Your BTCZ is in **Wallet → BitcoinZ**. You can keep it there for your next trade, or send it to your own wallet.

The trade moves to **My trades → History**.
