<?php
// ExchangeZ alert service: the app calls this, through Tor, to alert a trader.
// It POSTs {"code": "...", "event": "PAYMENT_SENT"}; the trader's chat gets the event's message.
// Answers 200 when sent, 404 for an unknown code, 429 when the code's limits are reached, 502 when
// Telegram or Discord didn't take the message.

require __DIR__ . '/lib.php';

if ($_SERVER['REQUEST_METHOD'] !== 'POST') {
    respond_json(405, ['error' => 'POST only']);
    exit;
}
$request = json_decode((string) file_get_contents('php://input', false, null, 0, 2000), true);
$code = is_array($request) && is_string($request['code'] ?? null) ? $request['code'] : '';
$event = is_array($request) && is_string($request['event'] ?? null) ? $request['event'] : '';
if (!preg_match('/^[A-Za-z0-9_-]{20,100}$/', $code) || !isset(ALERT_MESSAGES[$event])) {
    respond_json(400, ['error' => 'a code and a known event are needed']);
    exit;
}

try {
    $config = load_config();
    $chat = use_code($code, $config);
    if ($chat === 'unknown') {
        respond_json(404, ['error' => 'unknown code']);
    } elseif ($chat === 'limit') {
        respond_json(429, ['error' => 'too many alerts for this code']);
    } elseif (send_to_chat($config, $chat, ALERT_MESSAGES[$event])) {
        respond_json(200, ['ok' => true]);
    } else {
        respond_json(502, ['error' => 'the message could not be delivered']);
    }
} catch (Throwable $e) {
    error_log('ExchangeZ alert service: ' . $e->getMessage());
    respond_json(500, ['error' => 'the alert service has a problem']);
}
