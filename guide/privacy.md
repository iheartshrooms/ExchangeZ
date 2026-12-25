# Alert bot privacy

This page covers the **ExchangeZ alert bot** on Telegram and Discord and the alert service behind it, which send [trade alerts](alerts.md) to traders who ask for them. A member of the BitcoinZ community runs them on the iheartshrooms.com website as a free helper for ExchangeZ users. ExchangeZ itself is open-source software that runs on each trader's own computer, and trades happen directly between traders. The alert service takes no part in trades, never holds anyone's coins and can't see or change a trade.

## What is kept

For each person who asks the bot for an alert code, the service keeps:

- **the alert code**, a long random string;
- **your Telegram chat number or Discord user number**, so it knows where to send your alerts;
- **when the code was made**, and **the times of your alerts in the last 24 hours**, used only to limit each code to 6 alerts a minute and 200 a day.

That's all. Your name, username, phone number and the text of your messages to the bot are not saved, even though Telegram and Discord include some of these when they pass on your commands.

## What the ExchangeZ app sends

When one of your trades needs you and you're away from the app, ExchangeZ sends the service your alert code and the name of the step, for example "payment sent". Nothing else: no trade ID, amounts, prices, coin addresses, payment details, names or offer details.

The app sends this through Tor, so the service doesn't see your IP address. The website's hosting keeps ordinary visitor logs, as all websites do; for alerts from the app they show only the address of a Tor relay, not yours.

## Who else sees it

- **Telegram or Discord** deliver the bot's messages to you, so they see those messages, under their own privacy policies ([Telegram](https://telegram.org/privacy), [Discord](https://discord.com/privacy)).
- Nothing is sold, shared, used for advertising or used for anything except sending your alerts.

## Deleting it

- Send `/stop` to the Telegram bot, or type `/alerts stop` on Discord. Your code, your chat or user number and your alert times are deleted at once, and no more alerts come.
- `/newcode` on Telegram, or `/alerts new` on Discord, replaces your code; the old one stops working at once.
- Switching off trade alerts in ExchangeZ stops the app sending anything; the code stays with the service until you `/stop` it.

## Keep your code to yourself

Anyone who has your code could send you these alerts, but nothing else: the code can't be used to see your trades, your coins or who you are. If it gets out, get a new one.

## Changes and questions

If this page changes, the new version is posted here, and its history is public in the [ExchangeZ repository](https://github.com/iheartshrooms/ExchangeZ/commits/master/guide/privacy.md). Questions are welcome in the [BitcoinZ Telegram group](https://t.me/bitcoinzcommunity), the [BitcoinZ Discord server](https://discord.gg/K59mxyf) or as an [issue on GitHub](https://github.com/iheartshrooms/ExchangeZ/issues).

See also the [alert bot terms](terms.md).
