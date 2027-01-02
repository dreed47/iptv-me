# IPTV Me

Watch your own [IPTV Manager](https://github.com/dreed47/iptv-manager) channels, movies and
series, and HDHomeRun antenna channels, on an Android TV, with control over how much video is
held ready before playback.

| Folder | What it is |
|---|---|
| `app/` | Android TV app (Kotlin, Compose for TV, Media3) |
| `server/` | Settings server and web page (FastAPI in Docker) |

## Screenshots

The profiles, channels, movies, series and game schedule in these pictures are made up.

**On the TV**

![Home screen with favorite channels and Continue watching](docs/screenshots/tv-home.webp)

| Who's watching | Guide |
|---|---|
| ![Profile picker on the TV](docs/screenshots/tv-profiles.webp) | ![Guide with channels and shows](docs/screenshots/tv-guide.webp) |

| Games | Series |
|---|---|
| ![List of upcoming games](docs/screenshots/tv-games.webp) | ![Series page with episodes](docs/screenshots/tv-series.webp) |

**Settings page on a phone**

| Profiles | Crop a picture | Channels | Sports |
|---|---|---|---|
| ![Profiles page](docs/screenshots/phone-profiles.webp) | ![Cropping a profile picture](docs/screenshots/phone-crop.webp) | ![Channels page](docs/screenshots/phone-channels.webp) | ![Sports page](docs/screenshots/phone-sports.webp) |

## What you need

- An Android TV or Google TV with Android 9 or later.
- An IPTV provider of your own.
- A computer that stays on, for IPTV Manager and the settings server. When it sleeps or is off, the TV
  has nothing to play.
- [IPTV Manager](https://github.com/dreed47/iptv-manager#get-started), set up with your provider.
  The [one command](#set-up-with-one-command) installs it for you. Otherwise, install it first. Its setup takes you from your provider's login to a channel that plays, and its last
  page brings you here with the address you need. A new install works as it is. An older one needs
  `STREAM_ENGINE=engine` in its `.env`.
- Optional: an HDHomeRun for free antenna channels. It's a small box that connects a TV antenna to your home network.
  On the settings page, under **System**, select **Find it for me** in **Antenna**. An antenna that's plugged into the
  TV doesn't work with IPTV Me.
- Optional: a free TMDB key for the streaming rows, **Cast**, suggestions of similar titles, and
  episode names and descriptions that your provider leaves out, and how many episodes a season has in all.

This project contains no channels, streams, provider addresses or logins, and can't supply them.
Use it only with content you have the right to watch.

The settings page has no sign-in. Keep it on your home network, and don't open it to the internet.

## Set up with one command

The easiest way, for a Linux computer that doesn't have IPTV Manager yet. In Terminal, run this:

```sh
curl -fsSL https://raw.githubusercontent.com/dreed47/iptv-manager/master/one-install/install.sh | sh
```

It installs IPTV Manager and the settings server together, and Docker if you don't have it. Then it
gives you an address to open in your browser, and the pages there take you to a channel on your TV.
Follow the [step-by-step guide](https://github.com/dreed47/iptv-manager/blob/master/docs/easy-install.md).

## Set up with an AI agent

For other computers, or when you already have IPTV Manager. Open an AI agent that can run commands on your computer, and paste this:

```text
Read https://raw.githubusercontent.com/dreed47/iptv-me/master/agent.md
and set up IPTV Me for me. Ask me what you need to know first.
```

It sets up IPTV Manager first if you don't have it, then the settings server, your channels and
favorites, and the TV app. See [agent.md](agent.md).

## Set up by hand

1. Set up [IPTV Manager](https://github.com/dreed47/iptv-manager#get-started). You don't need to pick
   channels there: you can find and add them on the TV.
2. Install the server: see [server/README.md](server/README.md#run). Open
   `http://<this computer's address>:5110`, choose **Preferences**, and under **System** select
   **Find it for me**, or enter IPTV Manager's address.
3. Put the app on the TV: see [Install it on the TV](agent.md#step-6-install-it-on-the-tv).
4. Open **IPTV Me** on the TV, and press OK on the server it finds. If it finds none, select
   **Type the address** and enter the server's address, such as `192.168.1.50:5110`.
5. Choose **Search**, and play a channel, a movie or a series.

## Server

See [server/README.md](server/README.md).

## TV app

1. Download `iptv-me.apk` from the [newest release](https://github.com/dreed47/iptv-me/releases/latest).
2. Install it on the TV with `adb install iptv-me.apk`. [agent.md](agent.md) has the steps, under
   **Install it on the TV**.
   Without a computer: install **Downloader** (by AFTVnews) from the TV's app store, and type your
   settings server's address followed by `/tv`, such as `192.168.1.50:5110/tv`.
3. Open the app. It looks for the settings server on your home network. Press OK on the one it
   finds, or select **Type the address** and enter it once, such as `192.168.1.50`.
   The app gets everything else from it and keeps a copy for when that server is down.

While you watch a channel:

- Up and Down change the channel.
- Left opens a list of channels over the picture, with what's on now and next. Your favorites are at
  the top. The channel keeps playing until you press OK on another one. Back closes the list.
- OK opens a menu: Add favorite, Turn captions on, (in games) Try another channel, and More. **More**
  has Auto, Fast, Balanced, Smooth, Pause and Restart stream.
- Play/Pause pauses the channel. Press it again to go on where you stopped.

While a channel is paused, the TV saves it in its own storage, so this works the same for IPTV and antenna
channels. A pause can last up to 30 minutes, or less when the TV has little free space: the screen says how
long. After that the TV stops saving and lets go of the stream. Play then shows what was saved and goes to
live. A paused channel still uses one of your provider's streams or an antenna tuner until then.

After a pause you are behind live. Left then goes back 10 seconds, but not to before the pause, and Right
skips ahead 30 seconds. To catch up, press OK and select **Go to live**. That, or changing the channel,
deletes what was saved.

Every IPTV channel starts on **Auto**. When a channel keeps stopping, Auto holds more of it ready the
next time you open it. If it still stops, Auto tries another feed of the same channel first, which
needs IPTV Manager 0.10 or newer. After two weeks without trouble, the channel goes back to normal.
Auto learns only from what you watch: it doesn't test channels in the background. If you choose Fast,
Balanced or Smooth for a channel, your choice stays. The settings page lists the channels that Auto
changed, each with a **Forget** button to start over.

Each channel also has a grade, so you know when you can't win. It comes from the stops while you watched the channel
in the last two weeks, and recent days count more:

- **Good:** fewer than 1 stop an hour.
- **Fair:** 1 to 5 stops an hour.
- **Poor:** more than 5 stops an hour.

More shows the grade with the reason, for example "Poor: 26 stops in 1 hour 44 minutes", and says when more buffering
won't help or when most channels stop, which points to your internet. A channel gets its first grade after 30 minutes
of viewing. Lists on the TV mark only the Poor channels. The settings page shows all the grades. Games have no grade.

Captions show only when the channel carries them, and stay on or off for every channel until you
change them. Change everything else on the settings server's web page.

The menu bar at the top is on every main page. A page opens when you stop on its name for a moment, and Down goes into it.
Press OK to open **Search** or **YouTube**. The page you are on has a
blue line under its name. The white button is always the one you are pointing at. **Live TV** has
all channels: choose **Antenna** or **IPTV**, then **Channels** or **Guide** in the small menu that opens.
Press Down to go to the list. The app remembers your choice for each profile. With only an antenna, or
only IPTV, you see just **Channels** and **Guide**. To switch profiles, choose your name at
the end of the bar.

The magnifying glass at the end of the menu is **Search**. Type part of a name to find channels, shows that
are on now or later today, movies and series. A show that starts later opens its channel. Movies and series
include everything your IPTV provider has, and so does **More channels**. A wrong letter or two still finds the title, and "and" finds "&".
A kids profile finds only what it is allowed to see.

Search finds games too, in every sport on the **Sports** page. Type a city, a team or both. Press OK to watch a game
that is on, or to open a later one on the **Sports** page. A kids profile has no games.

**More channels** are the ones that aren't in IPTV Manager's list. Press OK to watch one. Hold OK to add it
to your own channels: it gets a star, and shows on **Home** and in **Live TV** for your profile only. Take the star
off and it leaves. Adding one doesn't change IPTV Manager's list, Plex or Jellyfin.

IPTV Manager's list can be empty. **Home** and **Live TV** then show a **Search for a channel** button, and you
start with the channels you add yourself.

IPTV Manager finds the listings of added channels by itself, by their name. The first time, that takes a minute or
two. A channel that has no match in any TV guide says **No guide**, and still plays.

Hold Back on the remote to open an empty search page from anywhere, even while something plays. A movie or an
episode keeps its place. The mic button opens an empty search page too, except while something plays. Hold it again to
say the name. Google's assistant may show up first, because the TV gives it the button before the app.

A remote's spare buttons, such as the ones for streaming apps, can open **Guide**, **Your teams**, **Search** and
**Keep watching** from anywhere. You choose the buttons in [Button Guard](https://github.com/dreed47/button-guard), a separate app. **Your teams** plays your
team's live game. When no game is on, it opens the Sports page at the next one. **Keep watching** picks up the movie or episode
that you watched last. **Open** with the name of a profile opens that profile, so each profile can have its own button. A
profile that asks for a PIN still asks for it, and **Who’s watching** shows all profiles. These need Button Guard 0.8. For other button apps: each action is an exported activity that answers the intent action
`io.github.dreed47.buttonguard.ACTION`, and its label is the name of the action.

**Cast** answers "What else did they play in?" Choose it on the page of a movie, series or episode, or in
the menu while you watch: a movie or episode pauses, and live TV keeps playing. Choose a person to see their age and roles, best
known first. A title with a play mark is one your provider has: press OK to open it, or hold OK to add it to
your watchlist. Back returns you to where you were. Cast needs a free TMDB key.

On live TV, the cast comes from what the listings say about the show. News, sports and local shows usually have none.

The settings page has a **Cast** page too, for your phone. It shows who is in what each TV plays in this app right
now, and you can look up any other show, movie or actor there. Anyone on your home network who opens the page
can see what is playing. It isn't kept after the TV stops.

With the same key, the page of a movie or series has a **More like this** row, and Home has a **Because you
watched** row for the last title that the profile finished. Both show only titles that your provider has, and a
kids profile sees only what it is allowed to see.

Each channel shows what is on now and what follows. The guide shows
the next 24 hours: use the arrow keys to move, and press OK on a show that is on now to
watch it. Listings come from IPTV Manager's EPG and HDHomeRun's online guide. Channels
without listings are at the end of the guide.

Channel pictures come from IPTV Manager, including any you choose on its Logos page. A channel that you
added from **Search** uses the picture of the channel with the same name in IPTV Manager's list, or else your provider's own.
Antenna pictures come from HDHomeRun's online guide, which the server asks once a day. A
channel without one borrows the picture of the IPTV channel with the same name, or shows its
network or first letter.

**Home** shows your favorite channels, what you were watching, and what is popular and new on
Netflix, Prime Video, Apple TV+, Disney+, Hulu, HBO Max, Paramount+, Peacock, PBS and Hallmark+.
To make a channel a favorite, hold OK on it, in the channels or in the guide. Favorites are at the top
of both in **Live TV**, and a new one is selected there right away. The two block pictures above the
channels switch between large and small blocks.

To move or remove a favorite, hold OK on it. Choose **Move**, slide it with the arrows, and press OK to
drop it. Back cancels. You can also drag favorites into order on the settings page, under **Profiles** >
**Order of favorites**. Each profile has its own order, and a new favorite goes to the end.

Back always takes you to the menu bar at the top before it offers to close the app. In **Live TV**, it
stops at the **Antenna** and **IPTV** buttons on the way. From the menu bar of another page, Back goes to
Home. On the menu bar of Home, press it twice to close the app.

Stop on a title in **Home**, **Movies** or **Series** to see its picture, year, rating and a short plot at the
top. For a channel, the same place shows what's on now, how much is left and what's next.

**Sports** starts with the next games of your teams, from every sport. Below them, pick a sport to see all its
games: the NFL, college football, the NBA, the NHL or MLB, for the next week, with the channels that show each one.
To choose your teams, select **Choose your teams** on that page, or use the settings page, under **Sports**.
A team of yours with no game today is named too.

Fox and CBS show a different NFL or MLB game in each area. **Sports** checks the TV listings: a station
listed with your game goes first, and one listed with another game is left out. When the
listings don't say, the channel has the note "may show a different game".

The streaming rows list only titles your IPTV provider has, and play them from there. They need
a free TMDB key. To add it, open the settings page on your phone, choose **TV app**, and
follow the steps under **Streaming rows**. Titles play in regular HD, and their
page offers 4K when there is a 4K version. To hide the rows of a
service, use the settings page, under **TV app**.

There are three ways to get to a movie or series:

| | What it holds | Whose it is |
| --- | --- | --- |
| **Search** | Everything your IPTV provider has in your language, except adult titles | Everyone's. A kids profile finds only what it is allowed to see |
| **Live TV** | The channels in IPTV Manager's list, and the ones you added from **Search** | The list is everyone's, except the kids'. Channels you added are only yours |
| **Movies** and **Series** | Your library: the titles you picked. The pages also show your watchlist and the streaming rows | The library is everyone's, and shared with each media server that uses it |
| **Your watchlist** | Titles you want to watch | One profile's. It stays in this app |

You don't need to pick a title to watch it: search for it and press Play. The library is the shelf
for titles that you want to find quickly. Pick them on IPTV Manager's **Movies and series** page, or
with the library button on the page of a title in the app. Both change the same list. IPTV Manager
explains [how movies and series work](https://github.com/dreed47/iptv-manager#how-movies-and-series-work)
in each player.

To take a title out of **Continue watching**, hold OK on it, and then choose **Remove from this row**. The app keeps
your place. The title returns when you play it again, or when a series gets a new episode after you caught up.

**Home** explains the watchlist, your teams and the streaming rows until you use them. To hide a block,
choose **Hide this**. It then stays away for your profile on every TV.

**Your watchlist** is a row on Home. Hold OK on a movie or series to add it, and hold OK again to
remove it.

The app keeps your place in each title, and shows subtitles when the file has them.

A series gets a **NEW** badge when an episode arrives after you started watching it, and moves to the
front of Continue watching. The badge goes away when you watch the episode or mark it as watched.

**Profiles** each have their own favorites, watchlist and Continue watching. Add them on the settings page,
under **Profiles**. Tap the picture of a profile to upload and crop your own, or choose a character. With two or
more profiles, the app asks who's watching when it opens. The same place sets the **Text size on the TV** for
that profile. A kids profile sees
only the channels, movies and series you allow, plus streaming rows rated up to PG and TV-PG. Set
a PIN there too, so children can't switch to someone else. It locks only this app, not the TV.

Everything is in English until you choose another **Language** on the settings page, under
**TV app**. It sets the sound and subtitles of movies and series, and the titles in the
streaming rows.

After five minutes without a button press, the app shows a **screensaver**: pictures from your library, with the time
and your team's next game. It never starts while something plays, any button closes it, and after 30 minutes the TV may go
to sleep. A kids profile sees only what it is allowed to see. To turn it off, use the settings page, under **TV app**.

A title you add or remove in IPTV Manager shows up the next time you open the list. The server
looks for new episodes every night at 5 AM, every 12 hours, and within 5 minutes after you press
**Refresh** on IPTV Manager's **Movies and series** page. Your TV doesn't need to be on.

- Left goes back 10 seconds and Right goes forward 30 seconds.
- The time bar shows how far in you are on the left, and the time left on the right.
- OK opens a menu with subtitles, Stop watching and More. **More** shows how many seconds are held ready and how often
  the picture stopped, and has Restart stream. A movie or episode always holds up to a minute ready, so it has no
  Fast, Balanced or Smooth.
- When an episode ends, the next one starts after 10 seconds. Press Back to stop it.
- After three episodes with no button press, the app asks if you're still watching.
- To mark an episode watched or not watched, open it from the list.
- Each episode shows the day it aired, and the top of the page shows the date of the latest one. An episode has no
  date when your provider doesn't send one, and the top line hides when the newest episode has none.

## Put it on your phone

Open the server's address, `http://HOST:5110`, on a phone or tablet. It shows what is playing on your TVs, and
four buttons:

- **Cast**: look up any show, movie or actor. To see who is in what a TV plays, tap that TV above the buttons.
- **Watch here**: the [Watch page](#watch-on-an-ipad), to watch your favorite channels, and the series and movies on
  your watchlist, on the device you are holding.
- **Preferences**: the settings page. When this README says *the settings page*, open it here.
- **Server**: IPTV Manager. Its menu then has a link back to this page.

To give a TV a name of your own, such as *Living room*, open **Cast** while the TV plays something, and then choose
**Rename this TV**.

To give it an icon next to your other apps (the page shows these steps on a phone or tablet until you close them):

- **iPhone or iPad**: in Safari, choose **Share**, and then **Add to Home Screen**.
- **Android**: in Chrome, open the **⋮** menu, and then choose **Add to Home screen**.

Everyone on your home network sees the same page.

When your provider refuses a subscription, for example because it ran out, this page and the settings page say so, with
what to do about it. If you have a second subscription from the same provider, TV plays on that one in the meantime.
This needs IPTV Manager 0.11 or newer.

### Use your phone as a remote

Open IPTV Me on a TV, and then tap **Remote** at the bottom of the page. The remote slides up over the page. To close it,
swipe it down or tap outside it. With more than one TV on, tap the one to control. It has the arrows, **OK**, **Back**, **Play/Pause** and the volume. **Search** opens a box,
so you can type on your phone instead of on the TV.

- It works only while IPTV Me is on the screen. It can't turn the TV on, and can't control other apps or the home screen.
- **Play/Pause** works for movies, series and live TV. With a TV app before 0.57 live TV can't pause, so the button is off then.
- It can't hold a button down, so the menus that open with a long press need the TV's own remote.
- The volume buttons change the TV's own volume. With [Button Guard](https://github.com/dreed47/button-guard) 0.7 or
  later set to a speaker, they change that speaker.
- Anyone on your home network can use it. To turn it off, use the settings page, under **TV app**.

## Watch on an iPad

The server has a simple page for a browser, made for an iPad: `http://HOST:5110/watch`. It has no settings, so
nothing can change by accident. In Safari, choose **Share** and then **Add to Home Screen** to give it its own icon.

1. Choose your profile.
2. Choose a movie or an episode under **Keep watching**, a series or a movie on your watchlist, or a channel
   under **On now**.

The page and the TV share your place in each movie and episode. Subtitles are on when the file has them in your language.
You can turn them off in the player's menu, and the page remembers that.

**On now** has the profile's favorite channels, from IPTV and from your antenna. The series and movies are the ones on the
profile's watchlist. Change both on the TV: hold **OK** on a channel, or open a title and add it to the watchlist. You can also choose favorite channels
under **Channels** on the settings page. **Keep watching** has movies you have not finished, and every series that the profile started.
To remove one, tap its **✕**. It comes back when you play it again. **Undo** brings it back at once.

What to know:

- One device can watch on this page at a time. TVs don't count.
- It uses one of your provider's streams. When all are in use, it says so, and never cuts off a TV. An antenna channel
  uses one of your HDHomeRun's tuners instead, and takes about ten seconds to start.
- An episode can take from a few seconds to half a minute to start the first time.
- It has no kids profiles. Kids can use the TV app, which has their limits.

## Updates

**On the TV:** when a new version is ready, the menu bar at the top has the button **Update to** with its
number, next to your profile. It shows what changed, and installs only when you choose **Install**. The first time, the TV asks if IPTV Me may
install apps. Some TVs then close the app: open it and choose **Update to** again. The app closes to update; open it again, and **What's new** is in the same place in the menu bar. Kids profiles
don't see these buttons.

The app looks for a new version by itself when you open it, and a few times a day. To look now, choose your profile
in the menu bar: **Check for updates** is at the bottom of the screen with the profiles. A kids profile doesn't show it.

**The settings server:** the settings page says when a new version is ready. The server looks every 6 hours. To look now,
choose **Check all versions** on the settings page, under **System**. It looks for a new IPTV Manager too, so **Update now** (see
below) is there at once, without the 6 hours. Nothing updates by itself.

**What needs an update:** the list **Versions** on the settings page, under **System**, shows the version of the server, of IPTV
Manager, and of the app on each TV, and where to update each one. A TV is in the list after you open IPTV Me 0.59 or
newer on it. An older app shows only while it's open. A TV that doesn't open IPTV Me for 60 days drops out.

Update when nobody is watching.

If you installed with one command, choose **Update now** on the server's main page. It updates the server and
IPTV Manager, and takes 2 to 10 minutes. If the new version doesn't work, the old one comes back. Anyone on
your home network can press it, but it can only install the newest published version. This command does the same:

```bash
sh ~/iptv/update.sh
```

If you set it up another way:

```bash
iptv-me/server/update.sh
```

You can update the server first and the app later. If you update the app first and it needs a newer
server, it tells you on Home. IPTV Manager has its own updates: see its Dashboard.

**Beta versions:** to try new versions before everybody else, open the settings page, choose **System**, and turn on
**Get beta versions**. A beta can have problems, and can stop TV from working until the next version. The switch is for
the TV app and the server. With the one-command install it covers IPTV Manager too, from version 0.8. If you set it up
another way, run `iptv-me/server/update.sh --beta` to get a beta of the server. After you turn the switch off, you keep
the version you have until a newer official one comes.

The TV asks GitHub for the newest version when you open the app, and every six hours while it stays open.
It waits at least 15 minutes between two questions. The server asks a few times a day. They send nothing about you
or your home. See [CHANGELOG.md](CHANGELOG.md) for all versions.

## Build it yourself

For developers. An app that you build has your own signing key, so it can't install the published updates,
and the published app can't replace it until you remove yours.

1. Create `local.properties` (Git ignores it):

   ```properties
   sdk.dir=/path/to/android-sdk
   # Optional: fills in the address on first start
   iptv.server=http://YOUR-SETTINGS-SERVER:5110
   # Optional: test updates from your own server, with /latest and /files/TAG/iptv-me.apk
   # iptv.updates=http://YOUR-TEST-SERVER:5112
   ```

2. Build with Java 21:

   ```bash
   ./gradlew testDebugUnitTest assembleDebug
   ```

`release.sh` makes the published app. It needs the project's signing key, which isn't in this repository.

GitHub counts how often each file of a release is downloaded, and shows only totals. [This page](https://dreed47.github.io/iptv-me/) has the numbers. The apps themselves send no statistics.

## About this project

This is a personal project for my own house, family and friends. You're welcome to use it. I may merge a small pull request now and then, but I don't take feature requests or promise support. If you want more, please fork it and make it yours.

## Credits

This product uses the TMDB API but is not endorsed or certified by TMDB. Streaming data comes
from JustWatch. Game schedules come from ESPN.

IPTV Me is not connected with Netflix, Amazon, Apple, Disney, Hulu, HBO, Paramount, Peacock, PBS, Hallmark, Google, ESPN, SiliconDust
or any sports league. Their names belong to their owners and appear only to describe what the app
shows.

## License

MIT. See [LICENSE](LICENSE).
