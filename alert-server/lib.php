<?php
// ExchangeZ alert service: shared code. Not opened directly from the web.

// what each alert says; the app sends only the event's name, so the wording lives here
const ALERT_MESSAGES = [
    'OFFER_TAKEN' => 'ExchangeZ: one of your offers was taken. Open ExchangeZ to follow the trade.',
    'PAYMENT_CAN_BE_SENT' => 'ExchangeZ: the trade deposits are confirmed. You can send the payment now.',
    'PAYMENT_SENT' => 'ExchangeZ: the buyer marked the payment as sent. Check that it arrived, then confirm it in ExchangeZ.',
    'TRADE_COMPLETED' => 'ExchangeZ: a trade is complete.',
    'NEW_MESSAGE' => 'ExchangeZ: you have a new message in a trade or dispute chat.',
    'DISPUTE_OPENED' => 'ExchangeZ: a dispute was opened. Open ExchangeZ to see it.',
    'DISPUTE_CLOSED' => 'ExchangeZ: a dispute was closed. Open ExchangeZ to see the result.',
    'PERIOD_HALF' => 'ExchangeZ: a trade has used half of its time.',
    'PERIOD_OVER' => 'ExchangeZ: a trade\'s time is up. Open ExchangeZ; a dispute can be opened now.',
    'TEST' => 'ExchangeZ: test alert. Trade alerts will come here.',
];

function load_config(): array
{
    $file = __DIR__ . '/config.php';
    if (!is_file($file)) {
        throw new RuntimeException('config.php is missing: copy config.example.php to config.php');
    }
    return require $file;
}

function respond_json(int $status, array $body): void
{
    http_response_code($status);
    header('Content-Type: application/json');
    header('Cache-Control: no-store');
    echo json_encode($body);
}

// ---------------------------------------------------------------- the code store

// Runs $change on the saved codes while holding a lock, saves what it leaves if it changed anything, and
// returns its result. The store maps each code to its chat; it is a small file in the data folder, which the
// web can't open. With $readOnly, only a shared lock is taken and nothing is saved.
function with_store(callable $change, bool $readOnly = false)
{
    $file = __DIR__ . '/data/codes.json';
    $lock = fopen(__DIR__ . '/data/codes.lock', 'c');
    if ($lock === false || !flock($lock, $readOnly ? LOCK_SH : LOCK_EX)) {
        throw new RuntimeException('cannot lock the data folder; check that the website can write to it');
    }
    try {
        if (is_file($file)) {
            $text = file_get_contents($file);
            $store = $text === false ? null : json_decode($text, true);
            // never start again from nothing over a file that is there but can't be read: that would lose every code
            if (!is_array($store) || !isset($store['codes'], $store['chats'])) {
                throw new RuntimeException('the code store data/codes.json cannot be read');
            }
        } else {
            $store = ['codes' => [], 'chats' => []];
        }
        $before = json_encode($store);
        $result = $change($store);
        if ($readOnly) {
            return $result;
        }
        // alert times older than a day are kept for no code (the privacy page promises it)
        $dayAgo = time() - 86400;
        foreach ($store['codes'] as $code => $entry) {
            $store['codes'][$code]['sent'] = array_values(array_filter($entry['sent'] ?? [], fn($t) => $t > $dayAgo));
        }
        $after = json_encode($store);
        if ($after === false) {
            throw new RuntimeException('cannot encode the code store');
        }
        if ($after !== $before) {
            $tmp = $file . '.tmp';
            if (file_put_contents($tmp, $after) !== strlen($after) || !rename($tmp, $file)) {
                throw new RuntimeException('cannot write to the data folder');
            }
        }
        return $result;
    } finally {
        flock($lock, LOCK_UN);
        fclose($lock);
    }
}

// a long secret code: XZ followed by 32 random letters, digits, - and _
function new_code(): string
{
    return 'XZ' . rtrim(strtr(base64_encode(random_bytes(24)), '+/', '-_'), '=');
}

// The chat's code, made if it has none (or always a new one with $renew). $chat is e.g. "telegram:12345".
function code_for_chat(string $chat, bool $renew): string
{
    return with_store(function (array &$store) use ($chat, $renew) {
        $old = $store['chats'][$chat] ?? null;
        if ($old !== null && !$renew && isset($store['codes'][$old])) {
            return $old;
        }
        if ($old !== null) {
            unset($store['codes'][$old]);
        }
        $code = new_code();
        $store['codes'][$code] = ['chat' => $chat, 'created' => time(), 'sent' => []];
        $store['chats'][$chat] = $code;
        return $code;
    });
}

// forgets the chat's code; returns whether it had one
function delete_chat_code(string $chat): bool
{
    return with_store(function (array &$store) use ($chat) {
        $code = $store['chats'][$chat] ?? null;
        unset($store['chats'][$chat]);
        if ($code === null) {
            return false;
        }
        unset($store['codes'][$code]);
        return true;
    });
}

// Looks up a code and counts an alert against its limits: returns its chat, or 'unknown' or 'limit'.
function use_code(string $code, array $config): string
{
    // an unknown code (most often a mistyped one, or someone guessing) is answered under a shared lock, without a write
    $known = with_store(fn(array &$store) => isset($store['codes'][$code]), true);
    if (!$known) {
        return 'unknown';
    }
    return with_store(function (array &$store) use ($code, $config) {
        if (!isset($store['codes'][$code])) {
            return 'unknown';
        }
        $now = time();
        $sent = array_values(array_filter($store['codes'][$code]['sent'], fn($t) => $t > $now - 86400));
        $lastMinute = count(array_filter($sent, fn($t) => $t > $now - 60));
        if ($lastMinute >= $config['max_alerts_per_minute'] || count($sent) >= $config['max_alerts_per_day']) {
            $store['codes'][$code]['sent'] = $sent;
            return 'limit';
        }
        $sent[] = $now;
        $store['codes'][$code]['sent'] = $sent;
        return $store['codes'][$code]['chat'];
    });
}

// ---------------------------------------------------------------- Telegram and Discord

// POSTs JSON and decodes the JSON answer; returns [status, body]
function post_json(string $url, array $body, array $headers = [], string $method = 'POST'): array
{
    $curl = curl_init($url);
    curl_setopt_array($curl, [
        CURLOPT_RETURNTRANSFER => true,
        CURLOPT_CUSTOMREQUEST => $method,
        CURLOPT_POSTFIELDS => json_encode($body),
        CURLOPT_TIMEOUT => 20,
        CURLOPT_CONNECTTIMEOUT => 10,
        CURLOPT_HTTPHEADER => array_merge(['Content-Type: application/json'], $headers),
        CURLOPT_USERAGENT => 'ExchangeZ alert service (https://github.com/iheartshrooms/ExchangeZ, 1)',
    ]);
    $answer = curl_exec($curl);
    $status = (int) curl_getinfo($curl, CURLINFO_RESPONSE_CODE);
    curl_close($curl);
    $json = is_string($answer) ? json_decode($answer, true) : null;
    return [$answer === false ? 0 : $status, is_array($json) ? $json : []];
}

function telegram_send(array $config, string $chatId, string $text): bool
{
    [$status] = post_json($config['telegram_api'] . '/bot' . $config['telegram_bot_token'] . '/sendMessage',
        ['chat_id' => $chatId, 'text' => $text, 'disable_web_page_preview' => true]);
    return $status === 200;
}

// a Discord DM: opens (or reuses) the DM channel with the user, then sends the message
function discord_send(array $config, string $userId, string $text): bool
{
    $auth = ['Authorization: Bot ' . $config['discord_bot_token']];
    [$status, $channel] = post_json($config['discord_api'] . '/users/@me/channels', ['recipient_id' => $userId], $auth);
    if ($status !== 200 || !isset($channel['id'])) {
        return false;
    }
    [$status] = post_json($config['discord_api'] . '/channels/' . $channel['id'] . '/messages', ['content' => $text], $auth);
    return $status === 200;
}

function send_to_chat(array $config, string $chat, string $text): bool
{
    [$platform, $id] = explode(':', $chat, 2);
    return $platform === 'telegram' ? telegram_send($config, $id, $text) : discord_send($config, $id, $text);
}

// what the bots say about codes, shared by Telegram and Discord
function code_message(string $code, bool $renewed): string
{
    return ($renewed ? "Your new ExchangeZ alert code (the old one no longer works):\n\n" : "Your ExchangeZ alert code:\n\n")
        . $code . "\n\n"
        . "In ExchangeZ, open Settings → Alerts, paste this code and click \"Send a test alert\".\n"
        . "Keep it secret: anyone with it can send you these alerts. Alerts never include amounts, addresses or payment details.\n"
        . "Privacy: https://iheartshrooms.github.io/ExchangeZ/privacy.html";
}

const DISCORD_DM_MESSAGE = "Alerts come as direct messages from this bot, which only reach you while you stay in this server and allow direct messages from its members. "
    . "To check: click the server's name at the top left, then Privacy Settings, and switch on Direct Messages.";

const STOPPED_MESSAGE = 'Your ExchangeZ alert code is deleted, so no more alerts will come here. Ask for a new code at any time.';
const NO_CODE_MESSAGE = 'You have no ExchangeZ alert code.';
