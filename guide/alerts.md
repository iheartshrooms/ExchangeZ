# Trade alerts

A trade waits for you at a few moments: when someone takes your offer, when it's time to send the payment, when the buyer says they've paid. Trade alerts tell you about those moments while you're away from the ExchangeZ window, so a trade doesn't sit waiting until you happen to look.

Alerts can come two ways:

- **On this computer:** a notification with your system's sound. On Windows, ExchangeZ's taskbar button also flashes.
- **On your phone:** a Telegram or Discord message from the ExchangeZ alert bot.

Alerts only come while ExchangeZ is running. In practice mode, alerts come on this computer only, never on Telegram or Discord, so a practice trade never looks like a real one on your phone. To get them with the window closed, switch on **Keep running in the tray** under **Settings → Preferences** (see [Getting started](getting-started.md)). While you're looking at the ExchangeZ window, no alerts are sent: you can already see what happened.

## Switch them on

1. Go to **Settings → Alerts**.
2. Switch on **Trade alerts**.
3. **Notifications on this computer** is on already. Switch it off if you only want phone messages.
4. Under **Alert me when**, untick anything you don't want to hear about.

![The Alerts settings](images/alerts-settings.png)

## Get alerts on Telegram or Discord

You need an **alert code** from the ExchangeZ alert bot. The code tells the alert service which Telegram or Discord account to message. It never learns your trades, amounts, payment details or IP address.

**On Telegram:** open a chat with the ExchangeZ alert bot, [@ExchangeZAlert_bot](https://t.me/ExchangeZAlert_bot) (search for `ExchangeZAlert_bot` in Telegram), and send `/start`. It answers with your code. Check the name: the real bot is spelled exactly that way.

**On Discord:** in the BitcoinZ Discord server, type `/alerts code`. Only you see the answer, with your code. The bot sends alerts as direct messages, so stay in the BitcoinZ server and keep direct messages from its members allowed (Discord's default).

Then, in ExchangeZ:

1. Paste the code into **Alert code** under **Settings → Alerts**, and click **Save code**.
2. Click **Send a test alert**. A message from the bot should arrive within a few seconds.

You can use Telegram or Discord, not both: the app keeps one code.

## The bot's commands

| Telegram | Discord | What it does |
| --- | --- | --- |
| `/start` or `/code` | `/alerts code` | Shows your code |
| `/newcode` | `/alerts new` | Gives you a new code. The old one stops working at once, so paste the new one into ExchangeZ |
| `/stop` | `/alerts stop` | Stops alerts and forgets your chat |

## What the alert service sees

- When a trade needs you, ExchangeZ sends your code and the name of the step (for example "payment sent") to the alert service on the ExchangeZ website. That's all: no trade ID, amounts, addresses, payment details or names.
- It goes through Tor, like everything else ExchangeZ sends, so the website never sees your IP address.
- The service keeps your code, your Telegram chat or Discord user number, and the times of your recent alerts (to limit them to 6 a minute and 200 a day). `/stop` deletes them.
- Telegram or Discord, of course, see the messages the bot sends you.

Anyone who has your code could send you these alerts (but nothing else), so keep it to yourself. If it gets out, get a new one.

The full details are in [Alert bot privacy](privacy.md) and [Alert bot terms](terms.md).

## If alerts don't arrive

- **"The alert service doesn't know this code":** the code was replaced or stopped. Ask the bot for your code again and paste it in.
- **"The alert bot couldn't send you the message":** on Telegram, send `/start` to the bot again (you may have blocked it). On Discord, check you're still in the BitcoinZ server and allow direct messages from its members.
- **"The alert service couldn't be reached":** ExchangeZ couldn't reach the website through Tor. Check that the purple Tor icon at the bottom right of the window shows Tor is connected, and try again later.
- **No notification on this computer:** check your system's notification settings allow ExchangeZ. On Windows, that's **Settings → System → Notifications**.
- **Nothing at all:** alerts only come while ExchangeZ is running and you're away from its window. Switch on **Keep running in the tray** so closing the window doesn't stop them.
