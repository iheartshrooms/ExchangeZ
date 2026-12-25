# Pre-release review (before 0.1.0)

Before the first preview release, five reviewers each read one part of ExchangeZ on their own, without seeing the others' notes or the earlier work: swaps, escrow trades, updates and releases, the PHP services (trade alerts and prices), and practice mode with the BitcoinZ node. This page lists what they found and what was done about it, so later reviews can start from here.

This was a review by AI reviewers working on the code, not the independent security review planned before launch (PORTING step 22).

## Fixed

| Part | Finding | Fixed in |
| --- | --- | --- |
| Swaps | The secret in a claim was missed when the script used small-number opcodes, so a buyer could fail to claim | `swap-safety` |
| Swaps | Looking for the claim only in the last few transactions could miss it; now reads every wallet transaction since the lock's block | `swap-safety` |
| Swaps | A seller's refund racing the buyer's claim: the seller now claims with the secret if the buyer's claim shows up first | `swap-safety` |
| Swaps | A buyer's claim that never confirms is dropped so the buyer can still refund in time | `swap-safety` |
| Swaps | Lock times too tight: the buyer's lock is now 24 hours, the seller locks only with 18 hours left on it, and the buyer claims only with 6 hours left on its own | `swap-safety` |
| Swaps | A seller's lock prepared but not sent is checked again before sending | `swap-safety` |
| Swaps | A settled swap kept being watched; now marked settled | `swap-safety` |
| Escrow | The arbitrator broadcast deposits without checking their inputs were still unspent, which could leave a trade stuck | `escrow-safety` |
| Escrow | A payout could be recorded before it was broadcast, or accepted while not fully signed | `escrow-safety` |
| Escrow | A payout address equal to another party's or the escrow's was accepted | `escrow-safety` |
| Escrow | Reopening a dispute or resetting "payment sent" kept an unpublished payout's ID | `escrow-safety` |
| Updates | Installers were downloaded into the shared Downloads folder and could be swapped before running; now a private folder, deleted unless the signature checks, and the installer's SHA-256 is checked again just before it runs | `prerelease-fixes` |
| Updates | An update named in a signed alert downloaded without Tor | `prerelease-fixes` |
| Updates | Signature checks accepted any signature type and hash; now only a signature of the file's bytes, SHA-256 or stronger, by the primary key or a subkey allowed to sign | `prerelease-fixes` |
| Updates | No limit on download size; now 1 GB | `prerelease-fixes` |
| Releases | The build job could write to the repository, and draft releases could come from any branch | `linux-mac-installers` |
| Releases | The AppImage runtime was downloaded unpinned; now a fixed release with its SHA-256 checked | `linux-mac-installers` |
| Releases | No way to check the installers before signing; the build now prints each one's SHA-256 and `docs/releasing.md` says to compare | `linux-mac-installers` |
| Alerts | An unknown code was written to the store; now refused without a write | `trade-alerts` |
| Alerts | A store that couldn't be read was wiped; now the request fails and the store is kept | `trade-alerts` |
| Alerts | Old "sent" times piled up; now pruned after a day | `trade-alerts` |
| Alerts | Discord requests were accepted however old; now refused after 5 minutes | `trade-alerts` |
| Alerts | Alert codes were written to the app's log; request bodies are now logged only by length | `trade-alerts` |
| Alerts | With no Tor, alerts went out directly; now refused unless the alert service is on this computer | `trade-alerts` |
| Alerts | Practice mode sent real alerts; now it doesn't, unless the alert service is on this computer | `trade-alerts` |
| Websites | `.htaccess` blocked `config.php` but not backups like `config.php.bak`, lock or temporary files | `trade-alerts` |
| Websites | `setup.php` showed the server's folder path on an error | `trade-alerts` |
| Alerts | The guide's privacy wording promised more than the service does | `trade-alerts` |
| Prices | With only one price site working, one glitch could move every market-price offer; now a move over 50% must last 3 checks | `prerelease-fixes` |
| Practice | Practice mode could be pointed at the real app's folder, and "Start practice over" would then empty it | `prerelease-fixes` |
| Practice | The real app and practice mode starting at once could both download the node's parameter files into the same file | `prerelease-fixes` |
| Practice | The 777 MB parameter files were hashed again at every start of every practice node; now remembered once checked | `prerelease-fixes` |
| Practice | Practice mode's node used the test network's port, so it couldn't run beside a test-network app | `prerelease-fixes` |
| Practice | Robots ran out of coins and stopped taking offers | `prerelease-fixes` |
| Practice | "Start at login" was offered in practice mode and test networks | `linux-mac-installers` |
| Wording | The first-start security tip pointed to a "Wallet seed" section that ExchangeZ doesn't have; it now points to Account password and Backup | `prerelease-fixes` |
| Float fund | On mainnet, a setting could change the float fund's address, which would only make offers fail | `prerelease-fixes` |

## Left for later, on purpose

| Part | Finding | Why later |
| --- | --- | --- |
| Escrow | The arbitrator signs the deposit first, before the traders | Changing the order touches the whole protocol; worth doing with the security review |
| Escrow | No recovery path if a deposit never confirms | Rare (needs fees far too low); arbitrators can help by hand |
| Escrow | A buyer can pay after 5 confirmations | Kept, decided by iheartshrooms: the app already makes 10 (about 25 minutes) the normal wait. Payment details stay hidden and the payment deadline only starts at 10. Paying at 5 takes a deliberate "show payment details early" click |
| Swaps | A swap claim's fee can't be raised once sent | Needs replace-by-fee or child-pays-for-parent; fees are set with headroom for now |
| Swaps | No minimum swap size | Very small swaps can cost more in fees than they're worth; the app shows the fees |
| Prices | BTCZ priced in BTC is about 0.0000000003, below the app's 8 decimal places | Swaps use their own price; BTCZ-for-BTC payment offers need a fix before they're useful |
| Practice | Stand-in swap nodes in practice mode have no password | They listen only on this computer and hold pretend coins |
| Practice | "Start practice over" can leave practice nodes running until the app closes | They stop when the app closes |
| Alerts | While one of the app's own popups has the focus, the app counts the trader as away, so an alert can arrive for news the popup is already showing | Counting popups as "here" risks missing alerts on systems where a new popup takes the focus by itself; an extra alert is the safer mistake |
| Nodes | A whole trade on a pruned BitcoinZ node is untested | Needs mainnet or testnet, where blocks are actually deleted |

## Seen working in practice mode

With all the open pull requests merged together (trade alerts, Linux and Mac installers, swap safety, escrow safety and these fixes), on BitcoinZ 2.3.1 nodes: three Zelle trades with the robots, one finished normally (payment confirmed, payout confirmed) and two settled by the robot arbitrator after the time ran out. Every trade alert was sent at least once to a stand-in Telegram, including the two not seen before: "the buyer marked the payment as sent" and "half of the time is used". Practice mode used its own folder and port 41979, and "Start at login" was greyed out in practice mode.

Not run yet: an atomic swap in practice mode with the swap fixes, and a trade on the real network.

## Checked, nothing found

- No secrets (keys, tokens, passwords) in the repository or its history.
- Float fund wording never says or implies who owns the fund's wallet.
- The release signing key never leaves iheartshrooms's computer; CI only builds and checks.
