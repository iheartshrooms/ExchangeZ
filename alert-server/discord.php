<?php
// ExchangeZ alert service: Discord sends the /alerts command here (the bot's Interactions Endpoint URL).
// /alerts code gives the user's alert code, /alerts new replaces it, /alerts stop deletes it. Answers are
// visible only to the user who asked. Every request is checked against Discord's signature.

require __DIR__ . '/lib.php';

function discord_reply(string $text): void
{
    respond_json(200, ['type' => 4, 'data' => ['content' => $text, 'flags' => 64]]); // 64: only the user sees it
}

try {
    $config = load_config();
} catch (Throwable $e) {
    http_response_code(500);
    exit;
}
$body = (string) file_get_contents('php://input', false, null, 0, 100000);
$signature = $_SERVER['HTTP_X_SIGNATURE_ED25519'] ?? '';
$timestamp = $_SERVER['HTTP_X_SIGNATURE_TIMESTAMP'] ?? '';
$valid = false;
if (preg_match('/^[0-9a-f]{128}$/', $signature) && preg_match('/^[0-9a-f]{64}$/', $config['discord_public_key'])) {
    $valid = sodium_crypto_sign_verify_detached(hex2bin($signature), $timestamp . $body, hex2bin($config['discord_public_key']));
}
// a signed request older than 5 minutes is refused too, so one copied on its way can't be sent again later
if (!$valid || !ctype_digit($timestamp) || abs(time() - (int) $timestamp) > 300) {
    http_response_code(401);
    exit;
}

$interaction = json_decode($body, true);
$type = is_array($interaction) ? ($interaction['type'] ?? 0) : 0;
if ($type === 1) {
    respond_json(200, ['type' => 1]); // Discord's check that this address answers
    exit;
}
$userId = $interaction['member']['user']['id'] ?? $interaction['user']['id'] ?? null;
if ($type !== 2 || ($interaction['data']['name'] ?? '') !== 'alerts' || !is_string($userId)) {
    discord_reply('Unknown command.');
    exit;
}
$chat = 'discord:' . $userId;
$choice = $interaction['data']['options'][0]['name'] ?? 'code';

try {
    if ($choice === 'stop') {
        discord_reply(delete_chat_code($chat) ? STOPPED_MESSAGE : NO_CODE_MESSAGE);
    } else {
        discord_reply(code_message(code_for_chat($chat, $choice === 'new'), $choice === 'new') . "\n\n" . DISCORD_DM_MESSAGE);
    }
} catch (Throwable $e) {
    error_log('ExchangeZ alert service: ' . $e->getMessage());
    discord_reply('The alert service has a problem. Try again later.');
}
