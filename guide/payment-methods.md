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
