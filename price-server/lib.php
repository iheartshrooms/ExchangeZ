<?php
// ExchangeZ price server: fetches the BTCZ price from CoinGecko and CoinMarketCap, checks that
// they agree, and saves the result for getAllMarketPrices.php. Not opened directly from the web.

const BASE_CURRENCY = 'BTCZ';

// CoinGecko lists these units beside real currencies; they are not tradable currencies
const SKIPPED_CURRENCIES = ['BITS', 'SATS'];

function load_config(): array
{
    $file = __DIR__ . '/config.php';
    if (!is_file($file)) {
        throw new RuntimeException('config.php is missing: copy config.example.php to config.php');
    }
    return require $file;
}

function data_file(string $name): string
{
    return __DIR__ . '/data/' . $name;
}

// GETs a URL and decodes its JSON, or returns an error message
function http_get_json(string $url, array $headers): array
{
    $curl = curl_init($url);
    curl_setopt_array($curl, [
        CURLOPT_RETURNTRANSFER => true,
        CURLOPT_TIMEOUT => 20,
        CURLOPT_CONNECTTIMEOUT => 10,
        CURLOPT_HTTPHEADER => array_merge(['Accept: application/json'], $headers),
        CURLOPT_USERAGENT => 'ExchangeZ price server',
    ]);
    $body = curl_exec($curl);
    $status = curl_getinfo($curl, CURLINFO_RESPONSE_CODE);
    $error = curl_error($curl);
    curl_close($curl);
    if ($body === false) {
        return ['error' => 'could not connect: ' . $error];
    }
    if ($status !== 200) {
        return ['error' => 'HTTP ' . $status];
    }
    $json = json_decode($body, true);
    if (!is_array($json)) {
        return ['error' => 'not JSON'];
    }
    return ['json' => $json];
}

function is_valid_price($price): bool
{
    return (is_int($price) || is_float($price)) && is_finite((float) $price) && $price > 0;
}

// BTCZ in every currency CoinGecko lists, by upper-case currency code
function fetch_coingecko(array $config): array
{
    $headers = $config['coingecko_api_key'] !== '' ? ['x-cg-demo-api-key: ' . $config['coingecko_api_key']] : [];
    $result = http_get_json($config['coingecko_url'], $headers);
    if (isset($result['error'])) {
        return ['ok' => false, 'error' => 'CoinGecko: ' . $result['error']];
    }
    $current = $result['json']['market_data']['current_price'] ?? null;
    if (!is_array($current)) {
        return ['ok' => false, 'error' => 'CoinGecko: no market_data.current_price in the response'];
    }
    $prices = [];
    foreach ($current as $code => $price) {
        $code = strtoupper((string) $code);
        if (in_array($code, SKIPPED_CURRENCIES, true) || $code === BASE_CURRENCY || !is_valid_price($price)) {
            continue;
        }
        $prices[$code] = (float) $price;
    }
    if (!isset($prices['USD'])) {
        return ['ok' => false, 'error' => 'CoinGecko: no US dollar price'];
    }
    return ['ok' => true, 'prices' => $prices];
}

// BTCZ in US dollars from CoinMarketCap (its free plan gives one currency per call)
function fetch_coinmarketcap(array $config): array
{
    if ($config['coinmarketcap_api_key'] === '') {
        return ['ok' => false, 'error' => 'CoinMarketCap: no API key set', 'not_configured' => true];
    }
    $result = http_get_json($config['coinmarketcap_url'], ['X-CMC_PRO_API_KEY: ' . $config['coinmarketcap_api_key']]);
    if (isset($result['error'])) {
        return ['ok' => false, 'error' => 'CoinMarketCap: ' . $result['error']];
    }
    // data is keyed by CoinMarketCap's id when asking by slug; take the BitcoinZ entry
    $data = $result['json']['data'] ?? null;
    if (!is_array($data)) {
        return ['ok' => false, 'error' => 'CoinMarketCap: no data in the response'];
    }
    foreach ($data as $entry) {
        if (isset($entry[0]) && is_array($entry[0])) {
            $entry = $entry[0]; // some versions return a list per symbol
        }
        if (strtoupper((string) ($entry['symbol'] ?? '')) !== BASE_CURRENCY) {
            continue;
        }
        $usd = $entry['quote']['USD']['price'] ?? null;
        if (is_valid_price($usd)) {
            return ['ok' => true, 'usd' => (float) $usd];
        }
    }
    return ['ok' => false, 'error' => 'CoinMarketCap: no BTCZ US dollar price in the response'];
}

/**
 * Combines both sources into one set of prices:
 * - both work and agree within max_disagreement: the US dollar price is their average, and every other
 *   currency is CoinGecko's price scaled by the same amount, so all currencies stay consistent
 * - only one works: that one alone
 * - they disagree, or neither works: no prices
 */
function combine_prices(array $coingecko, array $coinmarketcap, array $config): array
{
    $errors = array_values(array_filter([$coingecko['error'] ?? null, $coinmarketcap['error'] ?? null]));
    if ($coingecko['ok'] && $coinmarketcap['ok']) {
        $a = $coingecko['prices']['USD'];
        $b = $coinmarketcap['usd'];
        $difference = abs($a - $b) / min($a, $b);
        if ($difference > $config['max_disagreement']) {
            return ['status' => 'disagree', 'prices' => [], 'difference' => $difference, 'errors' => $errors,
                    'sources' => ['coingecko' => $a, 'coinmarketcap' => $b]];
        }
        $factor = (($a + $b) / 2) / $a;
        $prices = [];
        foreach ($coingecko['prices'] as $code => $price) {
            $prices[$code] = $price * $factor;
        }
        return ['status' => 'average', 'prices' => $prices, 'difference' => $difference, 'errors' => $errors,
                'sources' => ['coingecko' => $a, 'coinmarketcap' => $b]];
    }
    if ($coingecko['ok']) {
        return ['status' => 'coingecko only', 'prices' => $coingecko['prices'], 'errors' => $errors,
                'sources' => ['coingecko' => $coingecko['prices']['USD']]];
    }
    if ($coinmarketcap['ok']) {
        return ['status' => 'coinmarketcap only', 'prices' => ['USD' => $coinmarketcap['usd']], 'errors' => $errors,
                'sources' => ['coinmarketcap' => $coinmarketcap['usd']]];
    }
    return ['status' => 'unavailable', 'prices' => [], 'errors' => $errors, 'sources' => []];
}

/**
 * With only one site working there is nothing to check its price against, so a sudden big move
 * (a site's glitch, or a thin market pushed for a moment) is held back until it has lasted for
 * jump_confirm_checks checks in a row. Returns true while a jump is being held; notes it in $state.
 * Prices both sites agree on are always used.
 */
function hold_single_source_jump(array &$state, array $combined, array $config): bool
{
    $maxJump = $config['max_single_source_jump'] ?? 0.5;
    $confirmChecks = $config['jump_confirm_checks'] ?? 3;
    $new = $combined['prices']['USD'] ?? null;
    $old = $state['prices']['USD'] ?? null;
    $fresh = $state['prices_at'] > 0 && time() - $state['prices_at'] <= $config['max_price_age_seconds'];
    if ($combined['status'] === 'average' || !is_valid_price($new) || !is_valid_price($old) || !$fresh
            || abs($new - $old) / min($new, $old) <= $maxJump) {
        unset($state['held_jump']);
        return false;
    }
    // the same new level seen again counts towards confirming it; a different level starts over
    $held = $state['held_jump'] ?? null;
    if (is_array($held) && is_valid_price($held['usd'] ?? null) && abs($new - $held['usd']) / min($new, $held['usd']) <= 0.1) {
        $held['checks']++;
    } else {
        $held = ['usd' => $new, 'since' => time(), 'checks' => 1];
    }
    if ($held['checks'] >= $confirmChecks) {
        unset($state['held_jump']);
        return false;
    }
    $held['usd'] = $new;
    $state['held_jump'] = $held;
    $state['last_check']['status'] .= ', big move held back';
    return true;
}

function read_state(): array
{
    $json = @file_get_contents(data_file('state.json'));
    $state = $json === false ? null : json_decode($json, true);
    return is_array($state) ? $state : ['checked_at' => 0, 'prices_at' => 0, 'prices' => []];
}

function write_state(array $state): void
{
    $tmp = data_file('state.json.' . getmypid() . '.tmp');
    if (file_put_contents($tmp, json_encode($state, JSON_PRESERVE_ZERO_FRACTION | JSON_PRETTY_PRINT)) === false
            || !rename($tmp, data_file('state.json'))) {
        @unlink($tmp);
        throw new RuntimeException('cannot write to the data folder: check that it is writable');
    }
}

/**
 * Asks the price sites again if the last check is older than update_interval_seconds (or $force),
 * so the sites are asked at most once per interval however often the app asks. A lock makes sure
 * only one request checks at a time. New prices replace the old ones only when usable; otherwise
 * the old ones stay until they are too old (max_price_age_seconds).
 */
function update_if_due(array $config, bool $force = false): array
{
    $state = read_state();
    if (!$force && time() - $state['checked_at'] < $config['update_interval_seconds']) {
        return $state;
    }
    $lock = fopen(data_file('update.lock'), 'c');
    if ($lock === false || !flock($lock, LOCK_EX | LOCK_NB)) {
        return $state; // another request is checking right now
    }
    try {
        $state = read_state();
        if (!$force && time() - $state['checked_at'] < $config['update_interval_seconds']) {
            return $state;
        }
        $combined = combine_prices(fetch_coingecko($config), fetch_coinmarketcap($config), $config);
        $state['checked_at'] = time();
        $state['last_check'] = $combined;
        if (count($combined['prices']) > 0 && !hold_single_source_jump($state, $combined, $config)) {
            $state['prices'] = $combined['prices'];
            $state['prices_at'] = time();
            $state['prices_status'] = $combined['status'];
        }
        write_state($state);
        return $state;
    } finally {
        flock($lock, LOCK_UN);
        fclose($lock);
    }
}

// The prices in the format Haveno's app expects from a price server, or none if they are too old
function market_prices_response(array $state, array $config): array
{
    $data = [];
    $fresh = $state['prices_at'] > 0 && time() - $state['prices_at'] <= $config['max_price_age_seconds'];
    if ($fresh) {
        foreach ($state['prices'] as $code => $price) {
            $data[] = [
                'currencyCode' => $code,
                'baseCurrencyCode' => BASE_CURRENCY,
                'counterCurrencyCode' => $code,
                'price' => (float) $price,
                'timestampMs' => (float) ($state['prices_at'] * 1000),
                'provider' => $state['prices_status'] ?? '',
            ];
        }
    }
    return ['data' => $data];
}
