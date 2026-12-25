# ExchangeZ alert service

A few PHP files that pass trade alerts from the ExchangeZ app to traders on Telegram or Discord. They run on ordinary PHP web hosting, such as IONOS, with no server program to install.

## What it does

1. A trader asks the alert bot for a code: on Telegram they send `/start` to the bot; on Discord they type `/alerts code` in the BitcoinZ server.
2. They paste the code into ExchangeZ (Settings → Alerts).
3. When something happens in one of their trades while they are away from the app, the app sends the code and what happened (for example "payment sent") to `alert.php`, through Tor. Nothing else is sent: no trade ID, amounts, names, payment details or IP address.
4. `alert.php` looks up which Telegram chat or Discord user the code belongs to and sends a short message, worded here in `lib.php`, such as "ExchangeZ: your trade partner has marked the payment as sent."

Codes are long random strings, so nobody can guess one. A trader can get a new code (`/newcode`, or `/alerts new`) or stop alerts (`/stop`, or `/alerts stop`) at any time; the old code stops working straight away.

The only things saved (in `data/codes.json`) are each code, its Telegram chat or Discord user number, and the times of its recent alerts, used to limit them to 6 a minute and 200 a day.

## Setting it up

You need a **new** Telegram bot for this, not the bot that bridges Telegram and Discord: a Telegram bot can only send its messages to one web address.

1. **Make the Telegram bot:** in Telegram, message **@BotFather**, send `/newbot`, and pick a name (for example "ExchangeZ Alerts") and a username ending in `bot` (for example `ExchangeZAlertsBot`). BotFather gives you a **token**. Keep it private.
2. **Make the Discord bot:**
   1. Go to https://discord.com/developers/applications and click **New Application**. Name it (for example "ExchangeZ Alerts").
   2. On **General Information**, copy the **Application ID** and the **Public Key**.
   3. On **Bot**, click **Reset Token** and copy the **token**. Keep it private. Leave all the "Privileged Gateway Intents" switches off; the bot doesn't need them.
   4. On **OAuth2 → URL Generator**, tick **bot** and **applications.commands**, then under bot permissions tick **Send Messages**. Open the link it makes and add the bot to the BitcoinZ server.
3. **Make the settings file:** copy `config.example.php` to `config.php` and fill it in:
   - `site_url`: where the files will be, ending in a slash, for example `https://iheartshrooms.com/exchangez-alerts/`.
   - `telegram_bot_token`: the token from step 1.
   - `telegram_webhook_secret`: any long random text you make up (letters, numbers, `_` and `-` only), for example by mashing the keyboard for 40 characters.
   - `discord_application_id`, `discord_public_key`, `discord_bot_token`: from step 2.
   - `setup_password`: another long random text, used once in step 5.
4. **Upload** everything in this folder, including the hidden `.htaccess` files and the `data` folder, to a new folder on the website, for example `exchangez-alerts`. Don't upload `README.md` if you'd rather not; it does no harm.
5. **Run the setup once:** open `https://your-site/exchangez-alerts/setup.php?password=YOUR-SETUP-PASSWORD`. It tells Telegram where to send the bot's messages, adds the bot's commands to Telegram and Discord, and checks your hosting's PHP and that the `data` folder is writable. Every line should end in "OK". You can run it again any time; it does no harm. (Or run `php setup.php` from the hosting's command line, if it has one.) Afterwards, you can set `setup_password` back to `''` in `config.php` and upload it again: the page then refuses everyone until you set a password for the next time. (The password travels in the address, so it can end up in the website's visitor logs.)
6. **Connect Discord:** back at https://discord.com/developers/applications, open the application, and on **General Information** paste `https://your-site/exchangez-alerts/discord.php` into **Interactions Endpoint URL**, then click **Save Changes**. Discord tests the address straight away; if it says it couldn't check it, make sure the upload in step 4 included `config.php` with the right Public Key.
7. **Check it works:**
   - Open `https://your-site/exchangez-alerts/config.php`. It should say "Forbidden", which means the tokens are private. Do the same for `https://your-site/exchangez-alerts/data/codes.json`.
   - In Telegram, send `/start` to the new bot. It should answer with a code.
   - In the BitcoinZ Discord server, type `/alerts code`. Only you should see the answer, with a code. (The command can take a few minutes to appear the first time.)
   - Paste a code into ExchangeZ (Settings → Alerts) and click **Send a test alert**.

The `data` folder must be writable by the website. If `setup.php` says it isn't, set that folder's permissions to 755 (or 775) in the hosting file manager.

## Settings

All in `config.php`:

| Setting | Default | Meaning |
| --- | --- | --- |
| `max_alerts_per_minute` | 6 | Most alerts one code gets in a minute. A trade only has a few steps, so this only stops misuse |
| `max_alerts_per_day` | 200 | Most alerts one code gets in a day |

## Notes

- **Discord direct messages:** the bot sends alerts as a direct message, which only works while the trader is in a server with the bot (the BitcoinZ server) and allows direct messages from that server's members (Discord's default). If a trader turns that off, their alerts can't be delivered; the test alert in the app says so.
- **Telegram:** the bot only answers in private chats, never in groups, so codes are never shown to other people.
- **Changing the address:** the app sends alerts to `https://iheartshrooms.com/exchangez-alerts/` unless it is started with `--tradeAlertServiceUrl=<another address>`. If the service moves, a new app version with the new address is needed, or a redirect from the old address.
- **If a token leaks:** make a new one (BotFather `/revoke`, or Discord **Reset Token**), put it in `config.php`, upload it, and run `setup.php` again.
