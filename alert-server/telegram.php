<?php
// ExchangeZ alert service: Telegram sends the alert bot's messages here (the webhook setup.php sets).
// In a private chat with the bot: /start or /code gives the chat's alert code, /newcode replaces it,
// /stop deletes it. Codes are never given out in groups.

require __DIR__ . '/lib.php';

try {
    $config = load_config();
} catch (Throwable $e) {
    http_response_code(500);
    exit;
}
// only Telegram knows the secret, so nobody else can make the bot hand out codes
if ($config['telegram_webhook_secret'] === ''
    || !hash_equals($config['telegram_webhook_secret'], $_SERVER['HTTP_X_TELEGRAM_BOT_API_SECRET_TOKEN'] ?? '')) {
    http_response_code(401);
    exit;
}

$update = json_decode((string) file_get_contents('php://input', false, null, 0, 100000), true);
$message = is_array($update) ? ($update['message'] ?? null) : null;
if (!is_array($message) || ($message['chat']['type'] ?? '') !== 'private' || !isset($message['chat']['id'])) {
    http_response_code(200); // not a private message to the bot: nothing to do
    exit;
}
$chatId = (string) $message['chat']['id'];
$chat = 'telegram:' . $chatId;
$command = strtolower(preg_replace('/@\w+$/', '', strtok(trim((string) ($message['text'] ?? '')), " \n") ?: ''));

try {
    switch ($command) {
        case '/start':
        case '/code':
            telegram_send($config, $chatId, code_message(code_for_chat($chat, false), false));
            break;
        case '/newcode':
            telegram_send($config, $chatId, code_message(code_for_chat($chat, true), true));
            break;
        case '/stop':
            telegram_send($config, $chatId, delete_chat_code($chat) ? STOPPED_MESSAGE : NO_CODE_MESSAGE);
            break;
        default:
            telegram_send($config, $chatId, "This bot sends ExchangeZ trade alerts.\n/code — your alert code\n/newcode — a new code (the old one stops working)\n/stop — delete your code");
    }
} catch (Throwable $e) {
    error_log('ExchangeZ alert service: ' . $e->getMessage());
}
http_response_code(200);
