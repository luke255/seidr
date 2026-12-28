# Wrapped! playlists

Seiðr plays a year's listening as a short story (minutes, months, genres, top
artists, album and songs), with a card to share at the end. Each year is a
playlist on your server, with the numbers in its comment. Seiðr can make it, or a
script or tool of yours can.

## When Seiðr makes it

Between 2 December and 31 January, Seiðr makes one for each person signed in,
the next time it syncs on an unmetered network, if:

- **the server is Navidrome 0.59 or later**, which records when each song was
  played (earlier versions only count plays);
- **that record covers their year.** It has to go back before 1 January, or hold
  every play they've ever had, for someone who joined during the year. A server
  updated to 0.59 part-way through the year has to wait for the next one;
- **they've played enough**: at least 25 plays, of at least five songs;
- **there isn't one already.**

It covers 1 January to 30 November, is private, and doesn't change once made.
Minutes are the full length of every song that counted as played. If you delete
it, the devices that have seen it don't make another. The guest account doesn't
get one.

## Making your own

Yours always wins: Seiðr doesn't make one where there's already a playlist with
the name, never edits one it didn't make, and if yours comes later it deletes its
own.

For each person and year, make a playlist:

- **Named** `Seidr: Wrapped! 2026 (alice)`, with the year and their username.
- **Owned by them.** Seiðr ignores it if the owner isn't the user in the name,
  and shows it to nobody else. It can stay private.
- **Holding their top songs, best first.** Any number: 100 is a good one.
- **With the stats as its comment**, as JSON and nothing else:

```json
{
  "wrapped": 1,
  "from": "2026-01-01", "to": "2026-11-30",
  "final": true,
  "minutes": 21600,
  "genres": 48,
  "topSongs": [{"id": "…", "title": "…", "artist": "…", "plays": 41}],
  "topArtists": [{"id": "…", "name": "…", "plays": 97}],
  "topAlbums": [{"id": "…", "name": "…", "artist": "…", "plays": 60}],
  "topGenres": [{"name": "Rock", "plays": 210}],
  "months": [1810, 1650, 2040, 1720, 1900, 2210, 2350, 2080, 1760, 1930, 2150, 0],
  "topDay": {"date": "2026-07-18", "minutes": 312}
}
```

| Field | What it is |
| --- | --- |
| `wrapped` | The format's version: always `1`. Required. |
| `from`, `to` | The first and last day counted, both in that year. |
| `final` | `false` while the numbers may still change: the story then waits to be asked for. Left out, they're final. |
| `minutes` | Minutes listened. |
| `genres` | How many different genres they played. |
| `topSongs`, `topArtists`, `topAlbums`, `topGenres` | Best first; the first five show. `id` is the server's, for covers, and a kid's account shows only songs, artists and albums with one. Without `topSongs`, the playlist's first five are used. |
| `months` | Minutes in each month: always twelve, January first. |
| `topDay` | The day they listened most. |
| `by` | `"seidr"` on the ones Seiðr makes. Leave it out of yours. |

Only `wrapped` and something to show are required. A field that's missing or
doesn't make sense just leaves its page out, and other fields are ignored. If
the comment can't be read at all, the playlist is treated like any other.

## What Seiðr does with them

Home shows a card for a new one, and the story plays when it's first opened
on each device, or any time from its page. It's in Home's Featured section until
31 January, and every year's is in a folder called Wrapped with your other
playlists, which is only in Seiðr, not on the server. They can't be edited in Seiðr, though Save a copy makes one that's yours to change. It draws its
own moving cover for them, different every year. If a playlist has no picture,
Seiðr gives it a still of that cover for other apps (Navidrome 0.61 or later);
one you give it stays, but only shows in other apps. To
correct one, update the same playlist rather than making it again, so
downloads of it carry on.
