# Keeping the pictures true

**To see whether a change affects a picture, read `docs/pictures.tsv`**, which says
in words what each one has on screen. Refilm only those it shows up in, and correct
their lines. Replaying everything is slow, and not part of a push or a release.

`scripts/showcase.sh` plays the README's stills and the website's clips on the
phone emulator, and says which no longer match what's published. (Not the
visualiser's, which never look the same twice, nor the foldable's stills: it
lists those for you to look at.) No device,
account or real server is involved.

```sh
scripts/showcase.sh --update queue       # refilm this one into docs/
scripts/showcase.sh lyrics queue         # only check these
scripts/showcase.sh                      # check them all, if you're really not sure
```

It exits with 0 if everything's the same, 1 if something changed, and 2 if a film
couldn't be played or doesn't loop: every clip's last frame has to run into its
first, and one that jumps is never published. For anything changed, `build/showcase/NAME-changed.png` has
the old and new side by side at the first moment they plainly differ. **Look at what
`--update` made before committing it**: the script knows a picture is different,
not that it's good.

What's featured where is `docs/showcase.tsv`.

## What it needs

- `android-emu` with a `phone` profile, `podman` with the Navidrome image,
  `ffmpeg`, and Python with Pillow.
- The music: `~/.local/share/seidr-clips/music.tar.xz` (or `SEIDR_SHOWCASE_MUSIC`),
  silent files with real covers and names. It isn't in the repo.

It won't touch an emulator that's already running unless given `--shared`.

## How it works

- `-Pseidr.demo` builds a separate app (`eu.bradshaw.seidr.demo`) with
  `app/src/demo` in it, in `build/showcase`. `DemoDriver` plays a film inside the
  app: it finds things by their label, sends real touches, and can slow the
  app's clock. `Demo.kt` holds the few stand-ins the app itself has to know about
  (the song's position, Play on's devices, the server's address, the presets, the shuffle).
  Nothing sets them in any other build.
- `library.py` fills a Navidrome of its own with the same playlists every time. It's kept for
  a day in `build/showcase/server`.
- `run.py` puts both back to how they began, plays the film and compares. A check
  runs in real time. What gets published is filmed four times slower and sped
  back up, so it's a true 60 fps.

## Films

One file each in `films/`, named after the picture. Times are in seconds.

| Line | What it does |
| --- | --- |
| `still` | A picture of how the screen ends up, rather than a film |
| `steady` | Shows nothing an earlier film could have changed, so it needn't start from scratch |
| `within S` | Moments may come S seconds early or late in a check (0.5 if left out). For downloads, which don't slow down with the film |
| `restless` | Has bits drifting about (confetti), so a few squares out of place don't count |
| `manual` | Never the same twice, so only filmed when named |
| `small` | Filmed at the size it's shown, in real time |
| `loop START FADE A:B` | Keep frames A to B, fade the end into the start, and begin at frame START |
| `before tap TARGET`, `before drag …`, `before wait TARGET`, `before sleep S` | Getting to where it starts |
| `hold S`, `run S` | Show the song at S seconds, still or playing on from there |
| `presets S "PATH"…` | The visualiser's presets, for S seconds each |
| `at T tap TARGET` | |
| `at T drag TARGET DX% DY% S [HELD]` | Drag by that much of the screen, over S seconds, after holding for HELD |
| `at T run S` | |
| `at T see "PATTERN"` | Fail unless something on screen reads like this (a regular expression): for what a clip is there to show |
| `end T` | How long the film is |

A TARGET is a label or description on screen (`"Play on another device"`),
`More#2` for the second from the top, `Daniel@94%` for that far across the screen
level with it, or `50%,80%` of the screen. If nothing matches, or two things do,
the film fails and lists what was on screen. YEAR is Wrapped!'s
year, which moves on each February.
