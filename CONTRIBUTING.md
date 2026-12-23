# Contributing

Thank you for looking. Seiðr is one person's project, and it's opinionated:
"[What it is, and isn't](README.md#what-it-is-and-isnt)" says what fits and
what isn't planned.

- **Bugs and ideas:** open an [issue](https://github.com/luke255/seidr/issues/new/choose).
  Settings → About → Share a log makes a log with your details taken out (turn on
  Advanced settings, at the end, to see it).
- **Security problems:** privately, please. See [SECURITY.md](SECURITY.md).
- **Code:** small fixes can go straight to a pull request. For anything bigger,
  open an issue first, so you don't spend time on something that won't go in.

## Written by Claude

Seiðr's code is written by Claude (Anthropic's AI model), and directed and
tested by me. A pull request may be reviewed, changed or redone the same way.
Contributions written by hand or with an AI are equally welcome; either way,
say what you tested and on what.

`CLAUDE.md` is the best description there is of how the app works. Read its
"Principles" and "Rules that must hold" before changing sync or playback: they
are what stops people losing their downloads.

## Building

- JDK 17 or later
- Android SDK platform 37, NDK 30.0.16248370 and CMake 4.1.2
- Everything else (Gradle, Android Gradle Plugin 9.4.1, Kotlin 2.4.21) is
  fetched by the build at the version it names

```sh
./gradlew :app:assembleDebug    # installs beside a release, as "Seiðr (debug)"
```

An x86 emulator older than Android 11 can't run the usual build: add
`-Pseidr.abi=x86`. You don't need a signing key.

## Before you open a pull request

```sh
./gradlew :app:testDebugUnitTest :app:lintDebug
```

Both have to pass, and so does CI, which also builds the release version.
`git config core.hooksPath scripts/hooks` runs them before every push. The tests
don't need a server: `LiveServerTest` skips itself unless you set one up.

- Rules that can be tested without Android live in small classes of their own,
  with unit tests. New ones should too.
- A change people will notice gets a line at the top of `CHANGELOG.md`, written
  for them. If it changes a feature that `docs/showcase.tsv` lists, update its row,
  and if `docs/pictures.tsv` says a picture shows it, refilm that picture or say so in
  the pull request.
- **Ask before adding a library.** Seiðr keeps to a short list, and has no Google
  Play services.

## Text and translations

All text is in `app/src/main/res/values/strings*.xml`, in British English, and
in the same files under `values-<language>/` for 25 translations. Lint fails if
one is missing.

- **Adding or changing text?** Do the English, and any language you speak well.
  Don't machine-translate the rest: say in the pull request that they're
  missing. Lint will fail until I've filled them in, and that's fine.
- **Correcting a translation?** Very welcome. They're machine-translated, so a
  native speaker will find things. Just edit the file, or open an issue.
- **A new language?** Open an issue first: every later change has to be
  translated into it too.

## Licence

Seiðr is under the licence in [LICENSE](LICENSE), and so is what you contribute.
