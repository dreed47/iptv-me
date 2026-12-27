# IPTV Me server

Settings for the IPTV Me TV app, and the web page that edits them. It reads the
channel lists from IPTV Manager and an optional HDHomeRun, and never writes to
them. Video goes straight from those to the TV, so playback continues if this
container is down.

- Web page: `http://HOST:5110/`
- TV app reads: `GET /api/config`
- TV app reports viewing: `POST /api/sessions`
- TV app lists games: `GET /api/games/nfl` (schedule from ESPN, matched by team
  names to channels in IPTV Manager, and by network to antenna channels)
- TV app lists shows: `GET /api/guide` (the next 24 hours, from IPTV Manager's
  `/epg.xml` and HDHomeRun's online guide)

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

Provider addresses and logins stay in IPTV Manager; this server never stores
them. Copy-protected (DRM) antenna channels can't play, so the list leaves them out.

Settings are in `data/iptv-me.db`. The page has no sign-in, so keep it on the
home network.

## Test

```bash
uv run --with fastapi --with httpx --with tzdata python -m unittest discover -s tests
```
