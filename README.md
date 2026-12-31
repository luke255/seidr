<p align="center"><img src="docs/banner.svg" alt="Seiðr" width="640"></p>

<p align="center"><a href="https://github.com/luke255/seidr/actions/workflows/check.yml"><img src="https://github.com/luke255/seidr/actions/workflows/check.yml/badge.svg" alt="Tests and lint"></a> <a href="https://apps.obtainium.imranr.dev/redirect?r=obtainium://app/%7B%22id%22%3A%22eu.bradshaw.seidr%22%2C%22url%22%3A%22https%3A%2F%2Fgithub.com%2Fluke255%2Fseidr%22%2C%22author%22%3A%22luke255%22%2C%22name%22%3A%22Sei%C3%B0r%22%7D"><img src="docs/icons/obtainium-badge.svg" alt="Add Seiðr to Obtainium"></a></p>

An Android music player for your [Navidrome](https://www.navidrome.org/) server.
Offline playlists that keep themselves up to date, a proper queue, and the
same app on your phone, foldable, car, TV and headset.

*Seiðr* (Old Norse, a kind of sorcery) is said "SAY-ther": like "safer", with
the *th* of "weather" in place of the *f*. ASCII spelling: Seidr.

There's a [Linux version](https://github.com/luke255/seidr-linux) too, for the GNOME desktop.

<p>
  <img src="docs/screenshots/01-now-playing-cyan.webp" width="32%" alt="Now Playing, coloured from the album cover">
  <img src="docs/screenshots/02-home.webp" width="32%" alt="Home, with a Starred row of albums, artists and playlists">
  <img src="docs/screenshots/03-visualiser.webp" width="32%" alt="The MilkDrop visualiser">
</p>
<p>
  <img src="docs/screenshots/04-library.webp" width="32%" alt="Library: playlists, with the filter row">
  <img src="docs/screenshots/05-play-on.webp" width="32%" alt="Play on: speakers, groups, TVs, headsets and other phones">
  <img src="docs/screenshots/06-song-menu.webp" width="32%" alt="The song menu on Now Playing: love, add to a playlist or the queue, go to the album or artist, sleep timer">
</p>

<sub>Screenshots use the Creative Commons music from Navidrome's public demo server.</sub>

## Features

### Offline you can trust

- **Downloads stay in step with your server.** Switch on Download for a
  playlist or album and it looks after itself: songs added on the server
  download, and songs removed are cleared from your phone.
- **It won't lose your music.** A dropped connection or a server having a bad
  day never deletes anything.
- **Original quality.** Downloads are your files as they are on the server,
  and anything you've downloaded plays from the phone, even when you're
  online. To save mobile data, songs you haven't downloaded can stream at a
  lower bitrate that suits the connection.
- **Edit playlists anywhere.** Create, rename, add, remove, reorder and
  delete. Changes made offline are saved and sent when you're back.
- **Playlist folders** (Navidrome): put playlists in folders, and folders in
  folders. One can just keep things tidy, or combine its playlists' songs and
  play as one.
- **Smart playlists** (Navidrome): make them and edit their rules, in groups
  that match all or any, with a sort and a limit. Rules Seiðr doesn't know
  are kept exactly as they are, and every change can be undone.
- **Seasonal playlists:** say which days of the year a playlist is for, and it's
  featured on Home then, every year, for everyone you share it with. Whoever
  runs the server can feature one for a week.
- **Playlists from your own plays** (Navidrome): Anthems, Hot and Rediscover
  keep themselves up to date, and download like any other.
- **Song radio** (Navidrome with an audio similarity plugin, such as
  AudioMuse-AI's): play a song and others that sound like it, or a journey of
  songs that lead from one to another.
- **Changes show up straight away**, even ones made on another device.

### Now Playing

- **Colours from the album art**, so every album looks like itself.
- **Lyrics that scroll smoothly with the song**, with a countdown through
  instrumental breaks. Tap a line to jump to it. If a song's lyrics are a
  little early or late, nudge them into time, and every device remembers.
  If the server has none, Seiðr can look for some online, if you say so.
- **Smoothly animated throughout**, from the progress bar to the artwork, and
  play, pause and skip fade gently instead of cutting.
- **Swipe the cover** to skip.
- **A home screen widget** in the cover's colours, from a single row to a big
  card.
- **Even out volume** with your music's ReplayGain tags, and a
  **sleep timer** that fades the music away.

### A proper queue

- "Next in queue" plays before the rest of the playlist or album. Drag to
  reorder, swipe a song to add it.
- Shuffle you can undo: turn it off to get the original order back, or hold
  the button for a fresh shuffle.

### Everywhere

- **Android Auto**, with your recent music and playlists ready the moment you
  get in, and voice search.
- **Android TV**, with every screen built for the remote.
- **Foldables and tablets**, with two panes side by side.
- **Play on another device.** Pick a phone or TV on the same Wi-Fi and control
  it from this one. It plays on its own from then on, so your phone can sleep
  or leave.
- **Google Cast speakers, groups and TVs** too, without Google Play services.
  Your phone sends them the music, so it has to stay on the Wi-Fi.
- **One queue across your devices.** Open Seiðr on another device and it shows
  what you're already playing, ready to control or move there, at home or away.
  Prefer a separate queue on a device? There's a switch for it in
  Settings, under Advanced settings.
- **Share a queue** (Navidrome). Ask to join what someone nearby is playing and
  pick the songs together, on the same Wi-Fi or over Bluetooth, signal or not.
  Kids can add a few of their own, and everyone gets the play counted.
- **Listening now** (Navidrome) shows what others on your server are playing.
  Private listening keeps yours to yourself.
- **Sign in from another device.** Already signed in on one device? Sign the
  next one in from Settings, checking a code on both screens. No typing
  passwords on a TV.
- **Play on a device that isn't signed in.** A friend's phone or a TV with
  Seiðr open shows up too, and plays your music with your login until you
  disconnect.

### MilkDrop visualiser

- Thousands of classic MilkDrop presets, reacting to your music in real time.
- Runs smoothly on everything from phones to TVs, adjusting itself to each
  device.
- Tap to play or pause, double tap for the next preset, swipe to skip, and keep
  the presets you love.
- Swipe up or down through pages over it: controls, the track, lyrics, the
  queue, or the logo drifting through the preset.
- On a Meta Quest, step inside it.

### Kids' accounts

- **Music for the kids, filtered by you.** Give each child their own
  Navidrome account (not an admin), add it in Settings → Accounts, then sign their
  phone or tablet in from yours with Settings → Sign in a device. It becomes a
  kid's device, and any device it signs in becomes one too.
- **You decide what they see and hear.** Adding a kid creates three public
  playlists on your account: `Seidr: Kids Approved`, `Seidr: Kids Safe Titles`
  and `Seidr: Kids Safe Art`. Songs in Approved play as normal. A song that's
  only in Safe Titles or Safe Art shows greyed out, with just its name or just
  its cover. Everything else stays out of sight.
- **Approve songs in Navidrome.** Seiðr keeps the three playlists out of
  everyone's library, so add and remove songs with Navidrome's web player or
  any other app. Kids' devices pick up changes straight away, and their
  downloads follow: approved songs can download, and songs you take back are
  removed.
- **It fails safe.** Only your copies of the playlists count, so a kid can't
  make their own. A missing playlist counts as empty, so until their device
  has fetched your lists, nothing plays.
- **Keep their password to yourself.** They sign in through you and never
  need it. With it, they could use Navidrome's web player or another app,
  which don't filter anything.

- **Clean mode** plays only what you've approved for the kids on your own
  device, for when they're in the car. It comes on by itself when a kid joins
  your queue.
- **A guest account for visitors.** Settings → Accounts can create one,
  with a random password nobody needs to know. Guests hear what you've approved
  for kids and the playlists people share, and can't change anything.

### Several accounts

- **Who's listening?** Everyone in the house can sign in on the same phone or
  TV, each with their own queue, downloads, colours and settings. TVs ask when
  Seiðr opens, phones carry on as the last person, and you can change either.
- **Profile pictures:** a photo, or the cover of any song, album or playlist.
  On Navidrome, yours follows you between devices.
- **Lock an account** with a PIN, or on a TV with a secret run of the remote's
  buttons. It keeps the family out of your queue; it isn't strong security.
- **One copy of each file.** Accounts on the same server share downloads, and a
  song goes only when nobody on the device wants it.

### Also

- **Colour themes:** Material You, a neutral dark look, or one of 16 colours.
- **Your settings follow you** to your other devices (Navidrome), and you can save them to a file and restore them.
- **Share a song, album or playlist as a picture**, in its cover's colours.
- **Client certificates**, for servers behind a proxy that asks for one.
- **Report problems** (optional): flag a song with a bad file, wrong art or
  broken lyrics, and it's added to a `Bad: Songs`, `Bad: Art` or `Bad: Lyrics`
  playlist on your server for whoever looks after it to fix.
- **A year in music:** each December, Wrapped! tells your year as a short story,
  with a card to share. It needs Navidrome 0.59 or later and its record of your
  whole year's plays, or [a script of your own](docs/wrapped-playlists.md).
- **What's new** in each version, in Settings → About.

## Install

Download the APK from the [latest release](https://github.com/luke255/seidr/releases/latest)
and open it on your device. You may need to allow installing apps from your
browser or file manager.

The APK is about 14 MB. The visualiser's presets (about 36 MB) download
separately, by themselves on Wi-Fi or when you first open the visualiser.

Seiðr updates itself: when a new release is out it offers to install it,
with what's new. You can turn the automatic check off in Settings → About.
If you'd rather use Obtainium, [add Seiðr to it in one tap](https://apps.obtainium.imranr.dev/redirect?r=obtainium://app/%7B%22id%22%3A%22eu.bradshaw.seidr%22%2C%22url%22%3A%22https%3A%2F%2Fgithub.com%2Fluke255%2Fseidr%22%2C%22author%22%3A%22luke255%22%2C%22name%22%3A%22Sei%C3%B0r%22%7D)
and turn that check off, so the two don't compete.

**Requirements:** Android 9 or later, and a Navidrome or gonic server. On
Android 11 and earlier, sharing a queue needs the same Wi-Fi (no Bluetooth), and
the widget doesn't take its cover's colours. On Android 9, a client certificate's
.p12 has to be in the older format (`openssl pkcs12 -export -legacy`). Seiðr
is built and tested on Navidrome. It also works with **gonic** (tested with
0.23: browsing, playback, offline downloads that follow the server, and
playlist editing), though changes there show up on the next sync rather than
straight away, and Save mobile data streams the original files, since gonic
doesn't convert for it. **LMS** works from 3.79, signed in with an API key: make
one in LMS's settings and enter it as the password. Browsing, playback, playlists
and downloads are tested (3.84). LMS keeps no descriptions on playlists, so what
Seiðr stores there (Listening now, shared queues, one queue across devices,
settings on all your devices) doesn't work, though the empty `Seidr:` playlists
for it still appear. Other OpenSubsonic servers are untested.

**First run:** enter your server's address, username and password. On
Android 17, reaching a server on your home network needs the Nearby devices
permission. Seiðr says why before Android asks, for that and for notifications
and Bluetooth, and only when they're needed. Android Auto only lists apps installed
outside the Play Store once "Unknown sources" is on in Android Auto's
developer settings.

## What it is, and isn't

Seiðr is opinionated. It's built around one Navidrome server, offline
playlists that mirror it, and a layout in the spirit of the classic streaming
apps, and it tries to do those really well rather than everything.
Ideas that fit are welcome in [issues](https://github.com/luke255/seidr/issues).

Seiðr is an independent project, not affiliated with or endorsed by
Navidrome.

**Not planned:**

- **Several servers in one library.** Accounts can be on different servers,
  but you listen as one account at a time.
- **Jellyfin, Plex and other servers without the Subsonic API.** Jellyfin
  might happen one day, but it would mean a second version of everything that
  talks to the server, so not soon.
- **Music stored only on the phone.** Everything comes from your server.
- **Google Play.** Seiðr has no Google Play services and comes from GitHub
  Releases (or Obtainium).

## Say hello

Seiðr has no analytics, so the only way I'll know you use it is if you tell me.
If you feel like it, [say hello](https://github.com/luke255/seidr/discussions/7):
what you play it on, and what you'd miss or change.

## Problems?

[Open an issue](https://github.com/luke255/seidr/issues/new/choose). Turn on
Advanced settings at the end of Settings, and About → Share a log gives you
Seiðr's recent log to attach, with logins, server addresses and device names
taken out; you see the whole thing before it goes anywhere. Questions are welcome in
[Discussions](https://github.com/luke255/seidr/discussions).

## Privacy

Seiðr has no analytics, tracking, ads or accounts of its own. It talks to:

- **your server**, for everything to do with your music;
- **GitHub**, to check for a new release (you can turn this off), and once
  to download the visualiser's presets from projectM's repositories;
- **[lrclib.net](https://lrclib.net)**, only if you ask it to look for lyrics
  your server doesn't have: it gets the song's title, artist, album and length;
- **other devices running Seiðr**, on your local network to share your queue,
  play on one or sign one in, and over Bluetooth to share a queue with someone
  nearby;
- **Google Cast speakers and TVs** on your local network, to list them and when
  you play on one. They get the music from your phone, never your login.

Your password stays on the device, encrypted at rest with a key held in
Android's Keystore. It isn't sent anywhere except your server, and to another
device you choose to sign in or play on, encrypted with a key the two agree.
Signing a device in has you check a code on both screens; playing on one only
does if it isn't the device you used before. A device you play on keeps it in
memory only, until you disconnect.
Every account you add is kept on your device the same way, kids' and the
guest's included.

### What Seiðr keeps on your server

Subsonic servers have nowhere for an app to keep things, so Seiðr uses
playlists: mostly empty ones, with a short note in the description. Seiðr
hides them, but **other apps and Navidrome's own web player show them**, so it
tells you before the first login on an account makes any. A
public one can be read by everyone on your server, and an admin can read private
ones too. If you delete one, Seiðr makes it again when it next needs it, but
some things go with it: the kids' lists hold what you've approved, and
`Seidr: Profile` your picture.

| Playlist | What it's for | Who can see it | How to stop it |
| --- | --- | --- | --- |
| `Seidr: Listening` | What each of your devices is playing, for Listening now: the song, which playlist, the device's name | Public | Private listening, in Now Playing's ⋮ menu |
| `Seidr: Profile` | Your profile picture and colour, and which of your playlists are seasonal or featured | Public | No switch |
| `Seidr: Settings` | Your settings, the order of your playlists, when you last played each and what you've hidden from Featured, on all your devices | Private | No switch |
| `Seidr: Queue` | Your queue, so your other devices can show it | Private | Settings → One queue on all your devices (with Advanced settings on), on each device |
| `Seidr: Queue` | A queue you're sharing, or have asked to join; removed afterwards | Public | Only there while you share |
| `Seidr: Kids Approved`, `Seidr: Kids Safe Titles`, `Seidr: Kids Safe Art` | What your kids and guests may hear and see | Public | Only made when you add a kid or guest |
| `Seidr: Wrapped! <year> (<name>)` | Your year in music, with its numbers | Private | No switch: delete it, and that device won't make it again |
| `Bad: Songs`, `Bad: Art`, `Bad: Lyrics` | Problems you've reported, for whoever looks after the server | As your server makes them | Off unless you turn on Settings → Report problems (with Advanced settings on) |

Timing you've nudged for a song's lyrics is kept as a bookmark on that song. A
guest account writes none of these.

## How it's made

Seiðr is written entirely by Claude Opus (Anthropic's AI model), working in
Claude Code. It's designed, directed and tested by me, on real devices
(a Galaxy Fold, an Android TV, a Meta Quest 3 and Android Auto) and against a
real library. The rules that matter most, like never deleting
downloads on the strength of a bad response, are covered by unit tests.

The app's 25 translations are machine-translated too. They should read
naturally, but a native speaker will spot slips; corrections are very
welcome, as an issue or a pull request against `app/src/main/res/values-*/`.

## Building

You need JDK 17 or later and the Android SDK with NDK 30.0.16248370 and CMake
4.1.2. Then:

```sh
./gradlew :app:assembleDebug        # debug build (installs beside a release)
./gradlew :app:testDebugUnitTest    # unit tests
```

Lint has to pass too (`./gradlew :app:lintDebug`); `git config core.hooksPath
scripts/hooks` runs both before every push. Security reports: see
[SECURITY.md](SECURITY.md). Want to change something? See
[CONTRIBUTING.md](CONTRIBUTING.md).

A release build is signed only if `~/.config/seidr/release.jks` and
`signing.properties` exist; otherwise it's unsigned and doesn't self-update.
`CLAUDE.md` describes the architecture and the rules the code keeps.

## Licence

Seiðr is free software under the [GNU GPL 3.0](LICENSE). It includes projectM
(GNU LGPL 2.1) and libraries under the Apache 2.0 licence; the app lists them
all in Settings → About → Open-source licences.

## Credits

Seiðr's MilkDrop visualiser stands on two decades of other people's work.
Thank you to all of them.

- **MilkDrop**: created by **Ryan Geiss** for Winamp (Nullsoft). Every preset
  here is written for it, and its ideas run through everything below.
- **[projectM](https://github.com/projectM-visualizer/projectm)**: the open-source,
  MilkDrop-compatible engine that renders it, by the projectM team and
  contributors. It ships unmodified as its own shared library, from
  `app/src/main/cpp/projectm` (version 4.1.8), under the
  [GNU LGPL 2.1](app/src/main/cpp/projectm/LICENSE.txt). That folder holds its full
  source, so you can rebuild it, or swap in your own build.
- **Presets**: the ["Cream of the Crop"
  pack](https://github.com/projectM-visualizer/presets-cream-of-the-crop),
  ~9,800 MilkDrop presets curated and sorted by **Jason Fletcher
  (ISOSCELES)**, as published by projectM. Seiðr doesn't ship them: the first
  time you open the visualiser (or sooner, on Wi-Fi), it downloads the pack
  from projectM's own repository, about 36 MB, and checks every file. Each
  preset is the work of its author, named in its file name, from Geiss himself
  to the hundreds of artists of the MilkDrop scene (Rovastar, Krash, Flexi,
  Martin, shifter, Eo.S., Aderrasi, suksma, Isosceles and so many more). Few
  presets were ever released under a licence. Like projectM, we treat them as
  freely shared, and **any author who would rather their work wasn't included
  can ask, and Seiðr will stop using it**.
- **Textures**: the
  [MilkDrop texture pack](https://github.com/projectM-visualizer/presets-milkdrop-texture-pack)
  collected by projectM: the textures that shipped with MilkDrop, plus others
  that popular presets rely on, downloaded the same way. The same removal
  offer applies.

Seiðr's smart playlist editor follows the one in
[Feishin](https://github.com/jeffvli/feishin), by jeffvli and contributors:
rules of field, test and value, in groups that match all or any. Thank you for
showing how it should work. No Feishin code is used.

Playing on Google Cast speakers and TVs speaks the Cast protocol directly,
without Google's libraries. How that protocol behaves was learned from
[pychromecast](https://github.com/home-assistant-libs/pychromecast), by Paulus
Schoutsen and contributors, the open implementation behind Home Assistant's
Cast support. Thank you for documenting it in working code. No pychromecast
code is used.
