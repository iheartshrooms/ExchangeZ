<?php
// What the ExchangeZ app asks for: GET <price server address>/getAllMarketPrices
require __DIR__ . '/lib.php';

header('Content-Type: application/json');
header('Cache-Control: no-store');
try {
    $config = load_config();
    $state = update_if_due($config);
    echo json_encode(market_prices_response($state, $config), JSON_PRESERVE_ZERO_FRACTION);
} catch (Throwable $e) {
    error_log('ExchangeZ price server: ' . $e->getMessage());
    http_response_code(500);
    echo json_encode(['data' => [], 'error' => 'price server error']);
}
