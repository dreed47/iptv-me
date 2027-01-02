# IPTV Me server

Settings for the IPTV Me TV app, and the web page that edits them. It reads the
channel lists from IPTV Manager and an optional HDHomeRun. The only thing it
changes there is the library, when you add or remove a title from the TV. Video goes
straight from those to the TV, so playback on the TV continues if this container is down.
Only video for the Watch page goes through this server.

- Launcher, for a phone: `http://HOST:5110/`. It leads to the other pages
- Settings page: `http://HOST:5110/settings`
- Watch page, for an iPad: `http://HOST:5110/watch`. See [Watch page](#watch-page)
- TV app reads: `GET /api/config`
- TV app reports viewing: `POST /api/sessions`
- TV app lists games: `GET /api/games/SPORT` (`nfl`, `ncaaf`,
  `nba`, `nhl` or `mlb`; schedule from ESPN, matched by team
  names to channels in IPTV Manager, and by network to antenna channels.
  For the NFL and MLB, the listings tell which Fox or CBS station has the game.
  `idle` is your teams with no game today)
- TV app lists shows: `GET /api/guide` (the next 24 hours, from IPTV Manager's
  `/epg.xml` and HDHomeRun's online guide)
- TV app lists streaming rows: `GET /api/streaming` (popular and new on Netflix,
  Prime Video, Apple TV, Disney+, Hulu, HBO Max, Paramount+, Peacock, PBS and Hallmark+, as far as your provider has
  the titles)
- TV app adds a title to the library, or removes it: `PUT` or `DELETE` on
  `/api/movies/ID/picked` or `/api/series/ID/picked`, passed on to IPTV Manager
- TV app changes a profile's watchlist: `PUT` or `DELETE` on
  `/api/movies/ID/watchlist` or `/api/series/ID/watchlist`, stored here
- App and page put a profile's favorites in order: `PUT /api/favorites?person=ID` with
  `{"channels":["ant:2.1","5"]}`. `GET` lists them. Kids profiles have no order.
- Page changes a profile's picture: `PUT /api/people/ID/character` with
  `{"character":"owl"}`, or `PUT /api/people/ID/photo` with a JPEG of up to
  500 KB. `GET /api/characters` lists the characters

- Page shows updates: `GET /api/update` (this version, the newest one on GitHub, and what
  changed). `GET /health` also has the version
- Page and app ask GitHub right away: `POST /api/update/check` with the header `X-IPTV-Me: 1`.
  The answer also has `answered`, which is false if GitHub didn't reply
- Page shows the subscriptions that the provider refuses: `GET /api/problems`, from IPTV Manager 0.11 or newer

## Run

```bash
cp sample.env .env
docker compose up -d --build
```

1. Open the page.
2. Under **Sources**, select **Find it for me**, or enter IPTV Manager's address.
3. Optional: under **Sources**, enter your HDHomeRun's address for antenna
   channels.
4. Under **Antenna channels**, set the network for each local NBC, ABC, CBS and
   Fox station. Games then offers the antenna first.

### Update

The page says when GitHub has a newer version. It never updates by itself. When nobody is
watching, run:

```bash
./update.sh
```

It gets the newest version, builds it, and restarts the server. Your settings stay. If the build
fails, the running copy stays up. With **Get beta versions** on, run `./update.sh --beta` to get a
beta. To never ask GitHub, set `UPDATE_CHECK=off` in `.env` and run
`docker compose up -d`.

The one-command install has an **Update now** button on the main page. The container can't update itself: the
button only makes the empty file `ask/now` in the folder that `UPDATE_BUTTON` names. A helper on the computer
sees it, runs the installer, and reports in `said/state`, which the container can't change. Without a helper
there is no button. See `one-install/install.sh` in IPTV Manager.

### Watch page

`/watch` plays movies, series, and live channels in a browser. A browser can't play what most providers send, so
`ffmpeg` repackages it into short pieces (HLS) while you watch. Movies, series, and IPTV
channels keep their picture, so they need little processor time. An antenna channel's picture is converted, because
browsers can't show it. That takes one to one and a half processor cores while somebody watches it. The pieces are in the container's temporary folder, and are deleted while you watch and when
you stop.

- `ffmpeg` makes the image about 600 MB. The first build takes a few minutes longer.
- The container may use 512 MB of memory and all processor cores. To change that, set `MEMORY_LIMIT` and `CPU_LIMIT` in `.env`.
  With `CPU_LIMIT=1`, antenna channels can stop often.
- An antenna channel uses one of the HDHomeRun's tuners, and none of your provider's streams.
- IPTV Manager sees one more screen, with this server's address. That is why one device can watch at a time.
- The stream stops 40 seconds after a browser stops asking for video.
- It is tested with Safari on an iPad. Other browsers may not play live channels, or video in HEVC.

### Streaming rows

Optional. They need a free API key from [themoviedb.org](https://www.themoviedb.org/settings/api).
Open the settings page, choose **Playback**, and paste the key under **Streaming rows**. The page
tests the key before it saves it. You can also put the key in `.env` as `TMDB_KEY` and run
`docker compose up -d` again. A key in `.env` wins, and the page can't change it. The rows are
made once a day, and after a refresh in IPTV Manager. They hold what
streams in the United States, in the language set under **Playback**. For English,
that is titles made in English.

This product uses the TMDB API but is not endorsed or certified by TMDB.
Streaming data from JustWatch.

Provider addresses and logins stay in IPTV Manager; this server never stores
them. Copy-protected (DRM) antenna channels can't play, so the list leaves them out.

Settings are in `data/iptv-me.db`. The page has no sign-in, so keep it on the
home network. Don't open it to the internet.

## Test

```bash
uv run --with fastapi --with httpx --with tzdata python -m unittest discover -s tests
```

The tests that make real video need `ffmpeg`, and are skipped without it.
