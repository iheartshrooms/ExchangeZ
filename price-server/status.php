<?php
// A page for people: what the price server is publishing and why.
require __DIR__ . '/lib.php';

function age(int $timestamp): string
{
    if ($timestamp === 0) {
        return 'never';
    }
    $seconds = time() - $timestamp;
    return $seconds < 120 ? $seconds . ' seconds ago' : round($seconds / 60) . ' minutes ago';
}

try {
    $config = load_config();
    $state = update_if_due($config);
    $response = market_prices_response($state, $config);
    $check = $state['last_check'] ?? ['status' => 'not checked yet', 'sources' => [], 'errors' => []];
} catch (Throwable $e) {
    http_response_code(500);
    exit('Price server error: ' . htmlspecialchars($e->getMessage()));
}
$usd = null;
foreach ($response['data'] as $entry) {
    if ($entry['counterCurrencyCode'] === 'USD') {
        $usd = $entry['price'];
    }
}
?><!DOCTYPE html>
<html lang="en">
<head><meta charset="utf-8"><title>ExchangeZ price server</title>
<style>body{font-family:sans-serif;max-width:40em;margin:2em auto;padding:0 1em;line-height:1.5}td{padding:.2em 1em .2em 0}</style>
</head>
<body>
<h1>ExchangeZ price server</h1>
<p><b>Publishing:</b> <?= $usd === null ? 'no price (market-price offers are paused)' : '$' . htmlspecialchars(rtrim(rtrim(number_format($usd, 10, '.', ''), '0'), '.')) . ' per BTCZ, ' . count($response['data']) . ' currencies' ?></p>
<table>
<tr><td>Price from</td><td><?= htmlspecialchars($state['prices_status'] ?? 'none') ?>, <?= age($state['prices_at']) ?></td></tr>
<tr><td>Last check</td><td><?= htmlspecialchars($check['status']) ?>, <?= age($state['checked_at']) ?></td></tr>
<?php foreach ($check['sources'] as $source => $price): ?>
<tr><td><?= htmlspecialchars($source) ?></td><td>$<?= htmlspecialchars(rtrim(rtrim(number_format($price, 10, '.', ''), '0'), '.')) ?></td></tr>
<?php endforeach; ?>
<?php if (isset($check['difference'])): ?>
<tr><td>Difference</td><td><?= round($check['difference'] * 100, 1) ?>% (limit <?= round($config['max_disagreement'] * 100) ?>%)</td></tr>
<?php endif; ?>
<?php foreach ($check['errors'] as $error): ?>
<tr><td>Problem</td><td><?= htmlspecialchars($error) ?></td></tr>
<?php endforeach; ?>
</table>
<p>Prices are checked at most every <?= round($config['update_interval_seconds'] / 60) ?> minutes and are not published once they are more than <?= round($config['max_price_age_seconds'] / 60) ?> minutes old.</p>
<p>Price data from <a href="https://www.coingecko.com">CoinGecko</a> and <a href="https://coinmarketcap.com">CoinMarketCap</a>.</p>
</body>
</html>
