<?php
// Optional: run from a scheduled task (cron job) every few minutes to keep prices fresh even when
// nobody is asking. Without it, prices are refreshed when the app asks and they are due.
if (PHP_SAPI !== 'cli') {
    http_response_code(404);
    exit;
}
require __DIR__ . '/lib.php';
$state = update_if_due(load_config(), in_array('--force', $argv, true));
echo ($state['last_check']['status'] ?? 'not checked') . PHP_EOL;
