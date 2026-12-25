# Contributing to ExchangeZ

Thanks for wanting to help! ExchangeZ is a community project for BitcoinZ, and every kind of help counts: testing, reporting bugs, translating, improving the guide, or writing code.

## Where to talk

- **BitcoinZ community:** [Telegram](https://t.me/bitcoinzcommunity) or [Discord](https://discord.gg/K59mxyf), for questions, ideas and testing together.
- **GitHub issues:** [bugs and feature requests](https://github.com/iheartshrooms/ExchangeZ/issues). Please say which version you used, which system (Windows, macOS or Linux), what you did, what happened and what you expected. Screenshots help.
- **Security problems:** never in public. See [SECURITY.md](../SECURITY.md).

## Testing

The easiest way to help is to try a release in **practice mode** (pretend coins and robot traders, nothing to lose) and report anything that is confusing, wrong or broken. The [guide](https://iheartshrooms.github.io/ExchangeZ/practice.html) explains how to start it. Testers on macOS and Linux are especially welcome.

## Translations

The app and the guide are written in English. The other languages in the app come from Haveno: they still use some of Haveno's wording, and about 440 newer texts aren't translated at all, so the app marks them "partly translated". If you speak one of them, you can help bring it up to date:

- The English text is in [core/src/main/resources/i18n/displayStrings.properties](../core/src/main/resources/i18n/displayStrings.properties). Each language has its own file beside it, for example `displayStrings_de.properties` for German.
- Compare a line with the English line of the same name, and translate the English meaning, not the old wording. Keep the `{0}`, `{1}` placeholders and the `\n` line breaks.
- Words like BitcoinZ, BTCZ and ExchangeZ stay as they are.
- Send the file as a pull request, or post it in the community chat and someone will add it.

To add a language that isn't there yet, copy the English file to `displayStrings_<language code>.properties`, translate it, and add the code to the list in [LanguageUtil.java](../core/src/main/java/haveno/core/locale/LanguageUtil.java).

## The guide

The guide's pages are the Markdown files in [guide/](../guide/), one per page; `guide/build.py` turns them into the website when the master branch changes. Write for someone who has never traded crypto: short sentences, plain words, and the names the app shows on its buttons and screens.

## Code

ExchangeZ is a fork of [Haveno](https://github.com/haveno-dex/haveno) (Java 21, Gradle, JavaFX). The [README](../README.md#building-from-source) says how to build it, and the [developer guide](developer-guide.md) has more. Before changing something, read [DESIGN.md](../DESIGN.md) for how trades work and [PORTING.md](../PORTING.md) for what has been decided and why.

How changes are made:

- Each change is a branch and a pull request, which the maintainer reviews before merging. Nothing goes straight to master.
- Describe what the change does and why, and how you tested it. Changes that touch coins, keys, escrow, swaps or signatures need a test on a regtest network with BitcoinZ nodes, and extra care in review.
- Keep the code compiling and Checkstyle passing (`./gradlew checkstyleMain checkstyleTest`), and run the tests of the modules you changed.
- Match the code around you: its names, formatting and comment style. Use explicit imports.
- If you change what traders or arbitrators see, update the guide (and its screenshots) in the same pull request.
- Fixes in Haveno's own code are worth sending to Haveno too, so both projects benefit.

So far, most of ExchangeZ has been written with an AI coding assistant, and checked with automated tests, test trades on regtest networks and separate AI reviews. No independent human review of the code that handles coins has been done yet; one is planned before version 1.0. Reviews by experienced developers are especially welcome.

By contributing you agree that your work is published under the project's license, the [GNU AGPL v3.0](../LICENSE).
