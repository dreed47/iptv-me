# Changelog

The newest version comes first. The app and the settings server share one version number.
The notes of each version appear on the TV and on the settings page, so they are written for viewers.

## 0.59

- Each channel has a grade: Good, Fair or Poor, from how often it stopped while you watched it in the last two weeks. Recent days count more, so a channel that was fixed gets a better grade.
- To see the grade on the TV, press OK on a channel that plays and select More. It tells you when more buffering won't help.
- In the channel lists on the TV, a red Poor mark warns you about a channel that keeps stopping.
- The settings page shows the grades in the list of channels. When most channels stop, it tells you to check your internet.
- The settings page now lists the version of each part: the two servers and the app on each TV. Each line tells you where to update that part. Check all versions looks for new ones.
- The settings page is easier to read. TV app, which was Playback, has the everyday choices. System, which was Sources, has the versions, the beta switch, the addresses, and Troubleshooting.
- On the TV, Check for updates moved from the end of Home to the screen with the profiles. Choose your profile in the menu bar to get there.
- The settings page can find your HDHomeRun, the small box for antenna channels, so you don't have to know its address. It also explains what you need, and shows how many channels and tuners you have.

## 0.58

- When your provider refuses a subscription, for example because it ran out, the main page and the settings page now say so. If you have a second subscription from the same provider, TV plays on that one in the meantime. This needs IPTV Manager 0.11.

## 0.57

- You can pause live TV, on IPTV and antenna channels. Press Play/Pause, or press OK and select More, then Pause. Press Play/Pause again to go on where you stopped.
- After a pause, Left goes back 10 seconds and Right skips ahead 30 seconds. To catch up, press OK and select Go to live.
- A pause can last up to 30 minutes, or less when the TV has little free space. After that, Play shows what was saved and then goes to live. Changing the channel deletes what was saved.
- Play or pause in the phone remote works for live TV too.

## 0.56

- New picture mode: Auto. When an IPTV channel keeps stopping, Auto holds more of it ready the next time you open it. If it still stops, Auto tries another feed of that channel, which needs IPTV Manager 0.10. After two weeks without trouble, the channel goes back to normal.
- Every IPTV channel without a picture mode of its own is now on Auto. If you chose Fast, Balanced or Smooth for a channel, your choice stays. To change it, press OK while you watch, then select More.
- The settings page lists the channels that Auto changed. Select Forget to make Auto start over on one.

## 0.55

- Check for updates on the settings page now looks for a new version of IPTV Manager too. If there is one, you can update at once and no longer wait for the next check.
- Searching for the same words twice from your phone no longer leaves the TV with an empty page.

## 0.54

- New button: Check for updates. On the TV, it's at the end of Home. For the server, it's at the end of the settings page. It looks at once, and tells you if you have the newest version or if GitHub didn't answer.

## 0.53

- Games is now called Sports, and it comes right after Live TV in the menu. It starts with the next games of your teams, from every sport. The sports are below them.
- Movies and Series now also show your watchlist and what's popular on the streaming services.
- Pages open by themselves as you move along the menu. Press Down to go into the page. Search still opens with OK.
- A button on your remote can open a profile, and each profile can have its own button. This needs Button Guard 0.8.
- The button "My team" is now called "Your teams", like the rest of the app. When no game is on, it opens the Sports page at your next game. Buttons that you set up before keep working.

## 0.52

- The remote on your phone no longer needs scrolling. Tap Remote at the bottom of the page, and it slides up. To close it, swipe it down, tap outside it or use your phone's Back.
- Play or pause on the remote is off when what's on can't pause, such as live TV.

## 0.51

- Your phone is now a remote for IPTV Me. Open the page for your phone, and look under Watch here. Open IPTV Me on the TV first. With more than one TV on, choose which one.
- It has the arrows, OK, Back, Play/Pause and the volume. Search lets you type on your phone instead of on the TV.
- The volume buttons change the TV. If Button Guard controls a Sonos speaker on that TV, they change the speaker. That needs Button Guard 0.7.
- It works only inside IPTV Me. It can't turn the TV on or control other apps.
- To turn it off, use the settings page: Playback, then Remote.

## 0.50

- Search finds games. Type a city, a team or both, such as "pittsburgh steelers", and a Games row shows what is on now and what comes up. Press OK to watch a game that is on, or to open a later one on the Games page. Kids profiles don't have it, the same as the Games page.
- Search waits until you stop typing, then looks once. Before, every letter started a new search, and a lot of them together could stop what the TVs were playing.
- If you installed both apps with one command, this comes with IPTV Manager 0.9, which also keeps searches from getting in the way of live TV. The Update now button gets both.

## 0.49

- On the page for your phone, the Watch button is now Watch here, and says what you find there: your favorite channels, and the series and movies on your watchlist.
- On the same page, tap what a TV is playing to see who is in it. With two TVs on, each one opens its own cast.
- Cast is now above Watch here. Its page starts with the box to look up any show, movie or actor, above the cast of what is playing.
- Movies on your watchlist now show on the Watch page too. Before, only series did.

## 0.48

- New switch on the settings page: Playback, then Get beta versions. With it on, you get new versions before everybody else. It's off unless you turn it on, because a beta can have problems.
- If you installed both apps with one command, this needs IPTV Manager 0.8. The Update now button gets both.

## 0.47

- Small changes behind the scenes. Nothing looks or works differently.

## 0.46

- New screensaver: after five minutes without a button press, the app shows pictures from your movies and series, with the time and your team's next game. It never starts while something plays, and any button closes it.
- A kids profile sees only its own movies and series there.
- After 30 minutes of the screensaver, the TV may go to sleep.
- To turn it off, open the settings page and choose Playback, then Screensaver.

## 0.45

- After an update, What's new is now in the menu bar at the top, where the Update button was. It goes away when you have read it.
- If you use IPTV Manager, update it to 0.6 too. It fixes live TV that could freeze for a moment. The Update now button on the server's main page updates both.

## 0.44

- Installed with the one command? The server's main page now shows Update now when there is a new version. One press updates both apps. Your settings stay.
- If a new version doesn't work, the old one comes back, and the page tells you.
- To get the button, run the install command from the IPTV Manager page on GitHub one more time.
- The TV app now shows Update in the menu bar at the top, and looks for a new version when you open it.

## 0.43

- Remove a title from Continue watching: hold OK on it, then choose Remove from this row. It comes back when you play it again, or when a series you caught up on gets a new episode.
- The menu in movies and episodes now has More. It shows how much is loaded ahead and how often the picture stopped. Restart stream opens it again at the same place.
- Give each TV its own name, such as Living room. While the TV plays something, open Cast on the server's page and choose Rename this TV.
- Your favorite antenna channels now play on the Watch page too, on a phone, tablet or computer.
- Update the server before the TV app. Removing titles needs the new server.

## 0.42

- The server's address now opens a page with four big buttons: **Watch**, **Cast**, **Preferences** and **Server**. It also shows what is playing on your TVs. The settings are behind **Preferences**. An icon you already have on your phone opens the new page.
- To put it on a phone, open the address there. On an iPhone, choose **Share**, then **Add to Home Screen**. On Android, open the **⋮** menu, then choose **Add to Home screen**. The page shows this tip on a phone or tablet until you close it.
- **Server** opens IPTV Manager, and its menu now has a link back to IPTV Me.

## 0.41

- The TV app now finds your IPTV Me server by itself. Press OK on the server it shows. You can still type the address.
- The settings page can find IPTV Manager for you. Open **Sources** and select **Find it for me**.

## 0.40

- The settings server now has the TV app at a short address, such as `192.168.1.50:5110/tv`. Type it in the **Downloader** app on the TV to install IPTV Me without a computer.
- You can now turn on the rows with what's popular on Netflix, Prime Video and others from the settings page. Open **Playback**, find **Streaming rows**, and follow the steps to get a free key.
- Choose your favorite teams on the TV: open **Games**, pick a sport, then **Choose your teams**. The settings page still works too.
- Home now explains the watchlist, your teams and the streaming rows until you use them. **Hide this** removes a block for your profile, on every TV.

## 0.39

- The page of a series shows how many episodes each season has. When some are not there, you see how many, such as **(8 of 10)**, and whether they are missing or haven't aired yet. The full count needs a TMDB key on the settings server.

## 0.38

- It is easier to see where you are. The white button is always the one you are pointing at, and no other button is filled in. The page you are on has a blue line under its name, and a setting you chose has a check mark. Both stay put when you move.

## 0.37

- Channels you find and add from **Search** now show their own logo, instead of a letter. For channels you added earlier, it can take a few hours to appear. Needs a current IPTV Manager.

## 0.36

- A new profile without channels gets a **Search for a channel** button on Home and under **Live TV**, instead of an empty page.
- If IPTV Manager doesn't answer, the empty page now says so.

## 0.35

- Channels you add from **Search** now have listings: what is on now and next, and a row in the guide. The first time, they take a minute or two to appear.
- An added channel that has no listings anywhere says **No guide**. It still plays.

## 0.34

- **Search** now finds every channel your provider has, under **More channels**. Press OK to watch one.
- Hold OK on a found channel to add it to your own channels. Hold OK on it again to take it off. Other profiles don't see it.
- An added channel keeps working when your provider gives it another number.

## 0.33

- A series now shows when each episode aired, such as **Thu, Dec 10, 2026**, and the date of its latest episode at the top.

## 0.32

- The player's time bar now shows the time left on the right, such as **-1:23:45**, instead of the total length.

## 0.31

- **Keep watching** on the Watch page now includes movies you started on the TV. Tap one to pick up where you left off.

## 0.30

- The **Watch** page now shows the picture of every kind of live channel on an iPad. Some channels had only sound.

## 0.29

- The **Watch** page for an iPad is shorter and all yours. **On now** has only your favorite channels, and the series are only the ones on your watchlist. **Keep watching** still has every series that you started.

## 0.28

- Watch on an **iPad**: open the new **Watch** page in its browser. Choose your profile, and continue a series where you stopped on the TV. The TV also knows where you stopped on the iPad.
- **Watch** has your watchlist, all series in the library, and live channels: your favorites, and the ones that you choose under **Channels** on the settings page.
- Subtitles are on when an episode has them in your language. One device can use the page at a time, and it never cuts off a TV.

## 0.27

- Spare buttons on your remote can now open **Guide**, **My team**, **Search** or **Keep watching** from anywhere. You choose the buttons in the Button Guard app.
- **My team** plays your favorite team's live game. When no game is on, it tells you when the next one starts.
- **Keep watching** picks up the movie or episode that you watched last, right where you stopped.

## 0.26

- A series you watch gets a **NEW** badge when a new episode arrives. The badge stays until you watch the episode or mark it as watched. Each profile has its own.
- The series also moves to the front of **Continue watching**, even when you had seen every episode.
- The settings page opens on **Cast**, which is what you want most often on a phone.

## 0.25

- **Cast** works on live TV too. Press **OK** while you watch a channel and choose **Cast**. The show keeps playing, with sound, while you look.
- The settings page on your phone has a **Cast** page. It shows who is in what the TV plays right now. Tap a face to see what else they were in. When two TVs play, you choose one.
- The **Cast** page also has a search box for any show, movie or actor, even when you watch something outside this app.

## 0.24

- Hold **Back** on the remote to open an empty search page from anywhere, even while you watch. What plays stops, and keeps its place if it's a movie or an episode.
- **More like this** on the page of a movie or series shows similar titles that you can watch.
- **Because you watched** on Home suggests titles like the last one you finished. Each profile has its own.
- Episodes have a short description in the list, and their real names more often.
- Text can be larger. On the settings page, open **Profiles**, choose the picture of a profile, and set **Text size on the TV** to **Large** or **Extra large**.

## 0.23

- Press the mic button on the remote to open an empty search page from almost anywhere in the app. Then hold the mic and say what you're looking for. While something plays, the mic button leaves your show alone.

## 0.22

- "What else was she in?" While you watch a movie or series, press OK and choose **Cast**. Your show pauses, and you see the faces, the names and who they play. An episode shows its guest stars too.
- Choose a person to see what else they were in, best known first. A title with a play sign is one you can open, watch or put on your watchlist right there. Press Back to return to your show where you left it.
- Movies, series and episodes have a **Cast** button on their own page too.
- Search is more forgiving. "And" finds "&", small words such as "the" don't matter, and one wrong or missing word in a longer name is fine.

## 0.21

- Home, Movies and Series tell you about the title or channel you stop on: a picture, the rating and a short plot, or what's on now, how much is left and what's next.
- Search is one page now. Choose the magnifying glass in the menu bar and type part of a name. It finds channels, shows on now or later today, movies and series. It also finds a title when a letter or two is wrong.
- The channels on Home are smaller, because the details are above them now.

## 0.20

- While you watch a channel, press Left for a list of channels over the picture: what's on now, and what's next. The channel keeps playing while you look.
- The menu in a channel is simpler. It shows what's on, with Fast, Balanced, Smooth and Restart stream under **More**.
- The menu in movies and series has the same new look.

## 0.19

- A menu bar at the top of every main page shows where you are.
- Live TV has everything in one place: antenna and IPTV, as channels or as a guide. It remembers what you chose.
- Homes with only an antenna, or only IPTV, no longer see buttons for the other one.
- To switch profiles, choose your name at the top right.
- Back always goes to the menu bar at the top before it offers to close the app.
- Hold OK on a channel in the guide to make it a favorite. A new favorite is selected right away, here and in the channels.
- Two small pictures above the channels switch between large and small blocks.

## 0.18

- The TV app tells you when a new version is ready, shows what changed, and installs it when you say so.
- The settings page tells you when the server has a new version.
- One command updates the server: `server/update.sh`.

## 0.17

- Put your favorite channels in your own order, on the TV or on your phone.
- Games finds the station that has your game more often.

Versions before 0.18 were not published as releases.
