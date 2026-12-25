# ExchangeZ price server

A few PHP files that give the ExchangeZ app a live BTCZ price. They run on ordinary PHP web hosting, such as IONOS, with no server program to install.

## What it does

1. Asks CoinGecko (BTCZ in about 60 currencies) and CoinMarketCap (BTCZ in US dollars) for the BTCZ price, at most once every 5 minutes, however often the app asks.
2. If both answer and their dollar prices are within 100% of each other (one at most twice the other), it publishes their average. Every other currency is CoinGecko's price scaled by the same amount, so all currencies stay consistent.
3. If only one answers, it publishes that one alone. A move of more than 50% from the last published price is only published once it has lasted for 3 checks in a row (about 15 minutes), so one site's glitch can't swing every market-price offer.
4. If they disagree by more than that, or neither answers, it keeps publishing the last good price. Once that price is 24 hours old it publishes nothing, and the app pauses market-price offers rather than use a stale price. Fixed-price offers keep working.

The app asks for `<price server address>/getAllMarketPrices` and gets the prices in the format Haveno's app already reads. People can open `<price server address>/status.php` to see what is being published and why.

Community tools (bots, web pages) can read `<price server address>/price.php`, which gives the BTCZ price in US dollars and every other currency, when it was updated and where it came from:

```json
{
    "symbol": "BTCZ",
    "usd": 3.1e-5,
    "source": "average",
    "updated": "2026-12-13T00:50:00Z",
    "updatedUnix": 1797123000,
    "attribution": "Price data from CoinGecko and CoinMarketCap",
    "prices": { "USD": 3.1e-5, "EUR": 2.79e-5, "BTC": 3.4e-10 }
}
```

`price.php?currency=EUR` gives one currency (`"currency": "EUR", "price": ...` instead of `prices`). When there is no current price it answers with an error (status 503). Asking it more often never makes the server ask CoinGecko or CoinMarketCap more often. Show the attribution wherever the price appears, and check the CoinGecko and CoinMarketCap terms before offering it as a public price feed.

## Setting it up

1. **Get free API keys** (one set for each copy of the price server, so two copies don't use up one monthly limit):
   - CoinGecko: sign up at https://www.coingecko.com/en/api for a free "Demo" key. It works without a key too, but less reliably.
   - CoinMarketCap: sign up at https://coinmarketcap.com/api for a free "Basic" key. Without it, only CoinGecko is used.
2. **Make the settings file:** copy `config.example.php` to `config.php` and paste the keys between the quotes.
3. **Upload** everything in this folder, including the hidden `.htaccess` files and the `data` folder, to a new folder on the website, for example `exchangez-price`.
4. **Check it works:** open `https://your-site/exchangez-price/status.php`. It should show a price within a few seconds. Also check that `https://your-site/exchangez-price/config.php` says "Forbidden", which means the keys are private.
5. **Optional, keeps prices fresh even when nobody is asking:** in the hosting control panel, add a scheduled task (cron job) every 5 minutes that runs `php /path/to/exchangez-price/update.php`.

The `data` folder must be writable by the website. If `status.php` says it cannot write to the data folder, set that folder's permissions to 755 (or 775) in the hosting file manager.

## Settings

All in `config.php`:

| Setting | Default | Meaning |
| --- | --- | --- |
| `update_interval_seconds` | 300 | How often the price sites are asked. 300 uses about 8,600 calls a month per site, inside both free plans |
| `max_disagreement` | 1.0 | How far apart (100%: one at most twice the other) the two sites' dollar prices may be and still be averaged. BTCZ trades thinly and the two sites use different sources, so they often differ a lot |
| `max_single_source_jump` | 0.5 | With only one site answering, how big a move (50%) is held back until it has lasted |
| `jump_confirm_checks` | 3 | How many checks in a row a held-back move must last before it is published |
| `max_price_age_seconds` | 86400 | How long (24 hours) the last good price is still published when no new one is available |

## Notes

- Price data comes from CoinGecko and CoinMarketCap. CoinGecko's free plan asks for attribution, which `status.php` shows.
- Run more than one copy, on different hosting companies if possible, so trading does not depend on one website. The app can be given a list of price servers and uses whichever answers.
- The app reaches price servers through Tor, so the website does not see traders' IP addresses.
