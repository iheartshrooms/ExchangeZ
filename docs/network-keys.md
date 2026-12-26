# ExchangeZ network keys

The live network has a few privileged messages that only key holders can send. Every app checks
them against public keys built into the app (`core/src/main/java/haveno/core/btcz/BtczNetworkKeys.java`),
so nobody else can fake them.

| Kind | What it's for | Where the secret key is used |
| --- | --- | --- |
| **Notices** | An urgent notice to every app (for example a security warning), and a private message to one trader | **Ctrl+M** for a notice to everyone; **Ctrl+R** in a trader's info window (click their picture) for a private message |
| **Filter** | Blocking an offer, a trader, a payment account or an old app version that's unsafe | **Ctrl+F** |
| **Arbitrator registration** | Approving one arbitrator. Each arbitrator gets their own key | The arbitrator enters it once, under **Account**, **Ctrl+R** |

Each key has two halves:

- the **public key**, which goes into the app and is safe to share;
- the **secret key**, which only its holder has. Anyone with the secret key can send that kind of
  message, so it's kept like the release signing key: on the holder's computer, with a backup, and
  never posted in chat, Telegram, Discord or GitHub.

Who holds the keys: **iheartshrooms**, for now (decided 25 December 2026, to be revisited). A second
holder can be added later by making them their own keys and listing their public keys too.

## Making the keys

Keys are made in the ExchangeZ app itself, on the holder's computer. Nothing is sent anywhere.

1. Open ExchangeZ or ExchangeZ Practice (either works; the keys don't depend on the network) and
   press **Ctrl+K** (or **Alt+K**; **Cmd+K** on a Mac). The **Make a network key** window opens.
2. Choose the kind of key, type a note if you like (such as "spare"), and click **Make a key**.
3. Click **Save the secret key to a file…** and save it somewhere private. The file holds both halves
   and says how to use it. Until it's saved, the key exists only in that window.
4. Click **Copy to clipboard** and send the **public key** to whoever builds the app. The public key
   is safe to post anywhere.
5. Back up the file: a USB stick kept somewhere safe, or a password manager.

To make now, before 0.2:

- one **notices** key and one **filter** key;
- a **spare** of each, saved to a different place (a USB stick). If a key's file is ever lost, the
  spare still works, without waiting for a new app version.

Arbitrator registration keys are made later, one for each arbitrator once they're approved.

## Adding a key to the app

A key works once an app version lists its public key. Its public key goes in the matching list in
`BtczNetworkKeys` (`MAINNET_NOTICE_KEYS`, `MAINNET_FILTER_KEYS` or
`MAINNET_ARBITRATOR_REGISTRATION_KEYS`), in a pull request like any other change, and reaches traders
with the next release.

This means **each new arbitrator needs a new app version** before they can register (as in Haveno).
Arbitrators approved before a release can all be added in that one release.

## Approving an arbitrator

1. Make an **arbitrator registration** key with the arbitrator's name as the note.
2. Send its public key to whoever builds the app, to be listed in the next version.
3. Give the saved file to that arbitrator, privately (not in a public channel). It's only for them.
4. Once the version listing it is out, the arbitrator registers (see the guide's
   [arbitrator page](https://iheartshrooms.github.io/ExchangeZ/arbitrators.html)).

To remove an arbitrator, take their key out of the list in the next version. Until then, the filter
(**Ctrl+F**) can block them at once.

## If a secret key is lost or copied

- **Lost:** use the spare, and make a new key (with a new spare) for the next version.
- **Copied, or might have been:** don't use it again. Make a new key, take the old public key out of
  the list, and release a new version straight away. Until then, a notice signed with the other
  notices key can warn traders.
