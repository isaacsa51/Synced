<p align="center">
  <img src="art/synced_icon.svg" width="128" alt="Synced icon"/>
</p>

<h1 align="center">Synced</h1>

<p align="center">Synced lyrics for whatever is playing, shown on the Essentials island.</p>

> [!IMPORTANT]
> **Synced works ONLY with the island SDK of [sameerasw/Island](https://github.com/sameerasw/Island) or [sameerasw/essentials](https://github.com/sameerasw/essentials).**
> It is a provider for the Island host app, not a standalone lyrics app. It has no screen of its own,
> and without Island or Essentials installed it does nothing.

## What it does

When you play a song in any music app, Synced:

1. Reads the song's title, artist, album and length from the active media session.
2. Looks up time-synced lyrics on [lrclib.net](https://lrclib.net), falling back to [lrc.red](https://lrc.red) when LRCLIB has no results.
3. Sends a lyrics card to the Essentials island, where it sits **under the island's media player** and
   follows the song line by line.

<p align="center">
  <img src="docs/images/lyrics.gif" width="420" alt="Synced lyrics card under the Essentials island media player"/>
</p>


### Settings

These appear under Synced in the Essentials island settings:

| Setting | Default | What it does |
|---|---|---|
| Beat pulse | On | Pulses the island's backdrop to the song's beat. The beat is estimated from the lyric timings, so it can drift on some songs. |
| Lyric line animation | On | Slides and fades lines as they change. With accent glow on, it also sweeps the glow across each line. |
| Show previous line | Off | Shows three lines (previous, current, next) instead of two. |
| Accent glow on current line | Off | Glows the current line in a colour taken from the album art. The sweep follows whole lines, not individual words. |
| Moving lights | On | Off keeps your island style with just a glow in the accent colour. With beat pulse on, the glow still pulses. |

**Currently updating the Island-SDK to enable more settings from Essentials side to better explain and get more settings without affecting Essentials directly.**

## How it works

```mermaid
flowchart TD
    A[Song starts playing] --> B[Synced reads title and artist<br/>from the media session]
    B --> C{Same song as before?}
    C -- Yes --> D[Nothing new to do]
    C -- No --> E[Look up synced lyrics<br/>cache -> lrclib.net -> lrc.red]
    E --> F[Estimate the beat<br/>from the lyric timings]
    E --> G[Pick a colour<br/>from the album art]
    F --> H[Send the card to the island]
    G --> H
    H --> I[Card follows the song<br/>line by line]
    H --> J[Backdrop pulses to the beat,<br/>re-anchored on every verse]
```

### Lyrics

- **One lookup per song.** Lyrics are fetched when the title or artist changes, not while the song plays.
  Following the song is done locally from the playback position.
- **Cheapest source first.** Synced asks lrclib's own database first (`/get-cached`, then `/search`) and
  only falls back to `/get`, which may query outside sources and is slower. If LRCLIB returns no synced
  lyrics, Synced falls back to [lrc.red](https://lrc.red).
- **Cache.** The last 20 songs are kept in memory, including songs with no lyrics, so going back to a
  song doesn't hit the network. The cache is cleared when the app's process ends.
- **Retries.** A failed lookup (offline, timeout, server error) isn't cached. Synced retries it after
  5, 10 and 20 seconds, and again on the next metadata update for that song.
- **Skipping songs.** A lookup for a song you skipped is dropped between requests, so it doesn't hold up
  the song that's playing now.
- **Which player.** Synced watches every active media session and follows the one that's playing. A
  paused player stays followed until another one starts.

## Beat pulse (beta)

The beat is **estimated from the lyric timings alone**. Synced doesn't listen to the audio. Expect it to be
right on many songs and off on others.

### How it's estimated

1. **Bar grid.** Lyric lines tend to start at the same point of a bar, so Synced searches for the bar
   length (1.3–4 s) that lines the most line starts up, preferring bars near 2 s.
2. **Meter.** Lines that don't fall on the downbeat vote between 4/4 and 3/4. 4/4 wins unless 3/4 fits
   clearly better.
3. **Fine fit.** Tempo and phase are refined together on the lines that sit near a beat; lines far off
   the grid are left out.
4. **Give up when unsure.** If the lines don't agree on a grid better than chance (fewer than 16 lines,
   or a weak fit), no beat is sent and the island keeps its own free-running lights.
5. **Verses.** The lyrics are split into verses: up to 8 lines, with a new verse after a gap of more than
   8 beats. Each verse keeps the song's tempo but gets its own phase, fitted to its lines. Verses with
   fewer than 3 lines keep the song-wide phase.

All of this runs **once per song**, when the lyrics arrive. During playback Synced only switches to the
phase of the verse being sung. There's no pulse before the first lyric line. After the last line, the
last verse's beat keeps running until the song changes.

### Why it can be wrong

- **It never hears the music.** Every estimate comes from when lines start, which says nothing about
  drums, tempo changes or instrumental sections.
- **Hand-made timings.** LRC files are synced by hand and are often 100–200 ms off. That's noise the size
  of a beat, which the bar-level fit tolerates but can't remove.
- **Sections that enter at different points of the bar.** Some songs have verses that come in on a pickup
  and choruses that land after the downbeat. A single grid can't fit both, and the fit may "bend" the
  tempo to cover the shift. Example: Rihanna's *Don't Stop The Music* is about 123 BPM, but its lyrics
  fit best at 119 BPM. A 3% error like that drifts a full beat every ~15 s. The per-verse phase limits
  the drift to one verse, but the tempo stays wrong.
- **One tempo per song.** Tempo changes, ritardandos, half-time bridges and live recordings aren't
  modelled.
- **Half or double tempo.** The estimate can land at half or twice the real tempo. The pulse then still
  lands on beats, just every other one or twice per beat.
- **Lines that aren't lyrics.** Credits or blank lines at `00:00` count as lines, so the pulse may start
  at the very beginning instead of when the singing starts.
- **The pulse is drawn by Essentials.** Synced only sends a beat length and an offset. How the island
  animates them, what happens on pause and how it handles a phase change between verses are up to
  Essentials.

If the pulse feels off on a song, turn **Beat pulse** off. The island then keeps its own lights.

## Troubleshooting

- **Lyrics stop advancing until you tap the card.** Most likely Android is freezing Synced: some phones
  freeze apps they consider to be in the background, and Synced only runs while Essentials is bound to
  it. While frozen, the card shows the last line it drew; a tap wakes Synced up and it catches up. Try
  setting Synced (and Essentials) to **Unrestricted** battery usage in Android's app settings.
- **No lyrics for a song.** Neither lrclib nor lrc.red may have synced lyrics for it, or the title/artist your player
  reports doesn't match. Lyrics only show when the song is found with timings.
- **Lyrics show up late.** The first lookup for a song depends on lrclib's response time. Songs played
  recently come from the cache instantly.

## Setup

1. Install [Island](https://github.com/sameerasw/Island) or [Essentials](https://github.com/sameerasw/essentials) and turn on the island.
2. Install Synced and open it once. It asks for notification access, which Android requires for reading
   what's playing. Synced has no other screen.
3. Play a song and expand the island's media player.

If access is missing, the card under the media player reads "Please tap to enable the permissions needed to render lyrics". Tap it to grant access.

## Requirements

- Android 11 (API 30) or newer
- [Island](https://github.com/sameerasw/Island) or [Essentials](https://github.com/sameerasw/essentials) with island support
- An internet connection, to fetch lyrics from lrclib.net and lrc.red

## Building

```
./gradlew :app:assembleDebug
```

The island SDK modules (`island-sdk`, `island-sdk-compose`) are vendored from Essentials.

## Credits

- Lyrics: [lrclib.net](https://lrclib.net) and [lrc.red](https://lrc.red)
- Island SDK: [sameerasw/Island](https://github.com/sameerasw/Island) / [sameerasw/essentials](https://github.com/sameerasw/essentials)
- Font: Google Sans Flex, under the SIL Open Font License (`app/src/main/assets/licenses/google_sans_flex_OFL.txt`)
