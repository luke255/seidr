# CLAUDE.md

Seiðr (ASCII: Seidr): a native Android player for a Navidrome server, with
several accounts per device (one in use at a time). Its
behaviour and layout follow the classic (2016–2019) streaming apps (the exact
reference, which is never named anywhere in the repo, is in `CLAUDE.local.md`),
but never borrow their names, logos, colours, icons or code. Read "Principles"
and "Rules that must hold" before changing sync or playback.

## Principles

1. **Offline mirrors the server.** Tracks added to an offline playlist on the
   server download automatically; removed ones are deleted unless something
   else still claims them. Correctness never depends on a manual sync button.
2. **The server is the truth.** No local playlist copies, no import step, no
   offline-first mode. After an edit, re-fetch and reconcile.
3. **Full playlist management:** create, rename, add, remove, reorder and
   delete, written straight to the server.
4. **Local files first:** a downloaded track plays from disk, even online.
5. **Reliable playback:** gapless, lockscreen and notification controls, and
   background playback that survives OEM battery managers.
6. **Originals:** downloads are the original files (mostly FLAC), never
   transcoded by default.
7. **No Google Play services.** Distributed as an APK from GitHub Releases.

## Architecture (single `:app` module, package `eu.bradshaw.seidr`)

- **`Graph`**: hand-wired singletons, one per process (`Graph.get(context)`).
  No DI framework.
- **`data/api`**: Retrofit `SubsonicApi` and `SubsonicClient`. The client has
  two API instances:
  - `api` (lenient) is for screens. On a network failure it serves the
    last-seen response from `ResponseStore`.
  - `strict` is for sync, edits, stars and scrobbles. It never falls back.

  Auth, the base URL and `f=json` are added by an interceptor; the Retrofit
  base URL is a placeholder. Every call is made as a given login
  (`Bound`, one per `ServerConfig`, each with its own `ResponseStore` in
  `filesDir/responses/<key>`), so work begun before a switch finishes as who began it. Writes are POST forms (OpenSubsonic `formPost`).
  Cover-art URLs use a fixed per-install salt, so image caches can key on them.
- **`data/db`**: Room. `offline_source` → `claim` → `download` (the claims
  model), plus `pending_edit`, `pending_scrobble` and `playlist_version`. Sources are playlists,
  albums and the built-in playlists (`data/Stock`, shown by
  `ui/screens/StockScreen`): Loved (the starred songs, `SourceType.STARRED_ID`,
  first A–Z) and those made from plays (`SourceType.STOCK`).
  Sources, claims, edits, scrobbles and history have an `owner`
  (`Profile.id`); downloads belong to a `pool` (a server) and are shared by its
  accounts.
- **Accounts** (`data/Accounts`, `ui/accounts/`): `Settings.profiles` holds
  every login on the device (`Profile`: pool + username is its id), `active` the
  one in use. `Accounts.switchTo` is the only way to switch: it puts one person's
  things away (queue via `PlaybackHandover`, library, live events) before the
  next one's load. With `Settings.playsInBackground` off (per device), leaving the app (not for the screensaver) pauses what plays here and asks again
  (`Accounts.left`). Anything holding per-user state needs a line in `leave` or
  `arrive`. Per-user settings use `Settings.own(name)`; the queue is
  `queues/<key>.json`.
  - **Pools**: the same server by another address must be the same pool, or every
    file would be kept twice, so `poolFor` checks by URL, then by what's on it.
  - The server ignores a username's case, so never compare one with `==`
    (`Playlist.ownedBy`). `Profile.username` is as typed; screens show
    `Profile.name`, the server's spelling (`Accounts.refresh`).
  - Signing out (or removing a kid) drops that account's claims:
    `Logins.letGo`, also run at the start of each sync pass.
  - `WhoScreen` is the picker, shown instead of the app, never over it. It comes
    up on opening (or after 5 min away) when `asks()` (TVs by default) or the
    account is locked. While it's up the device also takes Connect guests
    (`Connect.welcome`), as a signed-out one does. With Let anyone play here
    (`Settings.anyonePlays`, per device, on for TVs) it takes them while someone's
    using it too. Either way `makeWay` puts whoever was in use away, and it's the picker
    again afterwards (`guestGone`), or on Back (`askMeanwhile`), which the music plays on through until someone's picked. `Locks` are per device: a PIN, or on a TV the remote's own
    buttons (`LockRules.BUTTONS`); the account's password gets past a forgotten one, and so does another device
    in use as that account or as the grown-up who added it (`LockReset`, pure, tested; `connect/LockCall`).
  - `Avatars`: a profile picture is the picture of the user's private playlist
    `Seidr: Profile` (hidden everywhere), so it needs Navidrome; kept on the
    device otherwise.
  - **Guest account** (not a Connect guest): one per server, a kid login with
    `guest` set, under whoever added it. Read-only (`Graph.readOnly`): no
    Loved, edits, reports, shared listening or signing in devices, and only other
    people's shared playlists, filtered by the kids' rules.
- **`sync/`**:
  - `Logins` has one `SyncEngine` per account, each talking as its own login, all
    under one lock. `runNow` syncs the account in use; `runOthers` (the periodic
    pass) the rest.
  - `SyncPlanner` (pure) and `SyncEngine` (pure apart from its interfaces)
    hold every rule.
  - `SubsonicSyncServer` and `RoomSyncStore` adapt them to the app.
  - `DeletionRules` (pure, tested) judges a whole pass before it changes a claim: one that would
    take most of somebody's downloads (50 or more) takes none and asks (`ui/components/DeleteAsk`, or a
    notification). `LossStore` keeps the question and the answer, per account, on this device.
    What people take out here themselves isn't asked about, so any new kind of write goes in
    `Taken.around` (hearts, stars and plays: `heart`, `moving`). **It notes only songs a source no longer has
    because of that edit, and whatever puts one back takes the note away.** No edit waits for it (only new
    rules, for the old ones' songs: `Taking.songsBefore`): it's worked
    out after the write, and a pass waits for that before it judges (`Taken.settled`). A kid's or the guest's waits a day instead.
  - `SyncCoordinator` owns the triggers and WorkManager: periodic sync every
    45 min, retry on reconnect, and the downloads queue.
  - `DownloadWorker` downloads with Range resume, pauses on low storage, and
    re-checks claims under `Logins.lock` before committing a file.
    `Companions` keeps each download's cover (`MusicFiles`, found across
    Navidrome's changing cover ids by `stableCoverId`) and lyrics (as a
    `ResponseStore` reply) for offline; the download run catches up on both.
  - `PlaylistEditor` handles all playlist writes. Pure helpers live in
    `EditResolver`.
- **`playback/`**:
  - `PlaybackService` is a `MediaSessionService` around ExoPlayer. Items use
    `seidr://song/<id>` URIs, which a `ResolvingDataSource` maps to the
    local file if one exists, else to `stream.view?format=raw` (through `StreamCache`:
    originals streamed lately, checked against the server's file size before reuse). The service
    also scrobbles, persists the queue to `queues/<key>.json`, and puts a like
    button in the notification. The session drives a `FadingPlayer`
    (a `ForwardingPlayer`), so play, pause and skips fade from every
    controller; the service's own calls use the ExoPlayer directly. It's a
    `MediaLibraryService`: `LibraryTree` is the Android Auto browse tree
    (tabs Recent / Playlists; playlists and albums play on tap
    rather than open). Car lists come from memory or `ResponseStore` at once
    and refresh behind; never make the car wait on the network.
    `CoverProvider` serves cover art as `content://` URIs, for browse items
    and queue items alike (the car can't load http or private file URIs).
    On TV, `PublicArt` swaps queue art for Navidrome's public signed cover
    links (`getAlbumInfo2`), so Cast/Home Assistant can show it.
    ReplayGain is the volume `FadingPlayer.gain` (only ever down; `Loudness`),
    on when the user says or `LoudnessCoverage` finds the library mostly
    tagged. Save mobile data (`StreamQuality`) resolves a stream to a
    constant-bitrate MP3 on metered networks; seeks re-request with
    `timeOffset`, and a song keeps its format while it's current. A stream
    still buffering after 10 s (`watchStall`) marks the server unreachable
    and moves on to the next downloaded song. A sleep
    timer (`SleepTimer`) is carried out here too.
  - `PlayerConnection` is the UI-side `MediaController` and implements the
    queue model: `[history][current][user "Next in queue"][context]`.
    Shuffle reorders the timeline itself and is undone via
    `QueueEntry.ctxIndex`, so ExoPlayer's shuffle is never used.
- **Secrets and backup**: logins and keys go through `data/Secrets`
  (Keystore AES-GCM, in their own `secrets` prefs file; if the Keystore
  fails they're kept plain and Settings says so). Backup and phone transfer
  (`res/xml/data_extraction_rules.xml`) carry shared prefs and the queues,
  never `secrets`, `connect` (Connect identity), `synced` (Connect's secret; the server has it), `device`/`visualiser`
  (per-device), the DB or music; a restore comes back signed out with the
  server and username filled in. New prefs files are backed up by default,
  so put anything secret in `Secrets` and anything per-device in `device`.
  A Keystore that only fails for now isn't a lost key (`Secrets.unread`): logins that couldn't
  be read are set aside, not written over, and nobody counts as signed out meanwhile
  (`Settings.signedOut`), so their downloads stay.
- **`data/OnlineLyrics`**: lyrics from lrclib.net when the server has none, only when the user
  says so: once, or always (`Settings.lyricsLookup`). Now Playing only, not the visualiser; never
  for kids or the guest. Kept in the cache folder, never sent to the server.
- **`widget/`**: the home screen widget, in plain `RemoteViews` (rules in `WidgetRules`, pure,
  tested). `Widgets` draws it from the session's player, or from the saved queue with the service
  down. What's playing always shows; a queue left paused doesn't if opening the app would ask for a
  PIN or who it is, or leaving it stops the music. Buttons check again (`mayPress`). Launchers keep a
  layout's views when it's resized, so every size sets everything.
- **`data/PlaylistHistory`**: the safety net. `Library` reports every full
  fetch of the user's own playlists (not smart, Bad: or kids' lists) and every
  listing. A changed state is kept for 90 days (30 per playlist), and one
  missing from a listing counts as deleted. Earlier versions (playlist ⋮) and
  Recently deleted (Settings → Library) only ever Save a copy of a song list;
  it never writes one to the original. A smart playlist's versions are its
  rules (`seenRules`, from `SmartPlaylists`), and those Restore onto the
  playlist itself (safe: what it has now is kept first). Cleared when a
  different login signs in.
- **`data/LyricsOffsets`**: per-song lyrics timing nudges. Subsonic has no
  app-data storage, so each is a bookmark on the song (position 0, comment
  `Seidr lyrics offset: +650ms`), synced every pass. Comment-less bookmarks
  (resume points) may be replaced; any other comment is never touched.
- **`data/BadReports`** (opt-in, Settings → Report problems, kept per server and login;
  switched on at sign-in when the login owns Bad: playlists): reports songs to the
  server's `Bad: Songs` / `Bad: Art` / `Bad: Lyrics` playlists (created if
  two strict fetches agree one is missing), for whoever looks after the
  server to fix and remove. `Library.playlists` hides every "Bad:" and kids'
  playlist (each switch, in Library and Accounts, can show them; never to a kid),
  and other users' private ones (admins get them) unless Settings → Library
  asks (`allPlaylists` hides neither). `PlaybackService` hides `Bad: Songs` entries from the queue and
  puts them back in place when they leave that list (`HiddenQueue`, saved in
  the queue file). The server's lists are the truth, plus unconfirmed edits (in
  flight or in `pending_edit`).
- **`data/Kids`** (kid mode): a `ServerConfig` with `kidOf` is a kid's
  login, set through Connect sign-in or by a grown-up adding it (Settings →
  Accounts), which also puts the kid on that device's picker. `KidRules` (pure) come
  from the public playlists `Seidr: Kids Approved` / `Safe Titles` /
  `Safe Art`, trusted only when owned by `kidOf` (created, public, when a
  kid is added; hidden from everyone's browsing); missing counts as empty,
  so it fails closed. LiveEvents edits to them trigger a sync, which
  refetches them. Approved plays; Safe Titles/Art show disabled
  (`Song.locked`) with just that; anything else is hidden. Playlist art shows
  only for chosen pictures, anyone's, never the mosaic (`KidLists.pictures`). `Library` filters
  everything it returns; `PlaybackService` hides unapproved queue entries
  and its data source refuses them; `SyncEngine`'s `TrackGate` claims only
  approved tracks, from lists checked strictly that pass (the lists are
  megabytes, so they're refetched only when `changed`/songCount move). Kid logins travel
  in `SignIn`/`Guest` (`kidOf`), sent only to hosts of `KIDS_VERSION`+.
  Clean mode (`Kids.clean`, per device; queue shield, car button; on by itself while a
  kid's in this device's shared queue, `cleanForKids`) is a
  grown-up's own Approved list applied to this device's playback only
  (`Kids.playing`: data source and `HiddenQueue`), never to browsing or sync.
  Music sent to another device is kept clean from here too, by taking songs out of that
  device's queue and putting them back (`PlaybackService.queuePlayer`); `CastRelay` refuses what's blocked. It fetches the
  lists before switching on: with none, everything would be hidden at once.
- **`data/Listening`** (Listening now; rules in `ListeningRules`, pure,
  tested): Home's row of what others play, and a strip plus song-row badges
  on a playlist or album someone's playing. Navidrome's `getNowPlaying` has
  no device, playlist or pause, so each sharing user keeps a public playlist
  `Seidr: Listening` whose comment holds each device's `DeviceStatus` (song,
  playlist id only, state, output, `until`, whether its queue can be joined); everyone's comes in with the
  listing. `playback/ListeningReporter` writes it from the session's player
  (own or Cast; another Seiðr playing for this one reports itself).
  Status lists are hidden everywhere, kept out of history, and their live
  events don't reload screens. Private listening (Now Playing's ⋮, and a car
  button beside clean mode's; a pill and queue banner like clean mode's) opts out: it also stops the now-playing scrobble, lets go
  of everyone in a shared queue and refuses requests. Plays still scrobble. A kid's login always shares (no switch); a guest's
  never does. Kids see everyone, with an unapproved
  song dimmed and only what they'd see of it elsewhere (`KidRules.heard`).
- **`data/Stock`**: Anthems, Hot and Rediscover, worked out from the user's own
  plays (rules in `StockRules`, pure, tested). `StockSource` reads Navidrome's native
  `/api/song` and `/api/scrobble`, strictly: no play log means no Hot, and a list it
  can't work out is an error, never an empty one. Their stars (and Loved's) are in
  `StockStars`.
- **`data/Sonic`** (rules in `SonicRules`, pure, tested, and the same on Linux): song radio and journeys, from OpenSubsonic's
  `sonicSimilarity`, which Navidrome lists with a plugin for it (AudioMuse-AI's). **The server's list is used as it comes**: never
  shuffled, sampled, or mixed from several asks (Luke's rule), so no radio of a playlist or album. Navidrome answers for a song
  that hasn't been analysed with an error 0. Begun from the song that's playing, it plays on (`PlayerConnection.playFrom`). Similar artists (`getArtistInfo2`) need no plugin.
- **`data/Featured`** (Home's top row; rules in `FeaturedRules`, pure, tested, and the same on Linux): this season's
  Wrapped! (the invitation to its story until that has played), unread announcements, playlists being featured, then
  those in season. All of it is entries among a person's synced settings, one for each thing: `season.<id>` and
  `featured.<id>` (until when) in their public list, counting only for playlists they own, and `hide.<what>` in their
  private one, naming the year or week so the next one shows. **Never another hidden playlist for such things**: older
  versions would list it as an ordinary one. Only admins are offered Feature, which lasts a week; the server can't be asked
  whether somebody else is one, so nothing checks it.
- **`data/Announcements`**: what Seiðr itself has to say, bundled, never fetched. Each says who it's for (`Audience`:
  admins, kids too, TVs, who had it before a version, until when). Read is `hide.news:<id>`, so never reuse an id.
- **`data/HiddenLists`**: Seiðr's own messages between devices (`Seidr: Listening`,
  `Profile`, `Settings`, `Queue`) are comments on playlists that are never shown, synced
  or kept in history. After writing one, `ring` it: Navidrome announces nothing when a
  playlist is edited or renamed, but a rating (even 0) goes to every open app by name.
  `PlaylistEditor.onListing` rings one of them when a playlist is shared, renamed or deleted, so
  others (Home Assistant's buttons too) look again.
- **`data/SettingsSync`** (rules in `SyncedRules`, pure, tested): a user's settings
  across devices, in two lists: `Seidr: Profile` (public: picture, colour) and
  `Seidr: Settings` (private). Each setting has the time it was chosen and the newest
  wins (`PLAYED`, Home's playlist order, merges play by play); unknown names are kept; the last two versions stay in the comment in case one is
  damaged. Changes also go straight to the user's other devices over Connect (`Synced`),
  about a second sooner. Each device also puts its Connect key's fingerprint in `Seidr: Profile`, for everyone signed in on it
  (`DeviceKeys`, pure, tested: renewed monthly, counts for 90 days, taken back on signing out). **That's what proves whose a
  device is, never Wi-Fi, mDNS or what it says of itself.** It compares rather than being told, so to sync something more, add it to
  `local` and `take`. Never secrets, nor what's about the device (Wi-Fi only, locks);
  Connect's is the one exception, worth nothing without the password.
- **`data/SettingsBackup`** (pure, tested; Settings → Back up settings): a JSON file of the same `{name: {v, t}}`, plus this device's own
  under `here`. Linux reads and writes the same file, so a name means the same in both. Restoring counts as choosing now, so it
  reaches a person's other devices. Never Connect's secret, device keys, logins or locks. A new per-device setting goes in `hereSettings`; `SettingsKeptTest` fails until it does.
- **`share/`** (queue sharing; rules in `ShareRules`, pure, tested): joining the
  queue of someone near, on the same Wi-Fi (`Connect.around`) or in Bluetooth range
  (`ui/player/TogetherDialog`, with its own button in Now Playing where the server has other listeners; Play on is only for places). It goes through the server, which vouches for who
  owns a list, so there are no codes. On the same Wi-Fi the same notes also go straight
  over Connect's socket (`dialShare`, keyed by ECDH between the keys in `Ask.key` and
  `Room.key`), and the server's copy follows every 10 s in case the line drops. Near each
  other they go by Bluetooth, signal or not (below). Each device taking part has a `Seidr: Queue` list
  while it does (`ShareBox`): a guest's holds an `Ask` (then numbered `ShareOp`s), the
  host's a `Room` (members, how far it's got with each one's ops, the queue around the
  current song). Ops name queue entries by key, never by index.
  - The host is the device making the sound, for whoever's login it plays with
    (`Graph.login`). When the music changes device everyone goes with it (`moveTo`, `adopt`,
    `Room.movedTo`). The device that sent it shows who's in and may answer (`mirror`).
  - Everyone in the queue gets the play: their own device logs it from `Room.played`
    (`ShareRules.owed`), so one that slept catches up.
  - `ShareSession` (in `PlaybackService`) is both sides. A guest's
    session gets a `RemotePlayer`, and their own queue waits.
  - Being let in lasts for that session. Kids (`kidOf`) only add approved songs, at most
    three waiting, in turns, and remove their own; the host enforces it, its own kids'
    songs against its own list (`Kids.own`, kept fresh by each sync pass, so it's there
    with no signal). With Android Auto connected, everyone gets in unasked (the
    driver can't answer) and `Announcer` says so. A guest's phone leaves the queue
    whenever Android Auto connects (`CarSignal`, as the session's controllers say so late), and can't join anyone's while it's connected, so the car has its own: every way in goes through `Seat` (pure, tested). The guest account can't join.
  - A kid joining turns clean mode on (unless nothing's approved), on the device that sent the music. It goes off once no kid
    is in the queue and the car's disconnected: one who leaves the queue is still in the car.
  - **Bluetooth** (`Nearby`: LE, an L2CAP socket, no pairing; phones, not TVs). The host
    advertises while it could be joined and the guest scans, so the phone talking to the car does
    least. The advert is a random tag and the socket's number, nothing about whose it is.
    Two strangers swap keys (`ConnectChannel.meet`), then show they're on the same server by
    salted hashes of public playlists' ids (`ShareRules.places`): nobody else is told a name.
    Whose each is, the server vouches for (`DeviceKeys`), as last heard: somebody who has only just
    signed in can't join this way until both phones have been online once (Luke's decision, December 2026). `Room.tag` is how a guest already
    in finds the host again. Closing the socket can lose what was just sent, so whoever
    leaves waits for the other to hang up.
  - A song the host can't play (no signal, not downloaded) or a kid may not have is left
    out, and `Member.no` tells the guest why. In someone's queue a guest's own lists aren't
    greyed out offline: what plays is the host's business.
  - `LiveEvents` stays open off screen while a queue is shared or could be joined.
- **`share/Own*`** (one queue per person; rules in `OwnRules`, pure, tested): each device
  writes one private `Seidr: Queue` list (told from shared queues' by its comment's prefix,
  so older versions hide it too): a `Hold` (it answers for the queue: 500 songs around the
  current one, and when it was `chosen`) or an `OwnAsk` (it shows another's, with numbered
  `ShareOp`s). Every device comes to the same answer from the same notes (`decide`): playing
  beats paused, then the last to have play pressed; the rest stop and take their notes away.
  - `OwnSession` (in `PlaybackService`) follows with a `RemotePlayer`, only while someone's
    looking, and shows it as `Connect.active`. Paused over 10 min, or past its song's end and
    silent, a queue is copied instead. In the car it's always copied, so play is for the car.
  - Music sent over Connect is the receiver's to answer for (`OWN_VERSION`+; its sender does
    it for anything older, and for Cast). `ConnectSession.moving` holds `evaluate` off meanwhile.
  - Never the guest account's, nor an `open` session's (Home Assistant's). Off per device:
    `Settings.oneQueue`. Anything that starts new music goes through `Own.asksFirst`.
- **`data/Wrapped`** (a year in music; rules in `WrappedRules`, pure, tested):
  playlists named `Seidr: Wrapped! <year> (<user>)` with stats as JSON in the comment
  (format in `docs/wrapped-playlists.md`), made by an outside tool or by `WrappedMaker`:
  after a sync from 2 December to the end of January, for each login here (not the
  guest account), once, from Navidrome's play log, only if the log covers the year.
  Seiðr's say `by: seidr`; a tool's always wins, and only Seiðr's own are ever deleted
  (`WrappedRules.extras`, also hidden: unfinished ones and another device's twin).
  Only one owned by the user it names, with stats that read, counts; anything
  else stays an ordinary playlist, and a bad field only drops its page.
  `Library.wrapped` is the user's own, by a short name; `playlists` has nobody's, so look in both to find one
  by its id. They're in a folder called Wrapped (`WrappedRules.folder`, `ui/screens/WrappedFolderScreen`) that only
  Seiðr has: a real one would put its name in front of theirs, which is what they're known by. Read-only to the user (Save a copy works), no star, no history, ranked order
  by default. `ui/wrapped/WrappedStory` is the story, an overlay
  (`AppActions.wrapped`) that opens itself once per device (`WrappedSeen`). Its
  music (`playback/StoryMusic`) is a separate player on the device showing it,
  never the queue: that's only paused (wherever it plays) and resumed. Both
  players get songs through `SongSource`. Pages are drawn from one clock at a
  fixed size scaled to the window. The shared picture is the summary card, recorded from its `GraphicsLayer`.
  Each year's look (`WrappedYear`, pure) comes from the year alone and must never change
  (`WrappedYearTest`, against `wrapped-years.txt`). `WrappedMaker.picture` uploads a still of the
  cover to any Wrapped! without a picture.
  Its cover is drawn and moves (`WrappedCover`; lists use `PlaylistCover`), and its
  page has the story's look and backdrop (`ArtPage`'s `fixed`). Both stop
  while covered (`LocalCovered`), in the background or with animations off. A
  screen that never stops moving can't be read by `uiautomator`.
- **`data/ClientCert`** (Settings → Backup and connection): a client certificate for
  servers behind a proxy that asks for one, from one of two sources (choosing
  one clears the other): Android's KeyChain (only the alias is kept, in
  `device`), or a .p12 imported in the app (`ui/components/CertImport`) for
  phones that can't install certificates (Family Link's
  `no_config_credentials`), its key and chain kept in `Secrets`. A
  `seidr-cert://client-cert?p12=…&password=…` link (a set-up page's one-tap
  import) only offers one: any page can fire it, so nothing changes until the
  user confirms. `Graph.baseHttp`, for the user's server (streams too), presents it;
  anywhere else (GitHub, lrclib.net) goes through `Graph.publicHttp`, which never does. Only to
  servers that name its CA or none. A server asking with none chosen sets
  `requested`, and `MainActivity` asks once per launch: the system picker, or
  the import offer where that can't help. A change makes a fresh `SSLContext`
  (a resumed session would skip the certificate), evicts pooled connections
  and requests a sync.
- **`data/NavidromeApi`**: Navidrome's native `/api/…` (JWT from
  `/auth/login`), for what Subsonic lacks: starred playlists (Subsonic takes
  the star but never shows it; `Library.stars` is Home's Starred row of
  albums, artists and playlists, never songs: those are Loved; Loved itself
  can be starred, as `StockStars` has it, per user). `PlaylistPictures` uses it for
  playlist pictures (a playlist with one shows it, not the mosaic), framed
  in `PictureCropDialog` (`PictureFrame` is the pure maths). JSON bodies must
  be typed exactly `application/json` (no charset): otherwise Navidrome takes
  a playlist POST for an M3U import.
- **Smart playlists**: `data/SmartRules` (pure, tested) reads Navidrome's
  rules into groups of rules; anything it doesn't understand (an unknown
  field, test or shape, other top-level keys) is kept and written back
  exactly, shown read-only. `SmartPlaylists` reads, saves and creates them
  through `NavidromeApi`: a save goes ahead only if the server's rules still
  equal what the editor loaded (else `Conflict`), and every set seen goes into
  `PlaylistHistory` first. `ui/screens/SmartRulesScreen` is the editor (rule
  rows edited in a dialog). Subsonic's `readonly` also marks other people's
  ordinary playlists, so "smart" is `readonly` and mine, or in
  `SmartPlaylists.ids`. Navidrome accepts any field name (an unknown one
  matches nothing) and refuses an empty group (422), so the editor offers
  only `SmartField` and blocks empty groups. Not for kid logins.
- **Playlist folders** (`data/Folders`; rules in `FolderRules` and `FolderTree`, pure, tested):
  a folder is a smart playlist with the comment `Seidr: folder`, matching any of the playlists
  in it (`inPlaylist`), so it syncs and plays like any other. Those rules are the only record of
  what's in it; `FolderStore` keeps the last seen for offline. Server names carry the path
  ("Decades - 90s - Alt") for other apps, and `Library.playlists` takes it off, so write names
  through `Folders`, never `Playlist.name` as shown. One marked `Seidr: plain folder` (`isPlain`) is the
  same on the server, but shown with no play buttons or songs, and left out of the car's lists;
  Combine songs in its menu (`setCombined`) changes only the comment. Navidrome refuses an empty folder: one that
  would be left with nothing is deleted (`emptied`). A playlist with no picture chosen for it shows its nearest
  folder's (`FolderTree.picture`; the server's mosaic isn't one), except on the folder's own page, whose rows show only their own, and Home's row has what was played, never its folder (`shelf`). It works a folder's songs out again only
  about 5 s after the last time, so `settle` looks again once a change inside has had time.
- **`data/LiveEvents`**: while the app is on screen (or a queue is shared), listens to Navidrome's
  native `/api/events` stream (token from `NavidromeApi`). Events only trigger
  sync or screen reloads; on any failure it backs off and polling carries on.
- **`connect/`**: Connect (LAN only; the rules are at the top of `ConnectProtocol.kt`). Each install advertises `_seidr._tcp`
  over mDNS. One that's found but can't be called, for its firewall, is asked to call back (`CallBack`, tested; only Seiðr for Linux does, with `b=1`). Signed in, it's tagged from `ConnectKeys.own` (username + password, not the URL, and the
  secret their devices share) and frames are AES-GCM under a per-connection key from it.
  The secret (`data/ConnectSecret`, pure, tested) is 32 random bytes in `Seidr: Settings`, made only when the server has just shown
  there's none, and used only once it's been read back. **Not known yet isn't the same as none**: until the server's been asked, a device
  is nobody's own (Cast and other people's devices still work); only the guest account, or the server's own refusal, means the
  password alone. Versions before it aren't answered as own devices, only listed (`Peer.old`: "Update Seiðr on it first").
  **The device making the sound runs the session; whoever sends a song checks it's allowed.**
  `ConnectSession` (in `PlaybackService`) is both ends. Anyone near can call it: until they're let in they're the `Door`'s (threads, places and time of
  their own; tested), and whatever they send may only ever end their line, so nothing they say goes to a player or a screen unchecked (`sound`, `apart`):
  - **Receiver**: the sender's login comes with the music (`Guest`, held only in
    `Graph.guest`, which the client falls back to; sync never uses it). It holds the queue, logs the plays, announces Listening now and takes
    joiners as that login, and never filters. Its screen is `SignedOutScreen`'s `GuestPlayer`:
    Now Playing and an editable queue, never the sender's library. Meanwhile it's still found, and can be taken back, by
    the account that was in use (`Connect.lend`; `Advert`, pure, tested). The session ends on
    `Release`, Disconnect, someone else's `Guest` or a sign-in, or 5 min after the queue does
    (at once with `once`). Its queue isn't saved and its scrobbles aren't queued for retry.
  - **Receiver, its own account's music** while that account's in use (`OwnMusic`, pure, tested): nobody's put away and
    `Graph.guest` stays empty. It's the account's own queue, saved and shown over its own library, and the session
    (`ConnectSession.mine`) is only who controls it. `Release` or its end leave the queue there, paused.
  - **Sender**: a `RemotePlayer` (a `SimpleBasePlayer` sending `RemoteOp`s) goes in the
    media session, so app, notification and volume keys drive the remote. It may sleep or
    vanish: nothing stops there, and it comes back by session id (`Guest.resume`,
    `Connect.casting`, after a restart too), without the login, and only to the key the device is
    known by (`HostKeys`; an own one says its key inside the account's own line, `Hello.key`). Only a refusal under that key says it's over (`RefusedException`), never a dropped line or another handshake's name. `Ended` means it's over: the queue comes back here, paused.
  - Picker: `ui/player/DevicesDialog`, only with something queued. Playing on a device always replaces what's there.

  `HostVolume` (rules in `VolumeRules`, pure, tested) is the host's volume. Over HDMI
  ARC Android ignores `setStreamVolume`, so requests become `adjustStreamVolume` steps
  (CEC), paced by `StepPacer` (a receiver takes about five a second and queues the rest), and `State.volumeSteps` tells controllers; the level is a stand-in until
  the receiver is first seen reporting its own.
  An emulator advertises the laptop's address as `h` (from `debug.emu.lan_host`)
  and listens on `EMULATOR_PORT`, which the laptop forwards.
  - **Anyone's devices**: signed out (or with the picker up, or letting anyone play), a device
    advertises `g=1`, and anyone signed in can play on it or sign it in (Settings → Sign in a
    device). `u=1` while someone's using it: it can't be signed in. The channel
    keys from ECDH against the host's long-term key (`Connect.identity`) with
    a committed nonce exchange. Playing takes the key on trust the first time and
    remembers it by device (Play on marks one that's neither met nor listed as the user's own New: `Connect.isNew`); both screens show a six-digit code (`ConnectKeys.code`)
    only if it has changed since, and always for signing in (`SignIn`: the host pings the
    server, then saves it; `data/Account`).
  - **A forgotten code** (`LockCall`): while "Forgot your code?" is open the advert says `f=1`, and only then does the network take Bluetooth's
    handshake (`ConnectChannel.meet`). Settings → Sign in a device on the other one asks once, and no password goes over. The server's lists say
    whose both devices are, so there are no digits. A device that asks who's listening, or ever has (`LockReset.anyones`), wants the account's password first: anyone may have picked them there, and put a lock on them too, so a lock there doesn't count.
  - The retro PC's bridge and Home Assistant (outside this repo) speak the same protocol.
    A kid-like login (`kidOf`, Home Assistant's too) sets what joiners may add (`Kids.visiting`).
  - On Android TV, `TvKeeper` (a "connected device" foreground service,
    started at boot, on update and at app start) keeps the process out of
    the freezer so Connect answers with Seiðr closed; a frozen app never
    answers. Android still won't let it open itself (background activity
    launch), so playback arriving there plays without the screen following.
  - Signed out, the app is `ui/screens/SignedOutScreen`: an idle Now Playing
    with Log in, or the sender's music (Now Playing, its queue, lyrics,
    visualiser) in their colour (`portableTheme`).
- **`cast/`**: Google Cast (speakers, groups, TVs) with no Google libraries,
  after pychromecast (credited in `README.md`). `CastWire` hand-encodes the
  protobuf frames, `CastChannel` is the TLS socket (devices' certificates
  can't be checked), `CastLink` launches the Default Media Receiver and
  matches replies. `CastPlayer` (a `SimpleBasePlayer`) goes in the session
  like `RemotePlayer`, via `ConnectSession` (`Peer.cast`, found by
  `CastDiscovery` and listed in Connect's picker). Seiðr's queue stays here:
  the receiver holds a window (`CastQueue`, pure), each item's `contentId`
  is its queue key, and repeat-all and scrobbles are ours. Speakers never get
  server links: they fetch from `CastRelay`, a small HTTP server on this
  device (random per-session path, queue songs only, kid and clean rules, local files
  first, else proxied with Range). Google speakers ignore local DNS, and the
  relay keeps the login here. `CastLiveTest` runs against a real device only
  when `SEIDR_TEST_CAST` names one.
- **`update/`**: self-update from GitHub Releases. `Updater` reads the latest
  release's `version.json` on resume (30 min throttle; off via Settings →
  About), downloads the APK it names, verifies sha256 and offers a dialog. With it
  comes the profile (`.dm`, from `src/main/baseline-prof.txt` and the libraries' own):
  without one Android leaves a sideloaded app uncompiled until it's idle and charging,
  which a slow TV feels badly. A missing or bad one never stops an update.
  On a TV the system's installer does it (`hand`): it shows progress, then Done and Open,
  where a session of ours leaves nothing on screen. It takes no `.dm`, so the new version
  is only compiled the next time the TV's in standby.
  Check for updates installs straight away. Builds without the release
  keystore (debug, forks) have an empty `UPDATE_URL` and never self-update.
  Betas are GitHub prereleases (never "latest"): with Settings → Beta versions
  on (per device, in `device`), the check reads the release list
  (`RELEASES_URL`, unauthenticated API) and takes the newest of either kind
  (`Versions.newest`). Installs only ever go up, so turning betas off keeps a
  beta until a newer release.
- **`vis/`**: the MilkDrop visualiser (Now Playing's middle icon).
  - `VisEngine` drives libprojectM through `ProjectM` (JNI,
    `src/main/cpp/milkdrop_jni.cpp`): preset choice, the tuner, heavy presets.
    Presets change every 30 s or on a hard cut. projectM always draws to the
    default framebuffer.
  - `VisualiserActivity` (its own activity, full screen) runs it on a
    `GLSurfaceView`, paced to 60 fps by deadlines, not by time since the last
    frame (presets step per frame, so faster runs them fast; the Quest's
    panels are 72 Hz).
  - `VisOverlay` (Compose, over the GL surface; no frame cost): track card;
    playback by gesture (tap/select plays/pauses, sideways skips, each with
    a passing sign, pages up or not); a double tap is the next preset (touch
    only). Up/down turn through `VisPage`s
    (preset flag, back/forward and heart; track, with Now Playing's
    `ArtworkPager`; the playing playlist's own picture, only while there is
    one (`QueueEntry.ctxPlaylist`, with `ctxArt` carrying the picture for a
    device that can't look it up, e.g. a guest's); lyrics, queue, logo; none at first); Back puts one away; pages never time out. They
    sit centred with no panels, just shadowed white text, and reuse Now
    Playing's pieces via a stand-in
    `AppActions`; the logo page is `LogoSprite`, drawn by `VisEngine` after
    projectM (a hold swaps in luke255's logo until the visualiser closes: its circles are bass, mids
    and treble, each passed on clockwise at every drop, rules in `LogoMotion`, pure, tested). The close cross shows only on a headset. `VisWarning` (flashing
    lights) shows once per device for each mode, from Now Playing's buttons.
    The first preset is a hard cut, so projectM's idle logo never shows.
    `VisPrefs` (in
    `Graph`) holds its settings and loved/hidden presets (per user, by
    `Graph.user`, so a guest's come back when they sign in) and the tuner's
    memory (per device); Settings → Visualiser
    (`VisualiserSettingsScreen`) lists them, previewing via
    `VisualiserActivity.preview`.
  - `TapSink` wraps ExoPlayer's audio sink and copies decoded PCM, with
    timestamps, into `VisAudio`, which hands the renderer what's *audible*
    (decoding runs ~0.5 s ahead). Never enable audio offload: the tap goes
    silent.
  - `Autotune` holds the frame rate by trading quality live (a finer
    mesh, then transitions, then render scale); it's pure and unit-tested. Per device it
    remembers its usual level, each preset's level, the presets too heavy to
    show, and a 30 fps last resort. A new preset starts at the median of
    where recent ones settled.
  - `xr/` (Quest only, opened from Now Playing beside the visualiser):
    `XrVisualiserActivity` is an immersive OpenXR activity in its own task
    (`src/main/cpp/xr_jni.cpp`, library `seidrxr`). It renders the same
    `VisEngine` into a pbuffer and copies each frame to an equirect2 layer
    (150° x 100°, at infinity). Controller input comes through OpenXR actions.
    `PlaybackService.onTaskRemoved` ignores that task.
  - Presets and textures aren't in the APK: `PresetPack` downloads the Cream
    of the Crop and texture-pack archives from projectM's GitHub (automatically
    on an unmetered network, or when the visualiser is first opened) into
    `noBackupFilesDir`. `assets/milkdrop/manifest.txt` (written by
    `scripts/milkdrop-manifest.py`) pins both commits and lists every file with
    its git blob hash; only listed files are used, and all must match. Presets
    are read straight from the kept zip; textures are unpacked. Credits are in
    `README.md`.
- **`ui/`**:
  - Compose with Material 3, always dark. `ThemeChoice` (Settings → Colour)
    is System (Material You), Neutral (the original near-black look) or a
    seeded colour; `Palette.kt` builds tonal palettes in CIELAB LCh, so no
    material-color-utilities.
  - Now Playing overrides the theme with a scheme from the current cover
    (`ArtPalette.kt`, whatever the theme, Neutral included), and so do album pages (`ArtPage`
    in `Wash.kt`; the shell draws its gradient), and playlists with a picture of
    their own (from it; the mosaic doesn't count). Other playlists and
    artists keep the theme. Every colour-from-art look goes through one rule
    (`artLookOf`, `rememberArtLook`/`loadArtLook`, `lookOrDefault` in
    `ArtColourLoader`), shared cards (`ShareCard`) included. The palette's thresholds were tuned on the
    real library, so check changes against many covers, not one. A new
    scheme recomposes everything under it, so `SchemeFade` steps the theme
    and draws the wash per frame; never animate the scheme itself.
  - `ui/player/ScreenRest`: with `Settings.keepAwake` (per device, on for TVs) Now Playing
    keeps the screen on while music plays. Playing or paused, two minutes alone fades its controls (not the song's name and progress, which move to the middle) and dims, and
    against burn-in the cover and song swap sides every 5 minutes (lyrics wait for a break, `Lyrics.quietAt`, or the next song; stacked, the picture moves a little each minute). The first press only wakes it. Keep a screen on with
    `Modifier.keepAwake`, never `View.keepScreenOn` (they'd undo each other).
  - Navigation is our own `Navigator` (a back stack per tab; each `Entry` owns
    a `ViewModelStore`), not navigation-compose.
  - `MainScreen` switches layouts at 600dp. Narrow: screens scroll under a
    floating slim nav bar, so scrolling screens end with
    `bottomContentPadding()` (`LocalBottomChrome`). Wide (Fold inner screen,
    TV): rail with Settings at its foot, rounded list + detail panes (nothing
    overlaps, so remote focus never hides). No mini player: both bar and rail
    end their tabs with a Now Playing item. Now Playing/Queue are full-screen
    on both (Now Playing shows its own toasts, on the artwork, clear of its buttons), as is album or playlist art when tapped (`FullArtView` via
    `AppActions.fullArt`; fades with predictive back; not on TV), and the screens under them aren't drawn once covered (the
    TV's GPU can't afford both). Search and Library
    use `TabHeader` (title, Offline pill, actions; on narrow, Library's
    actions end with the Settings cog). Home has no header.
  - Settings shows only what most people change; the rest is behind Advanced settings
    (`Settings.advanced`, per person, synced), which hides and never resets. Decide which a new setting is.
    Its sections and their order are the same on Linux (`Part` there): move something in both.
  - `AppActions` (via `LocalActions`) is how screens navigate, play, toast
    and open the add-to-playlist dialog.
  - Pictures from the server go through `CoverImage` (in `Cover.kt`), which tries again when the
    server's back within reach (`ServerStatus.returns`).
  - All user-visible text is in `res/values/strings*.xml` (by area: `strings`
    for non-UI, `strings_settings`, `strings_library`, `strings_player`,
    `strings_smart`, `strings_wrapped`, `strings_accounts`, `strings_share`), one
    whole sentence per string with positional args, `<plurals>` for counts;
    translations in `values-<lang>/`. Lint fails on a missing translation, so
    new text needs every language. Non-composable formatters read through
    `AppText` (set in `SeidrApp`). Server playlist names stay code constants,
    passed in as arguments.
  - Android TV (leanback launcher, banner) is driven by remote; `ui/Focus.kt`
    holds the D-pad rules. Overlays trap focus (`overlayFocus`), screens open
    on their `primaryFocus` and Back returns via `rememberedFocus`, text
    fields use `selectToEdit` (its modifiers mustn't change while focus is in the
    field, or typing loses it), filled buttons get a `focusRing`. A focusable
    must not sit inside another clickable (arrow keys can't reach it), and
    any custom gesture needs a key equivalent. List rows are made quickly under a
    held arrow, on slow hardware: read focus only while drawing, keep swipe, menus and
    fades out of them, and let nothing on screen animate for ever. `HeldArrow` drops
    repeats until the screen catches up: once focus is out of sight, Compose makes every
    row up to it again for each step. `LocalIsTv` drops downloads,
    pull-to-refresh and battery settings on TV.

## Rules that must hold

- **Deletion only follows a complete, trusted fetch.**
  `SyncPlanner.isTrustworthy` checks that counts match, and an empty list
  needs a second signal before it's believed. Not-found must be confirmed:
  a playlist needs both the listing and a direct fetch; an album needs two
  fetches. Never let the lenient client or `ResponseStore` feed sync.
- No pass takes most of somebody's downloads without their say (`DeletionRules`): a server whose
  music isn't mounted gives the same complete, wrong answer every time.
- Files are deleted only in `SyncEngine.filePass`, and only for tracks with
  zero claims from anyone on the device that aren't currently playing (`NowPlaying.currentSongId`).
  A re-download (size or suffix changed) keeps the old file, which plays
  until `DownloadWorker` replaces it.
- Subsonic has no reorder call. Reorder sends the whole list, and only when
  a fresh fetch equals what the user saw (`EditResolver.reorder`); otherwise
  it's a `Conflict`. Removes resolve the index by song id against a fresh
  fetch. Undoing a remove may put the old order back under the same guard (a
  fresh fetch holding exactly the same songs, `EditResolver.undoRemove`).
  Never rewrite a whole playlist for any other edit.
- A playlist whose tracks are all downloaded by other sources shows as
  downloaded (badge, Downloaded filter) but its Download toggle stays off:
  the toggle means "I asked for this". `Library.warmPlaylists` keeps every
  playlist's track list in the display cache (Wi-Fi only) so it opens offline.
- Offline edits (add, remove, rename) are queued as intents and replayed
  first on each sync pass. Create, delete and reorder need the server.
- Ask before adding a library beyond the core stack (Compose/Material 3,
  Media3, Retrofit/OkHttp, kotlinx.serialization, Room, WorkManager, Coil).
  Extras so far:
  `material-icons-extended`, `lifecycle-process` (both AndroidX), the
  Khronos OpenXR loader (Quest visualiser, via prefab) and libprojectM (LGPL-2.1, vendored unmodified in
  `src/main/cpp/projectm` and shipped as its own `.so`; keep it that way).

## Sync edge cases (each one a `SyncEngineTest` case)

| Case | Behaviour |
| --- | --- |
| Track removed from a playlist but in an offline album | Stays: the album still claims it |
| Playlist deleted on the server | Source removed, claims dropped, unclaimed files deleted |
| Built-in playlist comes back empty or can't be worked out | Nothing is deleted; claims stay |
| Most of someone's downloads would go (50 or more) | Nothing is deleted until they say so; new songs still download |
| Track deleted from the server library | Claims dropped, file deleted |
| Removed track is currently playing | Finishes playing, then gets deleted |
| Storage full | Downloads pause with a notification; claimed files are never evicted |
| Server unreachable | Nothing is deleted; playback continues from local files |

## Build, test, release

- Versions: AGP 9.4.1 (built-in Kotlin), Kotlin 2.4.21, KSP 2.3.13,
  compileSdk/targetSdk 37, minSdk 28 (`oldestSdk`, for older TVs). Native: NDK 30.0.16248370 and CMake
  4.1.2 (in the SDK), ABIs arm64-v8a and armeabi-v7a (some TVs are 32-bit).
  Native builds are incremental (`app/.cxx`); a clean one adds ~25 s.
- Tests: `./gradlew :app:testDebugUnitTest`. `LiveServerTest` runs against a
  real server only when `~/.config/seidr/test-server.properties` exists (or
  `SEIDR_TEST_SERVER` names another file, e.g. for gonic); with
  `allowWrites=true` it creates, edits and deletes a scratch playlist.
- Version: `seidr.version` in `gradle.properties` (major.minor.patch, or
  major.minor.patch-beta.N for a beta of it); versionCode is derived from it
  (`update/Versions`, mirrored in `app/build.gradle.kts`): major·10⁶ +
  minor·10⁴ + patch·100 + (N, or 99 for the release). `seidr.repo` names the GitHub repo that
  releases and self-updates come from.
- Signing: `~/.config/seidr/release.jks` plus `signing.properties`, outside
  the repo. Without them release builds are unsigned. The debug build has the
  `.debug` suffix and installs alongside the release build.
- `CHANGELOG.md` (root, newest first, `## <version>` + `- ` items written for
  users) is the one source for Settings → What's new (bundled as an asset),
  the update prompt (`version.json`'s `notes`) and the GitHub release body.
  Add entries as you go; a section newer than `seidr.version` on top is fine.
  `ChangelogTest` needs a non-empty section for `seidr.version`.
- `docs/showcase.tsv` says what the README, website (`docs/index.html`), stills and
  clips each show. Adding or changing a feature? Update its row, and the text it
  names, in the same commit. `release.sh` refuses a version it isn't marked as
  reviewed for (`scripts/showcase-check.py`).
- The website is for Seiðr for Linux too (its repo has none): what both apps do is told once, the rest under "On Android" or
  "On Linux". Say nothing of Linux that isn't in its README. `docs/clips/linux-*` are made in its repo (`scripts/film.py`) and copied here. The
  Flatpak's address is in the Install button only.
- `docs/pictures.tsv` says in words what each still and clip has on screen. Changed how something
  looks? Search it, refilm only the pictures that show it (`scripts/showcase.sh --update <name>`,
  on the emulator) and correct their lines. Don't replay them all to find out. Clips must loop seamlessly: one that
  doesn't is never published. The filming build is `-Pseidr.demo` (`app/src/demo`, its
  own app id and build folder); `Demo` holds its few hooks in the app, unset in every
  other build. See `scripts/showcase/README.md`.
- Lint must pass (`:app:lintDebug`, no baseline; deliberate checks are
  disabled in `lint {}` with reasons). `scripts/hooks/pre-push` runs tests and
  lint before every push (`git config core.hooksPath scripts/hooks` once per
  clone); CI (`.github/workflows/check.yml`) runs the same plus a debug
  build (the only check of the native code) and an unsigned release one (R8's). Actions are SHA-pinned and
  bumped by Dependabot; release signing stays off CI.
- Release: bump `seidr.version`, commit on main, run `scripts/release.sh`. It
  refuses a version not above every release so far, or unless `CHANGELOG.md`'s
  top section is that version (a beta's is its release's: no beta sections) and the
  showcase list is reviewed for it, runs tests and
  lint, builds `:app:dist` (signed APK, its `.dm` and `version.json` in `build/dist/`),
  pushes, and publishes a GitHub release with those files and that section as
  its notes; the tag is `v<version>`.
  It needs a token with Contents read/write (`GITHUB_TOKEN` or
  `~/.config/seidr/github-token`).
- Debug builds only: `scripts/debug-account.sh` signs in or adds a kid
  without typing (adb text input drops characters in password fields).
- Installing over adb: `adb install-multiple -r -i eu.bradshaw.seidr <apk> <dm>` (the
  `.dm` must share the APK's name; time nothing on a TV without it). The `-i`
  makes the app its own installer of record, so later self-updates skip the
  confirmation prompt.
- Android 17 devices: `adb install -r` kills the app; `uiautomator dump`
  fails while playback is animating, so use screenshots.

## Gotchas

- Never ask for a permission cold: explain first, when it's needed, and by ourselves only once
  (`data/PermissionAsk`, `ui/components/PermissionDialogs`). Allow buttons use `rememberPermission`;
  `MainActivity.onResume` starts what a grant allows.
- LMS takes an API key in the password's place (3.79+), so there's no separate key login.
- Android 9 to 13: what they lack is in `data/OlderAndroid` and `connect/ServiceWatcher` (mDNS
  there is asked, one at a time, every 15 s, not told). Lint's `NewApi` finds the rest. No
  Bluetooth sharing or widget colours before 12, and `res/xml/backup_rules.xml` must match
  `data_extraction_rules.xml` (11 and earlier read only the first, so a secret left out of it
  would be backed up). Before a release, try it on an Android 9 TV emulator, which is x86:
  `-Pseidr.abi=x86`.
- Android 17: a LAN server address (e.g. 192.168.1.20) needs the runtime
  `ACCESS_LOCAL_NETWORK` permission. Login asks for it before the first ping, and
  so do Play on, Sign in a device and the signed-out screen. Tailscale addresses don't need it.
  Without it, any mDNS use pops a system device picker, so Connect neither
  advertises nor discovers until it's granted and someone is signed in
  (`Connect.lanAllowed`, `onLanGranted`).
- Android Auto only shows sideloaded apps with "Unknown sources" enabled in
  Android Auto's developer settings.
- Samsung themes can leave the Android 14 role colours (`system_primary_dark`,
  which `dynamicDarkColorScheme` reads) out of step with the tonal palettes
  (`system_accent1_*`); a Galaxy lavender theme gives blue roles. The System
  theme therefore reads the palettes. Check with
  `adb shell cmd overlay lookup android android:color/<name>`.
- Navidrome smart playlists (`readonly`) bump `changed` on every read, so
  they're fully fetched on every pass. That's correct, just not cheap.
- `getPlaylists` song counts can differ from `getPlaylist` (missing files).
  Completeness is checked against the full fetch's own `songCount`.
