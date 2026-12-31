# Selling BTCZ

There are two ways to sell: **post your own offer** and wait for a buyer, or **take a buyer's offer** from the list. Taking an offer works like [buying](buying.md), with the roles swapped. This page shows how to post an offer.

Before you start, you need [your node connected](getting-started.md#3-let-your-bitcoinz-node-sync), [a payment method](getting-started.md#6-add-a-payment-method) for how you want to be paid, and BTCZ in your wallet for the amount you sell plus your trade bond and fee. See [Fees and trade bonds](fees.md).

## 1. Create the offer

Click **Sell BTCZ**, pick **Money (fiat)** or **Crypto**, then click **Create offer to sell BTCZ**. Choose your payment method.

![Creating an offer](images/create-offer.png)

- **Amount:** the most BTCZ you want to sell in this offer.
- **Minimum amount:** the smallest trade you accept. A buyer can take any amount between the two, and the rest stays on offer. Leave it equal to the amount if you only want to sell all at once. Hover over the ⓘ next to it for a reminder.
- **Price:** the two price fields sit in one box because they're linked: change one and the other updates. The field on top is the one you set. Pick **Below market** or **Above market** and type a %, and your price follows the market until someone takes the offer. Or click **Use a fixed price instead** to type a price that stays the same.
- For money (fiat) offers, ExchangeZ rounds the money amount to the cent and adjusts the BTCZ amounts to match, so they may change very slightly after you type them. Cash at an ATM and HalCash are the exception: they round to 10 units, because ATMs pay out notes.
- **Auto-pause price (optional):** with a market-based price, your offer pauses by itself if the market price moves past this.

Under the options you can also make a **private offer (needs a passphrase)**: only people you give the passphrase to can take it.

Under the amount and price, ExchangeZ shows your **trade bond** (you get it back when the trade completes) and your **trade fee**. Neither can be changed: [Fees and the trade bond](fees.md) lists how they are worked out. As the person who posts the offer, you pay the lower fee (0.1%, or nothing for atomic swaps).

## 2. Post it

Click **Review: Place offer to sell BTCZ for …**, check the details, and confirm.

ExchangeZ **sets aside** the BTCZ the offer needs. Your top bar shows it under **Set aside for offers**. The coins stay in your wallet until someone takes the offer.

## Managing your offers

Your offer appears under **My trades → My open offers**, with **Buy** in green or **Sell** in red and how far its price is above or below the market price (the same wording is used under **History** and on the market screens). There you can:

- **Pause** it with its switch,
- **Edit** its price, its payment details or its auto-pause price. The amount stays as it is: for a different amount, remove the offer and make a new one,
- **Duplicate** it, to start a new offer with the same settings. The copy sets aside its own coins,
- **Add another payment method** (right-click the offer): a linked copy of the offer with another of your payment methods, for example Cash App next to Zelle, or an LTC swap next to a BTC swap. The copies share the same set-aside coins, each shows in its own payment method's list, and when someone takes one, the others close. The other method must be of the same kind, so the same amount is set aside: two bank or app payments, or two swaps when you sell BTCZ. A bank payment and a crypto payment need separate offers, and so do a BTC and an LTC swap when you buy BTCZ, since your trade bond is then in BTC or LTC,
- **Remove** it, which frees the set-aside coins.

Your app must stay running for your offer to be taken. While ExchangeZ is closed, your offers are hidden from others.

## 3. When someone takes it

ExchangeZ tells you the offer was taken. The trade appears under **My trades → Open trades**.

Your BTCZ and your trade bond go into the **trade escrow**, together with the buyer's trade bond. Wait for the buyer's payment. You don't need to do anything until then.

## 4. Check that the money arrived

When the buyer clicks "Payment sent", ExchangeZ tells you. Now check your bank or payment app yourself.

![Confirm receipt of the payment](images/trade-confirm.png)

- Check that the **full amount** arrived, in your account, **from the name shown** for the buyer.
- A screenshot or email from the buyer is **not** proof. Only your own account counts.
- For bank payments that can be reversed (chargebacks), make sure the money has really settled before you confirm.
- For crypto, ExchangeZ shows the buyer's transaction ID with a link to check it on a block explorer.
- For BTC and LTC, ExchangeZ can confirm for you: switch it on in **Settings → Preferences → Automatic confirmation of crypto payments**. Once your Bitcoin or Litecoin node (or the public servers, if you chose them) shows the buyer's payment (at least the trade's amount, to your address in the trade, with the transaction ID the buyer gave) with enough confirmations, ExchangeZ confirms receipt by itself. You choose how many confirmations to wait for (at least 2 for BTC and 6 for LTC) and the largest trade it confirms. The trade screen shows what the check found. If anything doesn't match, it leaves the decision to you. Switch it on before your trades start: a Litecoin node only finds payments to your address from when it starts watching it.

Only then click to confirm receipt. **This can't be undone:** it releases your BTCZ to the buyer.

If the payment hasn't arrived, or something doesn't match, don't confirm. Ask the buyer in **trader chat** first. If you can't sort it out, open a dispute. See [Disputes](disputes.md).

## 5. Done

The escrow pays the buyer and returns your trade bond. The trade moves to **My trades → History**.
