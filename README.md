# IPTV Me

Watch your own [IPTV Manager](https://github.com/dreed47/iptv-manager) channels, movies and
series, and HDHomeRun antenna channels, on an Android TV, with control over how much video is
held ready before playback.

| Folder | What it is |
|---|---|
| `app/` | Android TV app (Kotlin, Compose for TV, Media3) |
| `server/` | Settings server and web page (FastAPI in Docker) |

## What you need

- An Android TV or Google TV with Android 9 or later.
- A recent [IPTV Manager](https://github.com/dreed47/iptv-manager), set up with your own provider
  and running with `STREAM_ENGINE=engine`.
- A computer that runs Docker, for the settings server.
- Optional: an HDHomeRun tuner for antenna channels.
- Optional: a free TMDB key for the streaming rows.

This project contains no channels, streams, provider addresses or logins, and can't supply them.
Use it only with content you have the right to watch.

The settings page has no sign-in. Keep it on your home network, and don't open it to the internet.

## Set up with an AI agent

The easy way. Open an AI agent that can run commands on your computer, and paste this:

```text
Read https://raw.githubusercontent.com/dreed47/iptv-me/master/agent.md
and set up IPTV Me for me. Ask me what you need to know first.
```

It sets up IPTV Manager first if you don't have it, then the settings server, your channels and
favorites, and the TV app. See [agent.md](agent.md). To do it by hand, read on.

## Server

See [server/README.md](server/README.md).

## TV app

1. Create `local.properties` (Git ignores it):

   ```properties
   sdk.dir=/path/to/android-sdk
   # Optional: fills in the address on first start
   iptv.server=http://YOUR-SETTINGS-SERVER:5110
   ```

2. Build with Java 21:

   ```bash
   ./gradlew testDebugUnitTest assembleDebug
   ```

3. Install the APK and open the app. If you left out `iptv.server`, type the
   address of the settings server once. The app gets everything else from it and
   keeps a copy for when that server is down.

In a channel, press OK for Fast, Balanced, Smooth, Restart stream, Add favorite and (in games)
Try another channel. Change everything else on the settings server's web page.

Each channel shows what is on now and what follows. **Guide** on the home screen shows
the next 24 hours: use the arrow keys to move, and press OK on a show that is on now to
watch it. Listings come from IPTV Manager's EPG and HDHomeRun's online guide. Channels
without listings are at the end of the guide.

Channel pictures come from IPTV Manager, including any you choose on its Logos page.
Antenna pictures come from HDHomeRun's online guide, which the server asks once a day. A
channel without one borrows the picture of the IPTV channel with the same name, or shows its
network or first letter.

**Home** shows your favorite channels, what you were watching, and what is popular and new on
Netflix, Prime Video, Apple TV+, Disney+, Hulu and HBO Max. To make a channel a favorite, hold
OK on it. Hold OK again to remove it. Favorites are also at the top of the **Antenna** and
**IPTV** lists. The button at the top of a list switches between small and large blocks.

**Games** lists games from the NFL, college football, the NBA, the NHL and MLB for the next
week, with the channels that show each one. Choose your teams on the settings page, under
**Sports**, to put their games first.

The streaming rows list only titles your IPTV provider has, and play them from there. They need
a free TMDB key: see [server/README.md](server/README.md). Titles play in regular HD, and their
page offers 4K when there is a 4K version. Hold OK on a title to add it to your library in IPTV
Manager. To remove it, use IPTV Manager. To hide the rows of a service, use the settings page,
under **Playback**.

**Movies** and **Series** list what you picked in IPTV Manager. The app keeps your place in
each one, and shows subtitles when the file has them.

**People** each have their own favorites and Continue watching. Add them on the settings page,
under **People**. With two or more, the app asks who's watching when it opens. A kids person sees
only the channels, movies and series you allow, plus streaming rows rated up to PG and TV-PG. Set
a PIN there too, so children can't switch to someone else. It locks only this app, not the TV.

Everything is in English until you choose another **Language** on the settings page, under
**Playback**. It sets the sound and subtitles of movies and series, and the titles in the
streaming rows.

A title you add or remove in IPTV Manager shows up the next time you open the list. The server
looks for new episodes every night at 5 AM, every 12 hours, and within 5 minutes after you press
**Refresh** on IPTV Manager's **Movies and series** page. Your TV doesn't need to be on.

- Left goes back 10 seconds and Right goes forward 30 seconds.
- OK opens a menu with subtitles and Stop watching.
- When an episode ends, the next one starts after 10 seconds. Press Back to stop it.
- After three episodes with no button press, the app asks if you're still watching.
- To mark an episode watched or not watched, open it from the list.

## Credits

This product uses the TMDB API but is not endorsed or certified by TMDB. Streaming data comes
from JustWatch. Game schedules come from ESPN.

IPTV Me is not connected with Netflix, Amazon, Apple, Disney, Hulu, HBO, Google, ESPN, SiliconDust
or any sports league. Their names belong to their owners and appear only to describe what the app
shows.

## License

MIT. See [LICENSE](LICENSE).
