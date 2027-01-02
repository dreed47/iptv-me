# Set up IPTV Me with an AI agent

**For people:** open an AI agent that can run commands on your computer (for example Claude Code
or Codex), and paste this:

```text
Read https://raw.githubusercontent.com/dreed47/iptv-me/master/agent.md
and set up IPTV Me for me. Ask me what you need to know first.
```

If you don't have IPTV Manager yet, the agent sets that up first. This project contains no
channels or logins; you need your own IPTV provider.

Everything below is for the agent.

---

## Your job

Get the user from nothing to watching their channels on an Android TV. Do the work yourself.
Assume the user is not technical: short messages, plain words, one question list, no commands for
them to type. Check each step before the next one, and say plainly when something fails.

## How the parts fit together

```text
IPTV provider ──> IPTV Manager ──────────────┐ video
                      │ channels, guide,     │
                      │ movies, series       v
HDHomeRun ──────> IPTV Me server ──> IPTV Me app on the TV
(optional)        (server/)  settings  (app/)
```

Set them up in this order:

1. **[IPTV Manager](https://github.com/dreed47/iptv-manager)**: holds the provider login, the
   channel lineup, the guide, and the movies and series.
2. **IPTV Me server** (`server/` in this repo): settings and the web page. It never gets the
   provider login.
3. **IPTV Me app** (`app/` in this repo): reads its settings from the server.

What depends on what:

- The TV gets video straight from IPTV Manager and the HDHomeRun, not from the IPTV Me server. So
  the TV must be able to reach all of them on the home network. Only the page for an iPad, `/watch`, gets
  its video through the IPTV Me server.
- IPTV Manager must run with `STREAM_ENGINE=engine`, and be new enough to answer
  `/api/tv/channels`.
- The house list of channels is made in IPTV Manager, never here. Each adult can also add channels for
  themselves, from Search on the TV. Those stay in IPTV Me. The house list is shared with Plex, Jellyfin and
  Emby. IPTV Me can hide channels and mark favorites without touching the others.
- Movies and series need no picking: search in the app finds and plays everything the provider has.
  The **Movies** and **Series** pages show the library, which is the short list picked on IPTV
  Manager's `/library` page or in the app. A media server that uses the library sees changes to it
  too. The watchlist is separate, one for each profile.
- The provider allows a fixed number of streams at once, often one, for the whole house.
  Antenna channels don't count.

## Rules

1. Never ask for, read or show the provider login. IPTV Manager's `agent.md` says how the user
   enters it, and which files contain it.
2. Home network only. Neither web page has a sign-in. Don't open them to the internet.
3. If something is already installed, keep it. Read the current settings before you change them.
4. Don't delete data, reset settings or uninstall apps unless the user asks for that exact thing.
5. Before you test a stream, install on the TV or restart IPTV Manager, check
   `/api/active_streams` on IPTV Manager. If something is playing, wait or ask.
6. Put keys only in `.env`, never in chat, commits or logs.

## Step 1: Ask once

Find out what you can yourself (Docker, LAN address, running IPTV Manager), then send one numbered
list with your suggested answers:

1. Is IPTV Manager already running? What is its address?
2. Which always-on computer runs the server? Default: the one with IPTV Manager.
3. Which TV or box do you have? It needs Android TV or Google TV, Android 9 or later. Fire TV,
   Apple TV, Roku, Samsung and LG don't fit.
4. Do you have an HDHomeRun for antenna channels? Default: no.
5. Which teams do you follow?
6. Who watches? Names, and which of them are kids. Default: one person, no names needed.
7. Which channels do you watch most? They become favorites.
8. Do you want rows of what's popular on Netflix, Prime Video and others, from what your provider
   has? This needs a free TMDB key. Default: later.

## Step 2: IPTV Manager

If neither app runs yet, the server is a Linux computer, and the user watches only in IPTV Me, one
command installs both. Follow step 2 of IPTV Manager's `agent.md` for it, let the user finish the
pages in the browser, and then skip to step 4. `$ME` is port 5110 on the same computer, unless
`ME_PORT` in `~/iptv/.env` says otherwise.

If it's not running, do all of its
[agent.md](https://raw.githubusercontent.com/dreed47/iptv-manager/master/agent.md) now, then
come back. Don't ask the same questions twice. Picking channels there is optional, because the user can
add them on the TV.

If it's running, check it. `$MANAGER` is its LAN address, such as `http://192.168.1.50:5005`.

```sh
curl -s -o /dev/null -w '%{http_code}\n' "$MANAGER/api/tv/channels?search=news&limit=1"
curl -s "$MANAGER/lineup.json" | python3 -c 'import json,sys; print(len(json.load(sys.stdin)), "channels")'
```

- The first must say 200. 503 means that IPTV Manager has not fetched its channels yet, or is
  still building its index. 404 means that it has no provider yet, or is too old. If the second
  command lists channels, it's too old: offer to update it with its `update.sh` when nobody is
  watching.
- 0 channels is fine if they watch only in IPTV Me. To fill the list, send the user to
  `$MANAGER/setup/channels`, or see step 4 of its `agent.md`. If the page doesn't exist, IPTV Manager is
  older: use step 4.
- Check that its `.env` has `STREAM_ENGINE=engine`. If not, tell the user what it changes (Plex,
  Jellyfin and Emby use the same engine), get a yes, add it, and run `docker compose up -d` there.

## Step 3: IPTV Me server

```sh
git clone https://github.com/dreed47/iptv-me.git
cd iptv-me/server
cp sample.env .env
```

Set `IPTV_MANAGER_URL` in `.env` to `$MANAGER`. It must be the LAN address, because the TV uses it
too; `localhost` is refused. Change `APP_PORT` if 5110 is taken. For the streaming rows, let the
user put their key from [themoviedb.org](https://www.themoviedb.org/settings/api) in `.env` as
`TMDB_KEY`, or paste it later on the settings page, under **TV app**. Then:

```sh
docker compose up -d --build
```

`$ME` is this server's LAN address, such as `http://192.168.1.50:5110`.

**Check:** `$ME/health` answers, and `$ME/api/channels` lists the channels from IPTV Manager.

For an HDHomeRun, `POST $ME/api/source/antenna/find` lists each box on the home network with its address, name, and
number of tuners. Test its address, then save it:

```sh
curl -s -X POST -H 'Content-Type: application/json' \
  -d '{"address":"http://192.168.1.60"}' "$ME/api/source/antenna/test"
curl -s -X PUT -H 'Content-Type: application/json' \
  -d '{"address":"http://192.168.1.60"}' "$ME/api/source/antenna"
```

To change IPTV Manager's address later, use the same calls with `manager`.

## Step 4: Fill in the settings

Everything is also on the settings page, `$ME/settings`. All calls take and return JSON. Read first with `GET`.

| What | Call |
|---|---|
| Profiles | `POST /api/people` with `{"name":"Sam","kids":false}`. Read the list first: there is already one profile, which you can rename with `PUT /api/people/ID`. |
| Profile pictures | `PUT /api/people/ID/character` with `{"character":"owl"}`. `GET /api/characters` lists them. For a photo, the user taps the picture on the web page, under **Profiles**. |
| Favorites | `PUT /api/channels/NUMBER?person=ID` with `{"favorite":true}`. Give each profile 5 to 10. New favorites go to the end. |
| Order of favorites | `PUT /api/favorites?person=ID` with `{"channels":["NUMBER","NUMBER"]}`, first to last (`ant:8.1` for an antenna channel). `GET` on the same address lists them. |
| Hide a channel | `PUT /api/channels/NUMBER` with `{"shown":false}` |
| Antenna networks | `PUT /api/channels/ant:8.1` with `{"network":"NBC"}` (`Fox`, `CBS`, `NBC` or `ABC`). **Sports** then offers the free antenna channel first. |
| Teams | `PUT /api/settings` with `{"changes":{"teams":{"nfl":["CHI"],"nba":["CHI"]}}}`. This replaces the teams of every sport. To add or remove one, use `PUT` or `DELETE /api/teams/nfl/CHI`. Get the codes from `GET /api/sports`. |
| Language | `PUT /api/settings` with `{"changes":{"language":"en"}}` (`en`, `es`, `fr`, `de`, `it`, `pt`, `nl`, `pl` or `tr`) |
| Turn the screensaver off | `PUT /api/settings` with `{"changes":{"screensaver":false}}` |
| Turn off the remote on the phone page | `PUT /api/settings` with `{"changes":{"remote":false}}` |
| Get beta versions | `PUT /api/settings` with `{"changes":{"beta":true}}`. Only if the user asks: a beta can stop TV from working. |
| Hide a streaming service | `PUT /api/settings` with `{"changes":{"hidden_services":["hulu"]}}` |
| Kids channels | `PUT /api/kids/channel/NUMBER` with `{"allowed":true}` |
| Kids movies and series | Find the ID of a library title with `GET /api/kids`, then `PUT /api/kids/movie/ID` or `/api/kids/series/ID` with `{"allowed":true,"name":"TITLE"}` |

For kids, suggest the children's channels in the lineup, and let the parent say yes to the list.
Nothing is allowed until it's on that list. The parent sets the PIN on the web page, under
**Profiles**; don't choose one or ask for it in chat.

Leave the buffer settings alone. A channel without a picture mode of its own is on Auto: after it stops often, it gets a
bigger cushion, then another feed. `GET /api/auto` lists those channels, and `DELETE /api/auto/KEY` makes Auto start over
on one. To choose a picture mode yourself: `PUT /api/channels/NUMBER` with `{"preset":"SMOOTH"}`. `null` is Auto.
`GET /api/channels` and `GET /api/antenna` give each channel a `grade` (`good`, `fair` or `poor`, with a reason and sometimes
a tip), or `null` before 30 minutes of viewing. `notice` in `/api/channels` is set when most graded channels stop often.

**Check:** `GET /api/config?person=ID` shows the right favorites for each profile.

## Step 5: Get the app

There are two ways to put the app on the TV. Ask which one the user wants:

- **With the TV's remote** (default): the free app Downloader gets it. Nothing to turn on for developers,
  and no `adb`. Skip the rest of this step, and go to step 6, **With the remote**.
- **From this computer**, with `adb`: use it when the TV's store has no Downloader. Do the rest of this
  step, and go to step 6, **From the computer**.

Download the published app. Don't build your own: a copy with another signing key can't install the
updates that the app offers on the TV.

```sh
curl -fL -o iptv-me.apk https://github.com/dreed47/iptv-me/releases/latest/download/iptv-me.apk
```

**Check:** the output of `sha256sum iptv-me.apk` matches the `digest` of `iptv-me.apk` in
`https://api.github.com/repos/dreed47/iptv-me/releases/latest`.

You need `adb` for this way (Android's `platform-tools`). If it's missing, ask before you install it.

## Step 6: Install it on the TV

Guide the user one small step at a time. Names differ a little between TVs.

### With the remote

First check that the address works: `curl -sI $ME/tv` answers with a redirect to `iptv-me.apk`.

1. On the TV, open the **Google Play Store**. Search for **Downloader**, by AFTVnews, and install it.
2. Open it. If it asks to use files, choose **Allow**. It shows news and ads: ignore them.
3. In the white box at the top, type `$ME/tv`, with the real address in place of `$ME`. Choose **Go**.
4. The TV asks about unknown apps. Open the settings it offers, turn on **Downloader**, and press Back.
5. Choose **Install**, and then **Open**. If the question is gone, type the address again.

Go on at **First start**.

### From the computer

1. On the TV: Settings, **System**, **About**. Press OK on **Android TV OS build** seven times,
   until it says you're a developer.
2. Settings, **System**, **Developer options**. Turn on **USB debugging** or **Network debugging**.
3. Find the TV's address: Settings, **Network & Internet**, the connected network.
4. Connect. The TV asks to allow this computer; the user says yes with the remote.

   ```sh
   adb connect TV-ADDRESS:5555
   adb -s TV-ADDRESS:5555 install -r iptv-me.apk
   adb disconnect TV-ADDRESS:5555
   ```

If the TV offers only **Wireless debugging**, use `adb pair` with the address and code it shows,
then `adb connect` with the address on the main page of that setting.

Afterward, suggest that the user turns debugging off again. Updates don't need it.

### First start

The app looks for the settings server on the home network and lists what it finds.
Tell the user to open **IPTV Me** and press OK on the server at `$ME`. If it isn't listed, the TV and
the server are on different networks. Tell the user to select **Type the address** and enter `$ME`.

**Check:** ask the user to open **IPTV Me**, and play one channel. With two or more profiles, it
asks who's watching first.

## Finish

Tell the user, in a few lines:

- the two web pages: IPTV Manager for channels, movies and series; IPTV Me for favorites, profiles,
  teams and playback
- to give the server an icon on a phone: open `$ME`, then choose **Share** and **Add to Home Screen** on an iPhone, or **⋮** and **Add to Home screen** on Android. It leads to watching, the cast, the settings and IPTV Manager
- to watch movies, series and live channels on an iPad: open `$ME/watch` in Safari, then choose **Share** and **Add to Home Screen**. One device at a time
- on the TV: hold OK on a channel to make it a favorite, and hold OK on a favorite to move or remove it; while watching, press Left for the channel list and OK for options; hold Back from anywhere to search, type a city or a team in the search to find its next game, and hold OK on a channel under **More channels** to add it
- how many people can watch at once
- how to update the app: the menu bar on the TV shows a button when a new version is ready. The first time, the TV
  asks if IPTV Me may install apps. Some TVs then close the app: open it and choose **Update to** again
- what needs an update: **Versions** on the settings page, under **System**, lists both servers and the app on each TV
- how to update the servers: each web page says when a new version is ready. After the one-command install,
  **Update now** on `$ME` updates both. Otherwise, when nobody is watching, run
  `iptv-me/server/update.sh` or IPTV Manager's `update.sh`. Give the full paths on their computer

## When something is wrong

| What you see | What to do |
|---|---|
| The app can't reach the server | Open `$ME` on a phone on the same Wi-Fi. If that fails, check the firewall and that the TV isn't on a guest network. |
| Channels are listed but don't play | Test IPTV Manager from step 2: `STREAM_ENGINE=engine`, the stream limit, and that `$MANAGER` is a LAN address. |
| "Needs STREAM_ENGINE=engine" | Add it to IPTV Manager's `.env` and run `docker compose up -d` there. |
| A channel stops often | See its grade and tip on the settings page. Auto changes it after a few stops, the next time it opens (other feeds need IPTV Manager 0.10). If that isn't enough, choose another copy of it in IPTV Manager. |
| A channel is missing | Search for it on the TV and hold OK to add it for one profile, or add it to the lineup in IPTV Manager for everyone. |
| Home shows no channels, only **Search for a channel** | That is normal when the lineup in IPTV Manager is empty. Search on the TV, or add channels to the lineup for everyone. |
| "IPTV Manager doesn't answer" | The settings server can't reach IPTV Manager. Check that it runs, and its address under **System** on `$ME/settings`. |
| A channel you added from **Search** shows a letter, not a logo | The provider has no logo for it, or IPTV Manager is too old to send it. After an update, logos of channels added earlier can take a few hours. |
| No guide for a channel | Choose its guide in IPTV Manager, at `/epg/channel-map`. A channel added from **Search** finds its guide by name, and says **No guide** when there is none. |
| The app says that it needs a newer server | Run `iptv-me/server/update.sh` when nobody is watching. |
| The Watch page says that another device is watching | One device can use it at a time. Stop the other one, or wait 40 seconds after it is closed. |
| No streaming rows | Open the settings page, **TV app**, **Streaming rows**: it asks for a TMDB key when there is none. The first build of the rows takes a while. |
| **Movies** or **Series** is empty | That page shows the library, the watchlist and the streaming rows. Pick titles on IPTV Manager's `/library` page, or search for a title in the app and play it. |
| `INSTALL_FAILED_UPDATE_INCOMPATIBLE` | The app on the TV was built by hand, so it has another signing key. Remove it and install the published one. Ask first: this erases what is stored on the TV, such as the server address and captions choice. |

More: [README.md](README.md), [server/README.md](server/README.md).
