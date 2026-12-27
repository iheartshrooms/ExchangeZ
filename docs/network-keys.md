# ExchangeZ network keys

The live network has a few privileged messages that only key holders can send. Every app checks
them against public keys built into the app (`core/src/main/java/haveno/core/btcz/BtczNetworkKeys.java`),
so nobody else can fake them.

| Kind | What it's for | Where the secret key is used |
| --- | --- | --- |
| **Notices** | An urgent notice to every app (for example a security warning), and a private message to one trader | **Ctrl+M** for a notice to everyone; **Ctrl+R** in a trader's info window (click their picture) for a private message |
| **Filter** | Blocking an offer, a trader, a payment account or an old app version that's unsafe | **Ctrl+F** |
| **Arbitrator registration** | Approving one arbitrator. Each arbitrator gets their own key | The arbitrator enters it once, under **Account**, **Ctrl+R** |
| **Helper's notices** / **Helper's filter** | The same as notices or the filter, for someone who helps run the network, a level below the owner (see [Helpers](#helpers)) | Ctrl+M, or Ctrl+F |

Each key has two halves:

- the **public key**, which goes into the app and is safe to share;
- the **secret key**, which only its holder has. Anyone with the secret key can send that kind of
  message, so it's kept like the release signing key: on the holder's computer, with a backup, and
  never posted in chat, Telegram, Discord or GitHub.

Who holds the keys is kept private and isn't written here. A second holder can be added by making them
their own keys and listing their public keys too.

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

To remove an arbitrator at once, switch their registration key off (see below), and take it out of the
list in the next version.

## Keeping the filter alive

A published filter lasts 180 days on the network. The app that published it renews it by itself
whenever it runs (it checks every 6 hours and renews a filter more than a week old), so it never runs
out as long as that app is opened at least once every few months. Renewing doesn't need the filter
key: it uses the app's own network identity, which signed the filter's network entry. A filter that
ran out while the app was closed is published again, unchanged, the next time it runs. Once a newer
filter replaces it, the old one isn't renewed. An app with a different data folder (a new computer, or
app data deleted) has a different identity and can't renew it: publish the filter again there with Ctrl+F.

## Switching a key off

The owner's filter can switch off any network key at once, in every app, without waiting for a new app
version: in **Ctrl+F**, with an owner filter key, put the key's **public** key in **Switched-off network
keys** and publish the filter. Apps then ignore notices, filters and arbitrator registrations made with
that key. (A filter can't switch off the key that signs it.) The next app version can take the key out
of the list for good.

## Helpers

A helper is someone who sends notices or keeps the filter up to date, a level below the owner. Make them
a **Helper's notices** key and/or a **Helper's filter** key, list the public keys in the next version
(`MAINNET_HELPER_NOTICE_KEYS`, `MAINNET_HELPER_FILTER_KEYS`), and give each file to the helper privately.
A helper's key works like the owner's key of the same kind, with two differences:

- only a filter signed with an **owner** key can switch keys off. A helper's filter can't switch off any
  key, so it can't switch off the owner's keys, or switch its own key back on;
- the owner can switch a helper's key off at once (see above).

To let a helper approve arbitrators, give them a few spare **arbitrator registration** keys listed in an
app version: they hand one to each new arbitrator, with no new version needed. The owner can switch off
any arbitrator's registration key at once, the same way.

## If a secret key is lost or copied

- **Lost:** use the spare, and make a new key (with a new spare) for the next version.
- **Copied, or might have been:** switch it off at once with your filter (signed with your other
  filter key, if it's the filter key that was copied), make a new key, and take the old public key out
  of the list in the next version.
