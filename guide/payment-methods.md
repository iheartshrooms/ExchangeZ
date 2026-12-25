# Payment methods and privacy

A **payment method** tells your trade partner how you pay or get paid. ExchangeZ never sees or handles the money (fiat) side of a trade: the buyer pays the seller directly, outside the app.

## What your trade partner sees

**Every money (fiat) payment shares some personal details.** The buyer has to know where to send the money, and the seller has to be able to check who it came from.

- Your trade partner sees the details of your payment method **once a trade starts**. Before that, nobody sees them: they are not part of your offer.
- If there is a dispute, the **arbitrator** sees them too.
- Nobody else does. They are stored only on your computer.
- Everything you enter in a payment method is shared, **except the account name**, which is only for you.

Many payment apps also show the sender's or receiver's name during the payment itself, whatever you typed in ExchangeZ.

### What common payment methods share

| Payment method | What your trade partner sees |
| --- | --- |
| Atomic swap (BTC, LTC) | Nothing personal |
| Other crypto | Your receiving address for that coin |
| Cash at ATM | Only the instructions you write |
| Cash App | Your $Cashtag, email **or** phone number (your choice), plus the name on your Cash App account when paying |
| Revolut | Your Revolut username |
| PayPal, Venmo | Your email, phone number **or** username (your choice) |
| Amazon eGift card | Your email or phone number |
| Zelle | Your full name and the email or phone number on your Zelle account |
| Wise | Your full name and email |
| Face to face | Your contact details and city |
| Western Union, MoneyGram | Your full name, email, and city or state |
| SEPA bank transfer | Your full name, IBAN and BIC |
| National bank transfer | Your full name and bank account details |
| Pay by mail | Your contact details and your **mailing address** |

If you want to share as little as possible, use an atomic swap or another crypto. For money, pick a method that shares less, like a Cash App $Cashtag instead of your phone number.

Before you add your first money (fiat) payment method, ExchangeZ shows a warning about this. You have to click **I understand** to go on.

![The warning before your first money payment method](images/privacy-warning.png)

### On the blockchain

ExchangeZ uses BitcoinZ's **transparent** addresses (they start with **t**). Like Bitcoin, anyone can see on the blockchain how much moved between them, though not who owns them. If you want more privacy, move your BTCZ to a shielded (**z**) address in your own wallet after the trade.

## Trade limits

Every trade is at least **$1**. The most a single trade can be depends on how easily the payment can be faked or reversed:

| Payment group | Examples | Most per trade |
| --- | --- | --- |
| Crypto | Atomic swaps, BTC, LTC, ZEC | $2,000 |
| Cash in person or by mail | Face to face, pay by mail | $1,000 |
| Money transfer services | Western Union, MoneyGram | $500 |
| Bank transfers and payment apps | Zelle, Cash App, SEPA, national bank transfer | $250 |

Limits are in US dollars, converted to BTCZ at the market price. They may go up as the market grows.

## How long a trade takes

A trade has three waits:

1. **The escrow:** the BTCZ must be safely in escrow before the buyer pays. That takes 10 BitcoinZ confirmations, about **25 minutes**, for every payment method.
2. **The payment:** the buyer sends the money and the seller waits for it to arrive. This depends on the payment method, and is most of the time a trade takes.
3. **The payout:** once the seller confirms the payment arrived, the coins are paid out within a few minutes.

Each payment method gives the buyer a **payment deadline**, counted from the moment the escrow is ready. Halfway through, the trade screen warns both traders, and sends a [trade alert](alerts.md) if you set them up. If the deadline passes without the trade being finished, either trader can open a dispute (see [Disputes](disputes.md)).

| Payment method | Payment deadline | How fast the money usually arrives |
| --- | --- | --- |
| Atomic swap (BTC, LTC) | not used: swaps follow their own [times and deadlines](swaps.md#how-long-it-takes) | about 1 hour in all |
| Other crypto | 1 day | minutes to an hour, depending on the coin |
| Cash App, PayPal, Venmo, Revolut | 1 day | minutes |
| Amazon eGift card | 1 day | minutes |
| SEPA Instant | 1 day | seconds to minutes |
| Zelle | 4 days | minutes, sometimes up to a few days for a first payment |
| National bank transfer | 4 days | the same day to a few working days |
| Western Union, MoneyGram | 4 days | minutes to hours, once the seller collects it |
| Cash at ATM, cash deposit | 4 days | hours to a day |
| Face to face | 4 days | when you meet |
| SEPA bank transfer | 6 days | one or two working days |
| SWIFT (international transfer) | 7 days | a few working days |
| Pay by mail, US postal money order | 8 days | several days |

So with both traders at their computers, a trade by a fast payment app takes about **half an hour to an hour**; a bank transfer can take **a few days**. Weekends and bank holidays add to bank transfers.

In [practice mode](practice.md) everything runs much faster, so you can try a whole trade in minutes.

## Trusted accounts

Some payments, like bank transfers and payment apps, can be **reversed by the sender's bank** after the trade is over. This is called a chargeback, and it's how scammers try to get BTCZ for free.

To make this harder, a buyer's payment method for these payments starts as a **new account (limits apply)**: it can only buy up to **half** the usual maximum. It becomes **trusted** after a trade with a trader whose payment method is already trusted. 60 days after that, the limit is lifted, and it can make other traders' payment methods trusted too.

The offer list shows each trader's status in the **Account info** column. Sellers can also post offers that only trusted accounts can take.

## Notes on some payment methods

### Face to face

You meet the other trader in person and pay in cash. Agree on a public place in trader chat. Check the cash before you confirm receipt. The arbitrator can't see what happened at a meeting, so disputes are hard to settle: only trade face to face with people you trust.

### SWIFT

International bank transfers can take several days and pass through other banks, which may charge fees. Agree in trader chat who pays the fees, so the seller receives the full amount.

### Amazon gift cards

The buyer buys an Amazon eGift card for the trade amount and sends it to the seller's email or phone number. Gift cards for the right country only work in that country's Amazon store.
