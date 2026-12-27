# IPTV Me server

Settings for the IPTV Me TV app, and the web page that edits them. It reads the
channel lists from IPTV Manager and an optional HDHomeRun. The only thing it
changes there is the library, when you add or remove a title from the TV. Video goes
straight from those to the TV, so playback continues if this container is down.

- Web page: `http://HOST:5110/`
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

## Run

```bash
cp sample.env .env
docker compose up -d --build
```

1. Open the page.
2. Under **Sources**, enter IPTV Manager's address.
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
fails, the running copy stays up. To never ask GitHub, set `UPDATE_CHECK=off` in `.env` and run
`docker compose up -d`.

### Streaming rows

Optional. They need a free API key from [themoviedb.org](https://www.themoviedb.org/settings/api).
Put it in `.env` as `TMDB_KEY` and run `docker compose up -d` again. The rows are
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
