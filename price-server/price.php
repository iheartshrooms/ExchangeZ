<?php
// A simple BTCZ price for community tools: GET price.php, or price.php?currency=EUR for one currency.
require __DIR__ . '/lib.php';

header('Content-Type: application/json');
header('Access-Control-Allow-Origin: *'); // web pages on other sites may read it
header('Cache-Control: public, max-age=60');
try {
    $config = load_config();
    $state = update_if_due($config);
    $prices = [];
    foreach (market_prices_response($state, $config)['data'] as $entry) {
        $prices[$entry['counterCurrencyCode']] = $entry['price'];
    }
    if (count($prices) === 0) {
        http_response_code(503);
        echo json_encode(['error' => 'no current BTCZ price']);
        exit;
    }
    $response = [
        'symbol' => BASE_CURRENCY,
        'usd' => $prices['USD'] ?? null,
        'source' => $state['prices_status'] ?? '',
        'updated' => gmdate('Y-m-d\TH:i:s\Z', $state['prices_at']),
        'updatedUnix' => $state['prices_at'],
        'attribution' => 'Price data from CoinGecko and CoinMarketCap',
    ];
    $currency = strtoupper(trim((string) ($_GET['currency'] ?? '')));
    if ($currency !== '') {
        if (!isset($prices[$currency])) {
            http_response_code(404);
            echo json_encode(['error' => 'no BTCZ price in ' . $currency]);
            exit;
        }
        $response['currency'] = $currency;
        $response['price'] = $prices[$currency];
    } else {
        $response['prices'] = $prices;
    }
    echo json_encode($response, JSON_PRESERVE_ZERO_FRACTION | JSON_PRETTY_PRINT);
} catch (Throwable $e) {
    error_log('ExchangeZ price server: ' . $e->getMessage());
    http_response_code(500);
    echo json_encode(['error' => 'price server error']);
}
