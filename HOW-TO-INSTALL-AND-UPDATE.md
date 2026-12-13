# Oche: installing and updating

Oche is a normal Android app (`Oche.apk`). Its code lives on GitHub at
**https://github.com/alexwilsoon8-afk/oche**, and updates are published to
**https://alexwilsoon8-afk.github.io/oche**. Every copy of Oche checks that address for updates.

## How an update reaches everyone

1. A change is made on a branch and a **pull request** is opened (ask Claude).
2. GitHub test-builds it and shows a green tick (or a red cross if something is broken).
3. You look at the pull request on GitHub and press **Merge**.
4. GitHub builds and signs Oche, then publishes it. This takes about 5 minutes. Watch it under the repo's **Actions** tab.
5. Next time anyone opens Oche with internet, a green **New version** banner appears. They tap **Update**.
   - **Screen and scoring changes**: installed straight away.
   - **Android-side changes** (rare): the first time, Android asks to allow Oche to install updates (**Allow from this source**). After that, Android shows an "Update this app?" check.

The pull request's title becomes the "what's new" line. Changes to this file alone don't make a new version.
Games and stats are never touched by an update.

## Put Oche on a family member's phone

Send them this link: **https://alexwilsoon8-afk.github.io/oche/Oche.apk**
(or send `Oche.apk` itself by WhatsApp, Quick Share or email).

On their phone:

1. Tap the file.
2. If Android asks, allow **Install unknown apps** for the app that opened it (Chrome, Files, WhatsApp…).
3. Tap **Install**.
   - If Google Play Protect warns about an unknown app, tap **More details**, then **Install anyway**.
   - On a Samsung phone, **Auto Blocker** may stop the install. Turn it off in **Settings > Security and privacy > Auto Blocker**, install Oche, then turn Auto Blocker back on.

## Keep the signing key safe

`android\oche.keystore` and `android\keystore-password.txt` are the key that signs Oche. Phones only accept a new
version signed with the same key. They are **not** uploaded to GitHub (see `.gitignore`); GitHub has an encrypted
copy in the repo's secrets (`KEYSTORE_B64` and `KEYSTORE_PASSWORD`). If you lose both, everyone has to uninstall
and reinstall, and they lose their stats unless they exported first. Keep a copy somewhere safe, such as a USB stick.

## Stats on several phones

Each phone keeps its own games and stats. To combine them, go to **Settings > Backup & sharing**: **Export** on one phone, then **Import** that file on another.

## What's in this folder

| | |
|---|---|
| `oche\` | The app's screens and scoring (what most updates change) |
| `android\` | The Android part, plus your signing key (kept off GitHub) |
| `.github\workflows\build.yml` | What GitHub does with pull requests and merges |
| `build-apk.ps1` | Builds `Oche.apk`. Add `-Install` to put it straight onto a phone plugged in by USB |
| `publish.ps1` | Prepares an update for the site (GitHub runs this after each merge) |
| `update-url.txt` | The update site's address |
