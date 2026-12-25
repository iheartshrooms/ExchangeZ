<?php
// ExchangeZ alert service settings.
// Copy this file to config.php in the same folder and fill it in.
// config.php is private: the .htaccess file stops anyone opening it from the web. Never share it.

return [
    // The address where these files are on the website, ending in a slash.
    'site_url' => 'https://iheartshrooms.com/exchangez-alerts/',

    // Telegram: the token @BotFather gives when you make the alert bot (/newbot).
    'telegram_bot_token' => '',
    // Any long random text, made of letters, digits, _ and - only (Telegram allows nothing else), 30 or more
    // characters. Telegram sends it with each message, so only Telegram can call telegram.php.
    'telegram_webhook_secret' => '',

    // Discord: from the alert bot's application at https://discord.com/developers/applications
    'discord_application_id' => '',   // General Information → Application ID
    'discord_public_key' => '',       // General Information → Public Key
    'discord_bot_token' => '',        // Bot → Reset Token

    // A password for running setup.php from a web browser (setup.php?password=...). Leave '' to run it
    // only from the hosting's command line.
    'setup_password' => '',

    // How many alerts one code may get: at most this many a minute, and this many a day.
    'max_alerts_per_minute' => 6,
    'max_alerts_per_day' => 200,

    // Where Telegram and Discord are. Only change these for testing.
    'telegram_api' => 'https://api.telegram.org',
    'discord_api' => 'https://discord.com/api/v10',
];
