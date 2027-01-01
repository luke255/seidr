# What's new in Seiðr

Newest first. Each version's list is what the app shows under What's new and
what its GitHub release says. Write for people using the app: what changed for
them, not how.

## 1.25.0

- Smart playlists can use more about a song: its album's and artist's rating, star and play count, when its file was changed, its language, codec, sample rate and bit depth.
- A rule can look for what "is missing" or "is present", such as songs with no genre.
- A smart playlist's limit can be a percentage of the songs that match, as well as a number of songs.
- In a smart playlist's rules, one about a playlist says that the song "is in" it or "isn't in" it. It said that the playlist "has the song", followed by the playlist's name.
- A rule with nothing typed in it, or with a range that ends before it starts, can't be saved by mistake: Seiðr asks you to check it.
- Date added, Last played and Date loved no longer offer "is" and "is not" a date. Your server keeps the time as well as the day, so those never worked. Rules that have one keep it.

## 1.24.1

- When music from another device is playing and nobody's been picked on this one, Back from Now Playing goes to Who's listening? rather than closing Seiðr. The music plays on until you pick someone.
- Fixed: if you picked something new just as your music started on another of your devices, it could stop again straight away.

## 1.24.0

- Song radio plays a song and then others that sound like it: choose Start song radio in a song's menu. Your server needs Navidrome's AudioMuse-AI plugin, or another like it. Without one, it isn't in the menu.
- Journey to another song, in the same menu, plays songs that lead little by little from one to the other. It needs the plugin too.
- Artists have a Similar artists row, if your server knows any.
- If the song is already playing when you start its radio, or a journey from it, it plays on and only what comes after it changes.
- Home's Playlists row shows the playlist you played, not the folder it's in.
- A playlist in a folder shows the folder's picture until you give it one of its own.
- A folder's page lists its playlists in rows, with a picture only for the ones that have their own.
- Back up settings and Restore settings, in Settings → Backup and connection with Advanced settings on, save your settings and this device's to a file and put them back. Seiðr for Linux can read it too. There are no passwords or PINs in it. Not on TVs.
- Music you send to a TV or another device you're already signed in on no longer takes over the whole app there: Back closes Now Playing, and your library's behind it.
- Settings has new sections, so related things are together: Kids and guests are with Accounts, playlist order and the visualiser with Appearance, reporting problems with Library, and Your devices has One queue on all your devices and Let anyone play here. Nothing you've set has changed.
- Fixed: on a TV, Seiðr could crash while the TV was starting, or when it was woken in the background, and then other devices couldn't find it until it was opened.

## 1.23.2

- Signing in a computer running Seiðr for Linux, or playing on it, works even if the computer has a firewall. It needs the newest Seiðr for Linux too.

## 1.23.1

- Logging in for the first time tells you about the few playlists Seiðr keeps on your server, before it makes any. Other apps show them.
- Seiðr has no analytics, so if you'd like me to know you use it, there's now Settings → About → Say hello. It opens a discussion on GitHub. If you run your server, Featured on Home mentions it once too.

## 1.23.0

- Home has a Featured section at the top, for what's worth a look now. Hold anything in it to hide it.
- Seasonal playlists: choose Seasonal in a playlist's ⋮ menu and say which days of the year it's for (25 November to 25 December, say). It's in Featured then, every year, for everyone you share it with. Hide it and it's back next time. Library has a Seasonal filter once you have one.
- If you run your server, you can feature one of your playlists for everyone: choose Feature in its ⋮ menu. It lasts a week, and Seiðr says which day it ends.
- Every year's Wrapped! is now in a folder called Wrapped with your other playlists, instead of a row at the bottom of Home. This season's is in Featured until the end of January.
- Now and then Featured has an announcement from Seiðr itself. It goes once you've read it.
- Add to playlist goes through your folders: tap one to open it there and then.
- "The" no longer counts when sorting by name, so The Beatles are under B. Your server's own list of words to ignore is used, which on Navidrome has "A", "Los" and "Les" in it too. Albums, artists and songs also skip any punctuation they start with.
- Dragging a song in the queue, or a playlist you're reordering, scrolls the list when you get near the top or bottom.
- Fixed: a song being dragged in the queue went behind the ones below it.

## 1.22.1

- Fixed: what you're playing could go missing from Listening now for everyone else when two of your devices changed at the same moment.
- Fixed: on a slow connection, a playlist you'd just changed could go back for a while to how it was before.
- Fixed: someone listening together with you could be dropped when the music went to another device and straight back.

## 1.22.0

- Playlist folders, as deep as you like: Decades, with 90s in it, with Alt in that. Make one from Library's + button, or use Move to folder in a playlist's ⋮ menu. A folder can just keep playlists together, or combine their songs and play as one: Combine songs in its ⋮ menu switches between the two. Downloading one downloads everything in it, and follows its playlists as they change. Sharing one shares what's in it. Needs Navidrome.
- Other apps see folders too, as smart playlists: what's in one is named with its path there ("Decades - 90s - Alt"), and with just its own name in Seiðr.
- Every year's Wrapped! now has a look of its own: its colours, ribbons, confetti and lettering all come from the year, on the cover, its page, the story and the card you share.
- Wrapped! covers show in Android Auto and other apps too. Seiðr adds one to any Wrapped! without a picture (it needs Navidrome 0.61 or later).
- Fixed: with your server behind a proxy, plays could be lost while it restarted, including those saved from when you were offline, and so could playlist changes made just then. They're now kept and sent once it's back.
- Safer: if the connection to a device playing your music drops, Seiðr makes sure it's the same device before reconnecting, and never sends your login again to do it.
- Fixed: turning on private listening while your music played on another of your devices could leave others seeing it until the song ended. It also now works if your server was out of reach at the time.
- Safer: nobody else on your server or nearby can cut someone off from a queue they've joined.
- Whenever your phone connects to Android Auto while you're in someone else's queue, it now leaves that queue, so the car has your own. While it's connected you can't join anyone's, but anyone in yours stays in it.
- Fixed: pausing music just after sending it to another device could send it back to the first one, and music moved on to a third device could come straight back.
- Fixed: songs hidden by clean mode or a report could come back in the wrong queue, in the wrong order, or not at all.
- Fixed: after a wrong answer from the server, a wrong clock or Seiðr closing mid-sync, a playlist's downloads could wait up to a day. And one bad answer could delete all of a kid's downloads.
- Fixed: a song whose file had changed on the server could download over and over, and switching Download off and on again quickly could leave it off.
- Fixed: on a poor connection, a song could be added to a playlist twice, or a play counted twice.
- Safer: the warning about an unencrypted server on the internet now comes before your login is sent, not after.
- Fixed: a song on repeat on a Cast speaker counted as played only once.
- Fixed: undoing the delete of a smart playlist could bring it back as an ordinary one.
- Fixed: the visualiser could close if a preset you love was no longer in its pack, or keep stuttering on one too heavy for your device. Previewing a preset now shows the flashing lights warning first, if you haven't seen it.
- Fixed: leaving Seiðr with a request to join your queue still open left you without a notification for it.
- Fixed: with the same username on two servers, their settings, stars and playlist order were shared between them.
- Fixed: one wrong answer from a server could mean no Wrapped! that year, and one cover it wouldn't take could keep others from getting theirs.
- Fixed: taking a lock off with your password said it was wrong when the server couldn't be reached. Adding a kid could say their account already exists after a check that didn't get through, and an address typed as HTTPS:// didn't connect.
- Fixed: pressing pause while a song was still loading on a Cast speaker did nothing.
- Fixed: in a smart playlist's rules, 1,000 was read as 1, and an earlier version that only had another name couldn't be restored. See-through playlist pictures no longer turn black.
- Fixed: search could show an error while you were still typing, and albums and artists were missing from Downloaded, or in it before their songs were.
- Fixed: with a phone in Arabic or Persian, lyrics timing didn't reach your other devices.
- A new phone set up from your old one's backup no longer takes over its Wi-Fi only, Save mobile data and update choices. Sharing a log now says that song and playlist names are still in it.
- Safer: if your server suddenly no longer has most of what you've downloaded (say, its music drive isn't connected), Seiðr asks before deleting anything.
- Safer: what your devices show the Wi-Fi to find each other can no longer be used to guess at your password. For this, all of your devices need this version: one that hasn't been updated says Update Seiðr on it first.
- Fixed: a kid adding one song too many to a shared queue could see it vanish without a word. It now says to wait until one of theirs has played.
- In Play on, a device you haven't played on before now says New under its name. If one you've used for years says it, check it's really yours before playing there.
- Fixed: something else on your Wi-Fi could make Seiðr think a device had stopped playing your music.
- Fixed: a TV playing someone else's music disappeared from its owner's Play on list, and could stay missing from everyone's afterwards.
- Forgotten your PIN or button combination? As well as with the password, the lock can now be taken off from another device signed in as you, or as the grown-up who added you: open "Forgot your code?", then on the other device go to Settings → Sign in a device. A TV, or any device that asks who's listening, wants your password for it.
- Fixed: a device on your Wi-Fi could make Seiðr close by sending it something it couldn't read.
- Fixed: a server address with a mistake in it, like http://[, could close Seiðr.

## 1.21.0

- Settings is much shorter. What most people never change (the visualiser, playback, connection, library, reporting, account locks and beta versions, among others) now waits behind Advanced settings, a switch at the end. Everything you'd set stays as it was, and the switch follows you to your other devices.
- Ask who's listening only shows once there's more than one account on the device.
- With automatic update checks off, Settings no longer shows Check for updates or Beta versions.

## 1.20.0

- Wrapped! no longer needs a script. In December, Seiðr makes your year in music itself, from your server's record of what you played. It needs Navidrome 0.59 or later, with a record that covers your whole year. If a script of yours makes them already, nothing changes.
- Runs on older TVs and phones: Android 9 and later, where it used to need Android 14.
- No lyrics for a song? Seiðr can look for some online, at lrclib.net. It asks first: just this once, or always (also in Settings → Library).
- A home screen widget: what's playing, in its cover's colours, with play and skip. Resize it from a single row to a big card.
- Songs you've streamed lately are kept for a while, so skipping back doesn't fetch them again.
- Signing in works with password managers, and can show the password as you type it.
- Settings → Visualiser can delete the downloaded presets to free up space.
- Updates no longer download by themselves on mobile data.
- Seiðr explains why before Android asks for a permission, and asks when it's needed rather than all at once when you first open it. Say no and it won't keep asking.
- The update prompt has Seiðr's own look, and works properly with a TV remote.
- Works with LMS (3.79 or later): make an API key in its settings and enter it as your password. If a server wants one, the login screen says so.
- Fixed: on an unfolded phone held upright, the keyboard closed as soon as it opened on the login screen.
- Fixed: covers that couldn't load while you were offline now appear once you're back online.
- Fixed: if a phone's secure storage failed for a moment, signing back in could lose the other accounts on it and their downloads.
- Safer: Seiðr won't follow a server from https to plain http, shows your client certificate only to your own server, and strangers on your Wi-Fi can't fill a device's memory.

## 1.19.2

- Double tap the visualiser for the next preset. A single tap still plays or pauses, a moment later than before.
- The visualiser has a new surprise, for anyone who finds it.
- Fixed: on hi-res files, the visualiser's logo pulsed to more than just the bass.

## 1.19.1

- Covers in two soft colours now use both, rather than one muddy one: the Wicked soundtrack is pink on green, Footloose pink on blue, Purple Rain rose on blue.

## 1.19.0

- One queue across your devices. Open Seiðr on another device, and it shows what you're already playing, wherever that is, ready to control. The music stays where it is: to move it, use Play on, then This device.
- Press play somewhere else and the music stops where it was. If two devices were playing while one had no signal, the one you pressed play on last carries on.
- Pick something new while your music's on another device, and Seiðr asks where to play it.
- Paused for more than ten minutes? The next device you open has your queue, at the place you left off.
- In the car, play always means in the car, even if your music's on the TV at home.
- A device that takes up another's queue keeps its own: to go back to it, open the queue and choose Play this device's last queue, at the end.
- To give a device a queue of its own, turn off Settings → One queue on all your devices. Every device needs this version to join in.
- Tap the artwork in Now Playing to play or pause.
- On a TV, updates now show how they're going, and end with Done and Open, rather than Seiðr just disappearing.
- On a TV, a paused Now Playing now rests like a playing one: after two minutes the buttons fade and it dims, until the TV's own screensaver comes on.
- View as a kid is gone. Kids are on the Who's listening screen: choose one there to see just what they see. What you play then counts as theirs.
- Fixed: on a TV, the first items in the last part of Settings were off the screen.

## 1.18.0

- Anyone on your Wi-Fi can now play on a TV running Seiðr, even while someone's signed in on it. When they finish, the TV asks who's listening. To change it, or turn it on for a phone, go to Settings → Let anyone play here.
- Music you send to another device now plays there on its own: your phone can sleep, run out of battery or leave the house, and the music carries on and still counts as your plays. Open Seiðr again and you're back in control. To stop it, pause it, or disconnect on the device that's playing.
- You can change the queue on the device that's playing, as well as from your phone. Five minutes after the last song, it asks who's listening.
- Everyone listening together now gets the play counted, not just whoever's queue it is.
- Joining someone's queue is now for people near each other: on the same Wi-Fi, or close enough for Bluetooth. Listening now still shows what everyone's playing, wherever they are.
- If others are in your queue when you move the music to another device, they come with it. You can let people in from your phone or on the device that's playing.
- An artist's picture can be your profile picture too: choose Use as profile picture in the ⋮ menu on their page.
- Now Playing, and album and playlist pages, take their colours from the cover with the Neutral colour too.
- Every device needs this version to play on each other.
- No more comparing codes to play on someone else's device. You're only asked if the device isn't the one you used before. Signing a device in still shows a code, since that leaves your password on it.
- On a TV, Now Playing keeps the screen on while music plays. Left alone for two minutes, the buttons fade, leaving the cover, the song and how far it's got, and the two swap sides now and then so nothing burns in (lyrics wait for an instrumental). Any button brings them back. To change it, or turn it on for a phone, go to Settings → Keep the screen on.
- Fixed: someone playing on a TV that isn't signed in as them showed as not listening, so you couldn't ask to join their queue.
- Fixed: on a TV, music sent from another device just as Seiðr was opening played without showing Now Playing.
- Fixed: a TV listed itself under Play on, as something to cast to.
- Fixed: after switching account, Play on could miss devices until you reopened Seiðr.
- Kids now see everyone in Listening now, even when the song isn't approved for them: it's greyed out, its title and cover hidden unless they're approved, and they can still ask to join.
- New setting, Play in the background. Turn it off, on a TV say, and music on that device stops when you leave Seiðr, which then asks who's listening when someone comes back.
- When Now Playing rests on a TV, the song's name and progress move to the middle of the screen's height, and everything shrinks a little.
- When you're let into someone's queue, Now Playing opens.
- Fixed: pausing hid your queue from anyone looking to join over Bluetooth.
- Fixed: Listening now could show only its title, with nobody under it.
- Fixed: turning clean mode on or off with a long queue could freeze Seiðr for several seconds, or close it.
- Fixed: on a TV, sending music to another device left the remote with nothing to select in Now Playing.

## 1.17.1

- Beta versions: turn them on in Settings → About to get new versions early, before they're finished. It's per device, so your TV can stay on full releases. Turning it off never goes back a version: you keep the beta until a newer release comes out.

## 1.17.0

- Share a queue: tap the people button in Now Playing, or beside Listening now, and choose Ask to join. Once they let you in, you both control what's playing, wherever each of you is, and your own queue waits until you leave. On the same Wi-Fi it answers at once. It needs a Navidrome server, and everyone on this version.
- No signal? Phones near each other share a queue over Bluetooth instead, so it works in a car in the middle of nowhere, joining included. There's nothing to pair. Songs need to be downloaded on the phone that's playing, and Seiðr tells you if one isn't.
- Kids who join can add approved songs, up to three at a time and taking turns, and take out their own. Nothing else.
- When a kid joins, clean mode comes on by itself, so only approved songs play. It goes off again once they've left (in the car, when you park).
- In the car, anyone who joins your queue gets straight in, since you can't answer while you drive. Seiðr says out loud who joined.
- Private listening, in Now Playing's ⋮ menu or its own button in Android Auto, hides what you play and lets go of everyone in your queue, so nobody in the back can join in. While it's on, Now Playing and the queue say so. Your plays still count. It replaces Settings → Library → Share what I'm listening to.
- New built-in playlists beside Loved, made from your own plays: Anthems (your most played ever), Hot (your most played of the last 3 months) and Rediscover (old favourites you haven't played for 6 months). Download or star them like any other. They need a Navidrome server, and Hot needs a version that keeps a play log.
- Your colour, your settings, the stars on built-in playlists which Wrapped! you've watched and the playlists you've played lately now follow you to your other devices, so Home looks the same on each. To keep a colour on one device, turn on Only on this device.
- Listening now shows the song's cover and name, where it's playing from and the person's picture, and changes within a second or two. Tap to open the playlist or album, hold for details.
- Unlocking with a button combination no longer shows how many buttons it has.
- Share as picture: albums and playlists can list your five most played songs.
- Playing on a TV that uses a receiver or soundbar: your phone's volume buttons now work, and show its level if it reports one. It stops when you let go.
- A TV asking who's listening can now be played on by anyone on the Wi-Fi, without picking an account first. It goes back to asking when they disconnect.
- On a TV, going back up to the top of Home shows the first title in full again.
- Holding an arrow to scroll a long list is much smoother on slower TVs, and stops at the end instead of jumping to Settings.
- From the next update on, Seiðr runs at full speed as soon as it's updated. Until now Android could take a night to get it there, and on some TVs longer.
- Messages in Now Playing show over the artwork, so they no longer cover the buttons.
- Undo now shows for 5 seconds instead of 10.
- Visualiser: try holding on the logo page.

## 1.16.1

- Choosing Add account on a TV now always lets your phone find it under Sign in a device. In a house with lots of speakers, it could disappear until Seiðr was restarted.
- A TV's button lock can be as long or as short as you like. Press Back when you're done to set it.
- Changing the capitals in your username on the server no longer stops you editing your own playlists or adding songs to them, and the new spelling shows in Seiðr.
- Kids and the guest account now see the picture of any playlist that has one, whoever owns it.
- On a TV, Back from Now Playing returns to the Play or Shuffle button you pressed, instead of jumping to Home.
- On a TV that isn't signed in, any arrow on the remote now moves to Log in.

## 1.16.0

- Several accounts on one device. Add one from the new Who's listening? screen, and switch from the button at the top of Library, above Settings on the side bar, or in Settings. Each keeps their own queue, downloads, colour and settings.
- TVs ask who's listening when Seiðr opens, if there's more than one account. Phones carry on as the last person. Settings → Accounts changes either.
- Lock your account on a device: with a PIN, or on a TV with a run of your remote's buttons that only you know.
- Profile pictures: choose a photo in Settings, or Use as profile picture in the ⋮ menu of a song, album or playlist. On Navidrome, it follows you to your other devices.
- A guest account for visitors: Settings → Kids and guests can make one for you, no password to think up. Guests hear the music you've approved for kids and the playlists people share, and can't change anything.
- Kids you've added can now be picked on your own device too.
- Accounts on the same server share downloads, so a song two people want is kept once.
- Signing out now removes that account's downloads, except songs someone else on the device still wants.
- Typing on a physical keyboard straight after tapping a box no longer stops after the first letter.
- Opening Now Playing while typing in a search box now puts the keyboard away, and no longer leaves the text selection showing on top.
- The clock and icons in the status bar are now always light, so they can be read when the phone is in light mode.

## 1.15.3

- Covers full of faces no longer take their colours from skin tones when there's another colour to use, like pink and blue banners around a group photo.

## 1.15.2

- Covers with a vivid colour and nearly as much of a dull one, like red under dark green, now use the dull one for the background and the vivid one for buttons and highlights.
- Covers that are mostly one dull colour with a small, bright title or detail, like a red title on a sandy sky, now use the bright part for buttons and highlights.

## 1.15.1

- Covers with a subject on a coloured background, like a red heart in a blue sky, now use the background's colour for the page and the subject's for buttons and highlights, instead of the other way round or the same colour twice.
- Covers with small but vivid touches of a second colour, like orange bubbles on blue, now use it for buttons and highlights.

## 1.15.0

- Albums, playlists and Loved can be shared as a picture too: Share as picture in their ⋮ menu. A playlist without a picture of its own shows its four-cover mosaic.
- Red covers now give Now Playing and album pages a true red, not a salmon pink, wherever it's still easy to read.
- Covers made of two big colours, like pink and yellow, now use one for the background and the other for buttons and highlights, instead of the same colour twice.
- Covers with a vivid subject on a dull background, like fire on dark water, now take their buttons and highlights from the vivid part instead of a muddy average.
- Dark covers now get a background as dark as they are, instead of being lifted to a lighter shade.

## 1.14.0

- Share a song as a picture: Share in any song's ⋮ menu makes a card with its cover, title and artist, in the cover's colours, ready for a chat or a story.

## 1.13.0

- On phones that can't install certificates, such as ones supervised with Family Link, you can now import your client certificate from a .p12 file in Settings → Connection, or with one tap from your server's set-up page. Seiðr always asks before using a certificate from a link.

## 1.12.0

- Servers behind a proxy that asks for a client certificate now work. Install the certificate in Android's settings; Seiðr asks once to use it, or you can pick it under Settings → Connection.

## 1.11.1

- Reporting is now set separately for each server and login. Before, if it was on and you signed in to another server, Seiðr added its empty "Bad:" playlists there too.

## 1.11.0

- If your server makes Wrapped! playlists, a year of your top songs now comes with a short story of your year and a card to share. The README says how to make them.

## 1.10.4

- Everyone signed in can now play on the retro PC, like a Cast speaker, with no code to check. Kids get only their approved songs there.
- When a kid plays on a TV that isn't signed in, their queue now carries on where it was, instead of showing empty and starting again from the top.

## 1.10.3

- You can now star Loved, so it sits in Home's Starred row with your starred albums, artists and playlists. The star is kept on each device.

## 1.10.2

- The clean mode shield now shows for a signed-out device you play on, like a TV that isn't signed in, using your Kids Approved list.
- Switching clean mode on another device no longer shows "Playback isn't ready yet" when it worked, and the shield shows it's busy while the first switch fetches the approved songs.

## 1.10.1

- Clean mode now works while you control another Seiðr device, like your TV: the shield in the queue switches it on that device, with that device's playback following your Kids Approved list.
- Clean mode now covers Cast speakers too: while you cast, songs that aren't approved are kept out of the queue, and the speaker can't fetch them. Songs in Bad: Songs are kept out of a Cast queue as well.
- When a Cast speaker can't play several songs in a row, Seiðr now stops trying until you press play or pick something, instead of retrying the same song over and over.
- A playlist's sort now goes either way: tap the order you're on to turn it round. Most played is now Play count, and starts with the most played; the others start from the top (A–Z, oldest first).
- Loved visualiser presets come up less often when you've loved only a few: each is now 25 times as likely as any other, rather than taking one change in ten between them.

## 1.10.0

- Listening now: Home shows what everyone else on your server is playing, as a row of the playlists and albums they're playing from.
- A playlist or album that someone's playing shows who, at the top. Tap it to see the song, their device, and the speaker or headphones it's playing through.
- Kids' accounts always share, so you can see what they're playing.
- To keep what you play to yourself, switch off Settings → Library → Share what I'm listening to.

## 1.9.7

- Home no longer jumps or flickers while songs are being added to a playlist.

## 1.9.6

- Song lists and the queue show each song's length, after the artist.

## 1.9.5

- Adding a song to a playlist now says so with Undo, as removing one does, and you see it over Now Playing and the queue too.
- Adding a song to a playlist that already has it asks first.

## 1.9.4

- Fixed: a kid's login could be sent to a signed-out device running a Seiðr too old to keep to kids' rules. Now it asks for that device to be updated first. Until every device is updated, allowing a sign-in from an older phone gives you 20 seconds rather than 90.

## 1.9.3

- New in Settings → Visualiser: Favour quality. When a preset is too much for your device, it drops to 30 fps first and keeps its full sharpness and detail, instead of the other way round. Off by default.
- Clean mode's shield now really shows in Android Auto's player. While the car is connected it's on your phone's notification too.

## 1.9.2

- The Bad: playlists that problem reports go to are now hidden from your library even with reporting off. Settings → Reporting → Hide the report playlists brings them back.
- The kids' playlists can be shown too: Settings → Kids → Hide the kids' playlists.

## 1.9.1

- A song that's being downloaded again (after its tags changed on the server) keeps playing from the copy already on your phone until the new one arrives, instead of streaming.
- When a song that isn't downloaded can't get through on a weak connection, Seiðr gives it 10 seconds and then carries on with your next downloaded song, instead of waiting indefinitely.

## 1.9.0

- Clean mode, for when there are passengers in the car: the shield in the queue (or in Android Auto) plays only the songs approved for your kids and skips the rest until you turn it off. While it's on, the queue and Now Playing say so.
- Tap an album's or playlist's art to see it full screen on its own colours. Swipe back to fade it away.
- Playlists list their songs by artist until you pick an order for one. Settings → Library → Playlist order changes that default.
- A playlist's own picture now shows on the visualiser of a device you're playing on, even one that isn't signed in.

## 1.8.1

- Play on's device list scrolls, so every device is reachable on small screens like a Fold's cover screen.

## 1.8.0

- Play on Google Cast speakers, speaker groups and TVs: they're in Play on, beside your other devices. Your phone sends the music to the speaker itself, so downloaded songs play even without the server, and the speaker never needs your login. Keep your phone on the same Wi-Fi while it plays.
- On Android TV, Seiðr stays ready in the background, so the TV is always in Play on, even when Seiðr isn't open there.

## 1.7.1

- Star albums, artists and playlists to keep them close: they gather in a Starred row on Home, newest first. The star sits at the top of each page. Starring playlists needs Navidrome.
- A playlist with a picture of its own takes its colours from it, the way an album takes them from its cover.
- Albums and playlists fade into their colours more gently.
- The visualiser has a page showing the picture of the playlist you're playing, when it has one of its own. Swipe up from the track page to see it.
- The filter rows in Library and Search fade at the edge when there are more filters to scroll to, so Shared playlists are easier to find.
- In Library, Shared now shows only other people's playlists, and turning it off shows only yours.

## 1.7.0

- Smart playlists: make them and edit their rules here, no other app needed (Navidrome). Create playlist has a Smart playlist option, and a smart playlist's ⋮ menu has Edit rules, plus Rename, Earlier versions and Delete. Rules sit in groups that match all or any of them, on title, artist, year, date added, plays, loved, other playlists and more, with a sort and a limit. Saving says how many songs now match, with Undo.
- Seiðr keeps any rule it can't edit exactly as it is, and saves only if nobody has changed the rules meanwhile. Earlier versions keeps each version of a smart playlist's rules for 90 days, and Restore puts one back. A deleted smart playlist comes back with its rules too.

## 1.6.14

- Downloaded songs keep their album art and lyrics when your server is out of reach, including while it's updating or restarting. Albums and playlists you've downloaded from keep their pictures too. Lyrics for songs you've already downloaded are fetched in the background on your next sync.
- Give a playlist a picture of its own: Change picture in the playlist's ⋮ menu (Navidrome 0.61 or later). Pinch and drag to frame it, or choose Fill or Fit; around a picture that doesn't fill the square, Seiðr adds a background in its colours. Kids see the pictures on their own playlists and their grown-up's.
- Fixed missing cover art in Android Auto and on the lock screen for songs that use their album's art.

## 1.6.13

- Seiðr is much smaller to download and update (about 14 MB, down from 49). The visualiser's presets now come straight from the projectM project's collection, once: by themselves on Wi-Fi, or when you first open the visualiser.
- Sleep timer, in Now Playing's ⋮ menu: stop the music after 15 to 90 minutes, with a slow fade, or at the end of the song.
- Save mobile data (Settings, off unless you turn it on): on mobile data, songs that aren't downloaded stream as MP3, at a bitrate that suits the connection. Downloads and Wi-Fi stay the original files. Seiðr checks your server can convert music first (Navidrome needs ffmpeg).
- Even out volume (Settings): uses your music's ReplayGain tags, with album levels when an album plays in order and song levels otherwise. Songs without tags are turned down to match. It's on by itself once most of your library is tagged (Settings shows how much is), unless you choose.
- Settings → About → Share a log: Seiðr's recent log for a bug report, with logins, server addresses and device names taken out. It shows you the whole thing before you share it.
- Home's rows have shorter names: Playlists, Shared, New, Albums and Artists.
- Albums no longer have a heart of their own, and Home's Saved albums row is gone. To keep an album, download it or add it to a playlist; Loved songs are unchanged.
- Swiping back from an album, the navigation bar's colours now follow the page as it slides away.
- On the Fold's inner screen and other wide screens, swiping back from an album, artist or playlist now slides the page away with your finger.
- If a device can't be reached when you pick it to play on, the device list now stays open and says why, so you can try again.
- Swiping back from Search or Library to Home now slides the page away too, and so does going back from Log in.
- On a device someone else is playing on, a back swipe pulls the queue down with your finger.

## 1.6.12

- Album pages take their colours from the cover, as Now Playing does: the background, buttons and highlights all match. Playlists and artists now keep your theme colour.

## 1.6.11

- Red is now a true red rather than coral, and it's the colour Seiðr uses when your phone doesn't offer one.
- Each login keeps its own colour, so a shared device (a TV, say) no longer keeps the last person's. Signed out, Seiðr is always red.
- Sorting playlists by Recent now lists the ones you've never played A–Z, after the ones you have. A playlist you make still goes to the top.

## 1.6.10

- Playlist changes made anywhere (another device, Navidrome's web page, or while Seiðr was in the background) now show straight away: the open playlist, song counts on Home and Library, and Android Auto all follow.
- Playlists created or deleted elsewhere appear or disappear within a minute while Seiðr is open.
- Albums, artists and Loved refresh by themselves after the server rescans its music.

## 1.6.9

- Kids see newly approved music within a minute while Seiðr is open, without restarting it.

## 1.6.8

- Home and Library update by themselves when music is added to or removed from the server, even if it happened while Seiðr was closed.
- Home's Most played shelves follow what you play, and Saved albums follows what you save.
- Something new at the front of a Home shelf now shows, instead of arriving just out of view.

## 1.6.7

- Home's shelves show 15 each and end in an arrow that opens the whole list in Library, in the same order.
- Home has a Most played artists shelf.
- Home's playlists are always most recent first.
- Albums can be sorted by Recently saved.

## 1.6.6

- Changing Library's order starts the list from the top.

## 1.6.5

- Now Playing follows your finger as you swipe it down, and springs back if
  you change your mind.
- Covers slide and colours change faster when the track changes.
- Sort a playlist's songs by title, artist, album, year or most played. Each
  playlist remembers its own; the playlist itself keeps its order.
- Library can sort albums and artists by most played, and remembers each
  tab's order. Ties go by artist, then album, then track.
- Home and Library share one order for playlists, now with Recent there too.
- The visualiser's track page on a TV no longer shows a faint box around the
  cover.
- A playlist's ⋮ menu is in a tidier order, with Delete last.
- Undo, straight after removing a song from a playlist (it goes back in its
  place) or deleting a playlist.
- Earlier versions, in a playlist's ⋮ menu: what it was before each change,
  from any app, for 90 days. Save one as a copy to get it back.
- Recently deleted playlists, in Settings → Library: save a copy of one
  deleted in the last 90 days, from any app.

## 1.6.4

- Shared playlists: share one of yours with everyone on the server from its
  ⋮ menu, and save a copy of someone else's to make it your own. Other
  people's playlists have their own shelf on Home, and Library shows them
  with the Shared filter.
- Visualiser: the preset page can go back to the last preset or on to the
  next. Skipping tracks and play/pause work with a page up, covers slide on
  a skip like Now Playing's (on the track page, drag the cover to skip), and
  the page dots fade away. The transport page is gone: swipes do its job.
- Download has moved into the ⋮ menu on playlists and albums.
- Downloads show one steady progress bar for the whole batch, instead of
  flashing and sitting near empty for each song.
- Skipping tracks is much smoother in Now Playing, especially on TVs.

## 1.6.3

- Android backups and phone-to-phone transfers now bring your settings,
  queue and recently played with them. Your password never goes: on the new phone,
  Seiðr asks for it with your server and username already filled in.
  Downloads start again from the Download switches.
- Adding a kid now says plainly that only Seiðr filters what they see, so
  their login itself shouldn't be given to them.
- If a phone's secure key store isn't working, Settings now says that your
  login is saved without encryption, rather than doing so silently.

## 1.6.2

- Lists sort the way your language expects: accented names sit with their
  letter, and Chinese, Japanese and Korean names follow the language's own
  order instead of character codes.

## 1.6.1

- A signed-out device now says plainly that it's ready to play, and how to
  play on it from another device. Log in is still there, just quieter.
- 19 more languages: Catalan, Chinese (Simplified and Traditional), Czech,
  Danish, Finnish, Greek, Hungarian, Japanese, Korean, Norwegian, Polish,
  Portuguese (Portugal), Romanian, Russian, Spanish (Latin America),
  Swedish, Turkish and Ukrainian. Choose one under Android's per-app
  language setting. They're machine-written: corrections are welcome.
- Clearer wording in a few places.

## 1.6.0

- **Update all your devices.** Playing on another device of yours now uses a
  stronger key, so devices on this version and on 1.5.0 won't find each
  other until both are updated. Signing in a device still works across
  versions.
- A signed-out device now asks before anyone signs it in: it shows who is
  asking, as whom and on which server, and nothing happens until you allow it.
- Your password and your kids' logins are encrypted on the device, and
  nothing is copied when you move to a new phone.
- A download the server couldn't provide is no longer saved as a broken
  track; it fails with the server's reason and tries again later.
- Free space for downloads counts space Android can clear for you.
- Kids' logins: cover art shown in the car follows the kids' lists too.
- What's new: this list, in Settings → About and on the update prompt.
- Seiðr speaks German, French, Spanish, Dutch, Brazilian Portuguese and
  Italian, following your phone's language (or Seiðr's own, in Android's
  app language settings).

## 1.5.0

- Admins can browse as one of their kids (Settings → Kids, the eye button):
  read-only, while your own login keeps playing and syncing.
- A kid's device no longer re-downloads the kids' lists on every sync, only
  when they change.
- "How kids' accounts work" explains it all in one place.

## 1.4.2

- Other people's private playlists are hidden, even for admins; Settings →
  Library can show them.
- Signing in with a login that owns Bad: playlists turns Reporting on.

## 1.4.1

- Home's Playlists shelf shows every playlist, newest activity first, so a
  new one no longer falls off the end.
- New playlists are private.

## 1.4.0

- Loved: the songs you've loved as a playlist of their own, with Play,
  Shuffle and Download. It heads your playlists and the car's Playlists tab.

## 1.3.0

- Kids' accounts: add your kids' logins in Settings → Kids and sign their
  devices in. They see and play only what your "Seidr: Kids" playlists
  allow.

## 1.2.0

- The visualiser has pages: swipe up or down for the preset, controls,
  track, lyrics, queue or logo.
- A one-time warning about flashing lights.

## 1.1.0

- Play on a signed-out device, or sign it in, from any device signed in to
  your server. Both screens show a code to check first.
- Visualiser favourites and hidden presets are kept per person.
- QR pairing is gone.

## 1.0.4

- Login fits wide screens (TVs, the Quest, landscape phones).
- The Quest's camera preview shows inside its panel.

## 1.0.3

- The sign-in banner uses Seiðr's own colours.
- On a Quest, the camera prompt waits until you've read the note about it.

## 1.0.2

- A banner on the login screen.
- Home's Playlists shelf no longer loads out of view.
- On a Quest, scanning asks for the headset cameras too.

## 1.0.1

- The visualiser's readout moved to the top left, clear of the track.

## 1.0.0

- First release as Seiðr.
