<?php
// ExchangeZ price server settings.
// Copy this file to config.php in the same folder and fill in your keys.
// config.php is private: the .htaccess file stops anyone opening it from the web.

return [
    // Free CoinGecko "Demo" API key from https://www.coingecko.com/en/api (leave '' to use CoinGecko without a key).
    // Each copy of the price server should have its own key, so two copies don't share one monthly limit.
    'coingecko_api_key' => '',

    // Free CoinMarketCap "Basic" API key from https://coinmarketcap.com/api (leave '' to use CoinGecko only).
    'coinmarketcap_api_key' => '',

    // How often to ask the price sites, in seconds. 300 (5 minutes) uses about 8,600 calls a month per site,
    // inside both free plans. Use 600 if two copies share one key.
    'update_interval_seconds' => 300,

    // The two sites' US dollar prices are averaged only when they are at most this far apart (1.0 = 100%, so
    // one may be up to twice the other). BTCZ trades thinly and the two sites use different sources, so they
    // often differ a lot. When they disagree by more, no new price is published.
    'max_disagreement' => 1.0,

    // When only one site is working, a move bigger than this from the last published price (0.5 = 50%) is only
    // published once it has been seen in jump_confirm_checks checks in a row (3 checks = about 15 minutes),
    // so one site's glitch can't move every market-price offer at once.
    'max_single_source_jump' => 0.5,
    'jump_confirm_checks' => 3,

    // A price older than this is no longer published, so the app pauses market-price offers
    // instead of using a stale price. 86400 = 24 hours.
    'max_price_age_seconds' => 86400,

    // Where the price sites are. Only change these for testing.
    'coingecko_url' => 'https://api.coingecko.com/api/v3/coins/bitcoinz?localization=false&tickers=false&market_data=true&community_data=false&developer_data=false&sparkline=false',
    'coinmarketcap_url' => 'https://pro-api.coinmarketcap.com/v2/cryptocurrency/quotes/latest?slug=bitcoinz&convert=USD',
];
