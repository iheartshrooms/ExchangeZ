# Releasing ExchangeZ

How a new version of ExchangeZ gets from the code to traders' computers. The installers are built on
GitHub, but they're **signed on the release key holder's own computer**. The release key never goes on
GitHub, in a chat, or anywhere online.

The app checks for new versions once a day. It offers only **published** releases, and it installs an
update only if the installer's signature comes from the ExchangeZ release key built into the app. So a
release is safe to prepare in steps: nobody is offered it until it's signed and published.

## Once: make the release key (Windows)

Done on 2026-12-24: the ExchangeZ release key is `32028B3D F88C1109 83199CB2 B092D7B5 05F49043`
("ExchangeZ releases", RSA 4096, valid until 2040-12-24). These steps are kept for making a
replacement key, should one ever be needed.

1. Install **Gpg4win** from [gpg4win.org](https://www.gpg4win.org). The download page asks for a
   donation; you can choose $0. Keep the default parts, which include **Kleopatra**.
2. Open **Kleopatra** and choose **File → New OpenPGP Key Pair**.
   - Name: `ExchangeZ releases`. Email: leave empty, or use one you don't mind being public.
   - Tick **Protect the generated key with a passphrase**.
   - Click **Advanced Settings** and choose **RSA, 4096 bits**. (The default key type works too; RSA
     works with every tool that might check a signature.) Set **Valid until** to a date a few years
     ahead, or leave it unticked for no end date.
   - Click **OK**, then **Create**, and enter a strong passphrase. Write the passphrase down and keep
     it with the backup below.
3. **Back up the key** before anything else. In the list, right-click the new key and choose
   **Backup Secret Keys…** (on older versions: **Export Secret Keys…**). Save the file to **two USB
   sticks**, kept in different places. Without the key, no future update can be signed, and traders
   would have to download new versions by hand.
4. **Export the public key**. Right-click the key and choose **Export…**. This makes a small `.asc`
   file that is safe to share: it can only *check* signatures, not make them.
5. **Send the public key's `.asc` file** to whoever builds the app (it's fine to post in the chat
   or attach to a GitHub pull request). It gets built into the app as
   `desktop/src/main/resources/keys/<FINGERPRINT>.asc`, with its fingerprint pinned in
   `HavenoInstaller.java`. Kleopatra shows the fingerprint under **Details**. Read it out on a
   second channel (e.g. Telegram as well as GitHub), so a swapped key would be noticed.

The secret key's file and the passphrase are the only things to keep private. Never send them to
anyone, including whoever builds the app.

## Before a release

A short documentation check, done before every release so the words match the app. Each item is quick when nothing changed:

- **README:** the status list (what works, what's untested, what's still to do) and the preview warning still match the release.
- **The guide:** pages and screenshots match what traders and arbitrators see in this version. Changes are meant to update the guide in the same pull request; this is the last look. Check the guide's front-page status note too.
- **DESIGN.md:** decisions made since the last release are reflected, and answered open questions are ticked.
- **docs/:** anything that says how to build, release or run ExchangeZ still works.
- **SECURITY.md and CONTRIBUTING.md:** links and contact routes still work.
- **Translations:** any language a translator has brought up to date can lose its "partly translated" mark (`LanguageUtil.isPartlyTranslated`).
- **Chain copy:** if a chain copy addition was published since the last release, its lines from `chain-copy-info.txt` are in `BtczBootstrap.java` ([docs/chain-copy.md](chain-copy.md)).
- **Electrum checkpoints:** on GitHub, open **Actions → Update Electrum checkpoints → Run workflow**. It adds newer Bitcoin and Litecoin checkpoints (block hashes two block explorers agree on) to `electrum-checkpoints.txt` and opens a pull request: merge it before building. Traders on public servers then check fewer block headers when they start. If the pull request isn't opened, the run's summary names the branch to open it from. The BitcoinZ checkpoint is added by hand, from a BitcoinZ node of the current version that is in sync: a line `BTCZ main <height> <hash>` with a block some 100 blocks deep (`bitcoinz-cli getblockhash <height>`), ideally checked against an Electrum server too (it must be after block 1860180, or ExchangeZ ignores it).
- **Release notes:** list what's new, what's fixed, and anything traders must do, in plain words.

## Each release

1. **Set the version.** The new version number goes in `common/src/main/java/haveno/common/app/Version.java`
   (`VERSION`) and in `gradle/libs.versions.toml` (`haveno-desktop`, which names the installers), and to
   match, in `SeedNodeMain.java` and `RelayMain.java` (`VERSION`), with a new `<release>` line
   (version and date) at the top of the list in `desktop/package/linux/exchange.haveno.Haveno.metainfo.xml`
   (what Linux software centers show), in
   a pull request like any other change. It must be higher than the last release, or installers
   won't upgrade. Merge it. (If the two numbers differ, the draft release step fails, which shows
   the mistake before anything is published.)
2. **Build the draft release.** On GitHub, open **Actions → CI → Run workflow**, choose the
   `master` branch, tick **Make a draft release**, and click **Run workflow**. When all the builds
   finish (about an hour), a **draft** release named `ExchangeZ <version>` appears under
   **Releases**, with the installers attached. Only people who can edit the repository can see a
   draft.
   If a build fails or is cancelled, click **Re-run failed jobs** on that run: the files it builds
   are added to the same draft, and the notes and signatures already there stay.
3. **Download the installers.** Open the draft release (**Releases → Edit**) and download each
   installer: Windows (`exchangez-v0.2.0-windows-x86_64-installer.exe`), Linux (`.deb`, `.rpm` and
   `.AppImage`) and macOS (`.dmg`, one for Apple Silicon Macs, `aarch64`, and one for Intel Macs,
   `x86_64`), and the seed node (`exchangez-v0.2.0-seednode.tar.gz`).
   - The Windows and Linux x86_64 files are always there. The macOS and Linux ARM (`aarch64`) ones are
     added only if GitHub managed to build them; GitHub often has no free Mac. If one is missing and
     you want it in this release, delete the draft and run step 2 again.
4. **Check the downloads are the ones GitHub built.** On GitHub, open **Actions**, then the run that
   made the draft, then the **draft-release** job, and expand **Show each installer's SHA-256**. On
   your computer, open a command prompt in the download folder and run, for each installer,
   `certutil -hashfile exchangez-v0.2.0-windows-x86_64-installer.exe SHA256`. The long code must
   match the one GitHub shows for that file. If any doesn't, don't sign anything: tell the
   developers. (The release page can be changed by anyone with write access to the repository; the
   build's record can't.)

   To check every file at once in PowerShell, open the download folder (in File Explorer, type
   `powershell` in the address bar and press Enter), then run, with the right version:

   ```
   Get-ChildItem exchangez-v0.2.0-* -Exclude *.asc | Get-FileHash | Format-List
   ```

   It lists each file's SHA-256 (in capitals, which doesn't matter), leaving out any `.asc`
   signatures already made.
5. **Sign each installer.** In Kleopatra, choose **File → Sign/Encrypt…**, pick the installer, then:
   - tick **Sign as:** with the `ExchangeZ releases` key;
   - untick **Encrypt**;
   - tick **Text output (ASCII armor)** under **Output files** (on some versions: "Create signed
     files in ASCII format");
   - click **Sign** and enter the passphrase.

   This makes a file next to the installer with `.asc` added, e.g.
   `exchangez-v0.2.0-windows-x86_64-installer.exe.asc`. Its name must stay exactly that. Kleopatra
   can sign several files at once: pick them all in the same window.

   The app checks the Windows installer's signature itself before updating, and the seed node's
   install script checks the seed node's (`docs/seed-nodes.md`): sign the seed node too, or seed nodes
   can't update to this release. The Linux and macOS files are installed by hand, so their
   signatures are for people who check them themselves; sign them too.

   From a command prompt, this does the same: `gpg --armor --detach-sign exchangez-v0.2.0-windows-x86_64-installer.exe`
6. **Check the signature.** In Kleopatra, choose **File → Decrypt/Verify…** and pick the `.asc` file.
   It should say the signature is valid and made by `ExchangeZ releases`.
7. **Add the signatures to the draft.** In the draft release, drag each `.asc` file into
   **Attach binaries**, next to its installer.
8. **Write the release notes** in plain words: what's new, what's fixed, and anything traders
   should do. Replace the placeholder text the workflow put there.
9. **Publish.** Click **Publish release**. Within a day, every ExchangeZ app that checks for updates
   offers the new version, downloads it through Tor, checks the signature, and asks the trader
   before installing.
10. **The seed nodes update themselves** within about 6 hours: each checks for a new release, and
    installs its seed node once the signature checks out (see [seed-nodes.md](seed-nodes.md#updating)).
    So sign and attach the seed node archive before publishing. To update them straight away, run
    the install script again on each server. A seed node on an older version may not be able to talk
    to apps on the new one.

## Before the key expires

The key is valid until 2040-12-24. Some time before that, extend it in Kleopatra (right-click the
key, **Change Expiration Date**), export the public key again and send it, so the app gets the
updated copy. The key and its fingerprint stay the same, so nothing else changes.

## If something goes wrong

- **A signature is missing or wrong:** the app deletes the download and tells the trader it couldn't
  be checked, and nothing is installed. Add the right `.asc` file to the release; traders can try
  again from the next day's reminder.
- **The release key is lost:** make a new key (above), send its public key, and release a version
  with the new key built in. Traders have to download and install that one version by hand from the
  releases page, since their app can't check its signature.
- **The release key may have been copied:** don't publish anything signed with it. Make a new key,
  tell the community through the urgent-notice channel, and release a version with the new key
  built in.
- **The Apple Silicon Mac installer is missing** (the `macos-15` build was cancelled with "not
  acquired by Runner", which happens when GitHub's Apple Silicon Macs are all busy): publish without
  it if you like, with a note that Apple Silicon Macs can use the Intel installer for now. Later, open
  **Actions → CI → Run workflow** on `master` and tick only **Only build the Apple Silicon Mac
  installer**. It builds just that file (about 30 minutes, once a Mac is free) and adds it to the
  release, draft or published, without changing anything else. Then download it, check its SHA-256
  against the run's **Show each installer's SHA-256** step, sign it, and add its `.asc` file. If the
  run says the installer wasn't built, try again later.
