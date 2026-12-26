# IPTV Me server

Settings for the IPTV Me TV app, and the web page that edits them. It reads the
channel list from IPTV Manager and never writes to it. Video goes straight from
IPTV Manager to the TV, so playback continues if this container is down.

- Web page: `http://HOST:5110/`
- TV app reads: `GET /api/config`
- TV app reports viewing: `POST /api/sessions`

## Run

```bash
cp sample.env .env
docker compose up -d --build
```

Open the page and enter IPTV Manager's address under **Sources**. Provider
addresses and logins stay in IPTV Manager; this server never stores them.

Settings are in `data/iptv-me.db`. The page has no sign-in, so keep it on the
home network.

## Test

```bash
uv run --with fastapi --with httpx python -m unittest discover -s tests
```
