<?php
// ExchangeZ alert service: run once after filling in config.php, and again if the bots change.
// Tells Telegram where to send the bot's messages and adds the bot's commands, and adds the /alerts
// command on Discord. From the hosting's command line: php setup.php
// Or in a browser: https://your-site/exchangez-alerts/setup.php?password=<setup_password>

require __DIR__ . '/lib.php';

$cli = PHP_SAPI === 'cli';
if (!$cli) {
    header('Content-Type: text/plain; charset=utf-8');
}
try {
    $config = load_config();
} catch (Throwable $e) {
    // a plain answer, so a visitor never sees the server's folders in a PHP error
    http_response_code(500);
    echo "Not set up: copy config.example.php to config.php and fill it in.\n";
    exit;
}
if (!$cli && ($config['setup_password'] === '' || !hash_equals($config['setup_password'], (string) ($_GET['password'] ?? '')))) {
    http_response_code(403);
    echo "Forbidden: set setup_password in config.php and add ?password=... to the address.\n";
    exit;
}

// what the hosting's PHP needs: curl to reach Telegram and Discord, sodium to check Discord's signatures
echo (PHP_VERSION_ID >= 70400 ? 'OK  ' : 'FAILED  ') . 'PHP version ' . PHP_VERSION . " (7.4 or newer needed)\n";
echo (function_exists('sodium_crypto_sign_verify_detached') ? 'OK  ' : 'FAILED  ') . "PHP sodium, for Discord\n";
if (!function_exists('curl_init')) {
    echo "FAILED  PHP curl, needed to reach Telegram and Discord. Turn it on in the hosting's PHP settings.\n";
    exit;
}
echo "OK  PHP curl\n";

function report(string $what, array $result): void
{
    [$status, $body] = $result;
    echo ($status === 200 || $status === 201 ? 'OK  ' : 'FAILED  ') . $what . ($status === 200 || $status === 201 ? '' : " (HTTP $status: " . json_encode($body) . ')') . "\n";
}

if ($config['telegram_bot_token'] !== '') {
    $api = $config['telegram_api'] . '/bot' . $config['telegram_bot_token'];
    report('Telegram webhook', post_json($api . '/setWebhook', [
        'url' => $config['site_url'] . 'telegram.php',
        'secret_token' => $config['telegram_webhook_secret'],
        'allowed_updates' => ['message'],
    ]));
    report('Telegram commands', post_json($api . '/setMyCommands', ['commands' => [
        ['command' => 'code', 'description' => 'Your ExchangeZ alert code'],
        ['command' => 'newcode', 'description' => 'A new alert code (the old one stops working)'],
        ['command' => 'stop', 'description' => 'Delete your alert code'],
    ]]));
} else {
    echo "SKIPPED  Telegram (no telegram_bot_token)\n";
}

if ($config['discord_bot_token'] !== '' && $config['discord_application_id'] !== '') {
    report('Discord /alerts command', post_json($config['discord_api'] . '/applications/' . $config['discord_application_id'] . '/commands', [
        'name' => 'alerts',
        'description' => 'ExchangeZ trade alerts by direct message',
        'options' => [
            ['type' => 1, 'name' => 'code', 'description' => 'Your ExchangeZ alert code'],
            ['type' => 1, 'name' => 'new', 'description' => 'A new alert code (the old one stops working)'],
            ['type' => 1, 'name' => 'stop', 'description' => 'Delete your alert code'],
        ],
    ], ['Authorization: Bot ' . $config['discord_bot_token']]));
    echo "In the Discord developer portal, set the Interactions Endpoint URL to " . $config['site_url'] . "discord.php\n";
} else {
    echo "SKIPPED  Discord (no discord_bot_token or discord_application_id)\n";
}

$writable = is_writable(__DIR__ . '/data');
echo ($writable ? 'OK  ' : 'FAILED  ') . "data folder is writable\n";
