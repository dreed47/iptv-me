package io.github.dreed47.iptvme

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

class ConfigTest {
    private val config = parseConfig(
        """{"manager_url":"http://tv.example:5102/","settings":{"default_preset":"BALANCED","fast_seconds":4,
        "balanced_seconds":15,"smooth_seconds":30,"quick_start":true,"quick_start_seconds":3,"catch_up_speed":0.95,
        "retry_seconds":2,"teams":{"nfl":["PIT"]}},
        "channels":[{"number":"9","name":"US: FOX HD","preset":"SMOOTH"},{"number":"3","name":"CBS","preset":null}]}"""
    )

    @Test fun readsConfig() {
        assertEquals("http://tv.example:5102", config.managerUrl)
        assertEquals(Channel("9", "FOX HD", "/auto/v9", Preset.SMOOTH), config.channels[0])
        assertNull(config.channels[1].preset)
        assertEquals(4, config.settings.seconds[Preset.FAST])
        assertEquals(2, config.settings.retrySeconds)
        assertEquals("en", config.settings.language)
        assertEquals("es", parseConfig("""{"manager_url":"http://tv.example","settings":{"language":"es"},"channels":[]}""").settings.language)
    }

    @Test fun tellsWhyThereAreNoChannels() {
        val none = """"manager_url":"","settings":{},"channels":[]"""
        assertEquals(true, parseConfig("{$none}").managerOk)              // an older server doesn't tell
        assertEquals(true, parseConfig("""{$none,"manager_ok":true}""").managerOk)
        assertEquals(false, parseConfig("""{$none,"manager_ok":false}""").managerOk)
        val page = "http://10.0.0.5:5110"
        assertEquals(true, noChannels(true, kids = false, page).startsWith("No channels yet. Search"))
        assertEquals("IPTV Manager doesn't answer. To check its address, open $page and choose Preferences, then System.", noChannels(false, kids = false, page))
        assertEquals("No channels yet. A grown-up can add them: open $page and choose Preferences.", noChannels(true, kids = true, page))
    }

    @Test fun homeExplainsWhatIsNotInUseYet() {
        val all = config.copy(teams = emptyMap(), helps = Help.entries)
        assertEquals(Help.entries, helpsNow(all, listed = false, streaming = false))
        assertEquals(listOf(Help.TEAMS), helpsNow(all, listed = true, streaming = true))
        val nfl = Sport("nfl", "NFL")
        val one = all.withTeam(nfl, "CHI", true)
        assertEquals(listOf("CHI"), one.teams["nfl"])
        assertEquals(listOf(Help.WATCHLIST), helpsNow(one, listed = false, streaming = true))
        assertEquals(listOf(Help.TEAMS), helpsNow(one.withTeam(nfl, "CHI", false), listed = true, streaming = true))
        val none = """"manager_url":"","channels":[]"""
        val empty = parseConfig("""{$none,"settings":{"teams":{"nfl":["DET"]}},"helps":["teams","something new"]}""")
        assertEquals(listOf(Help.TEAMS), empty.helps)
        assertEquals(mapOf("nfl" to listOf("DET")), empty.teams)
        assertEquals(emptyList<Help>(), helpsNow(empty.copy(teams = emptyMap()), listed = false, streaming = false))   // first things first: a channel
        assertEquals(emptyList<Help>(), parseConfig("""{$none,"settings":{}}""").helps)              // an older server
    }

    @Test fun readsTheTeamsOfASport() {
        val json = """{"nfl":{"name":"NFL","teams":{"DET":"Detroit Lions","CHI":"Chicago Bears"}}}"""
        assertEquals(listOf(Team("CHI", "Chicago Bears"), Team("DET", "Detroit Lions")), parseTeams(json, Sport("nfl", "NFL")))
        assertEquals(emptyList<Team>(), parseTeams(json, Sport("nhl", "NHL")))
    }

    @Test fun onlySmoothWaitsForTheFullCushion() {
        val s = config.settings
        assertEquals(3, s.startSeconds(Preset.BALANCED))
        assertEquals(30, s.startSeconds(Preset.SMOOTH))
        assertEquals(15, s.copy(quickStart = false).startSeconds(Preset.BALANCED))
        assertEquals(2, s.copy(seconds = s.seconds + (Preset.FAST to 2)).startSeconds(Preset.FAST))
    }

    @Test fun readsSportsAndKeepsNflForAnOlderServer() {
        val rest = """"manager_url":"http://tv.example","settings":{},"channels":[]"""
        assertEquals(listOf(NFL), parseConfig("{$rest}").sports)
        val c = parseConfig("""{$rest,"sports":[{"key":"nfl","name":"NFL"},{"key":"nba","name":"NBA"}]}""")
        assertEquals(listOf(NFL, Sport("nba", "NBA")), c.sports)
    }

    @Test fun favoritesComeFirstInTheirOwnOrder() {
        val list = listOf("1", "2", "3", "4").map { Channel(it, it, "/$it", favorite = it == "2" || it == "4") }
        assertEquals(listOf("2", "4", "1", "3"), list.favoritesFirst().map { it.key })
        val moved = list.map { if (it.key == "2") it.copy(place = 1) else it }
        assertEquals(listOf("4", "2", "1", "3"), moved.favoritesFirst().map { it.key })
    }

    @Test fun olderServerHasNoFavoriteOrder() {
        val rest = """"manager_url":"http://tv.example","settings":{},"channels":[{"number":"1","name":"A","favorite":true},
            {"number":"2","name":"B"},{"number":"3","name":"C","favorite":true}]"""
        assertEquals(listOf("1", "3"), parseConfig("{$rest}").favorites.map { it.key })
        assertEquals(listOf("3", "1"), parseConfig("""{$rest,"favorites":["3","1"]}""").favorites.map { it.key })
        assertEquals(listOf("3", "1"), parseConfig("""{$rest,"favorites":["3"]}""").favorites.map { it.key })
    }

    @Test fun readsGames() {
        val g = parseGames(
            """{"problem":null,"games":[{"id":"1","title":"Panthers at Steelers","start":"2026-12-27T18:00Z","live":false,
            "mine":true,"teams":["CAR","PIT"],"full":["Carolina Panthers","Pittsburgh Steelers"],"networks":["Fox"],"options":[
            {"label":"Game channel","path":"/api/tv/channels/7/stream","other_game":false},
            {"label":"FOX","path":"/auto/v9","other_game":true}]}]}"""
        )
        assertNull(g.problem)
        assertEquals(Instant.parse("2026-12-27T18:00:00Z"), g.games[0].start)
        assertEquals("Fox", g.games[0].networks)
        assertEquals(listOf("Carolina Panthers", "Pittsburgh Steelers"), g.games[0].teams)
        assertEquals(GameOption("FOX", "/auto/v9", true), g.games[0].options[1])
        assertEquals(emptyList<String>(), g.idle)               // an older settings server has no such list
    }

    @Test fun favoriteTeamsWithNoGameToday() {
        val g = parseGames("""{"problem":null,"games":[],"idle":["Buffalo Bills","Pittsburgh Steelers"]}""")
        assertEquals(listOf("Buffalo Bills", "Pittsburgh Steelers"), g.idle)
    }

    @Test fun antennaAndIptvStaySeparate() {
        val c = parseConfig(
            """{"manager_url":"http://tv.example:5102","settings":{"default_preset":"BALANCED"},
            "channels":[{"number":"8.1","name":"IPTV FOX","preset":null}],
            "antenna":[{"key":"ant:8.1","number":"8.1","name":"FOX","url":"http://box.example:5004/auto/v8.1","preset":null}]}"""
        )
        assertEquals(emptyList<Channel>(), config.antenna)       // an older settings server has no antenna list
        val (antenna, iptv) = c.all
        assertEquals("http://box.example:5004/auto/v8.1", antenna.url(c.managerUrl, 30))
        assertEquals("http://tv.example:5102/auto/v8.1?cushion=30", iptv.url(c.managerUrl, 30))
        assertEquals(Preset.FAST, antenna.preset(c.settings))
        assertEquals(Preset.BALANCED, iptv.preset(c.settings))
        assertEquals(listOf(antenna), c.listOf(antenna))
        val changed = c.withPreset("ant:8.1", Preset.SMOOTH)
        assertEquals(listOf(Preset.SMOOTH, null), changed.all.map { it.preset })
    }

    @Test fun autoUsesWhatTheServerLearned() {
        val c = parseConfig(
            """{"manager_url":"http://tv.example:5102","settings":{"default_preset":"BALANCED"},"channels":[
            {"number":"7","name":"A","preset":null,"auto":{"preset":"SMOOTH","feed":2}},
            {"number":"8","name":"B","preset":"FAST","auto":{"preset":"SMOOTH","feed":1}},
            {"number":"9","name":"C","preset":null}]}"""
        )
        val (learned, chosen, normal) = c.channels
        assertEquals(Preset.SMOOTH, learned.preset(c.settings))
        assertEquals("http://tv.example:5102/auto/v7?cushion=30&backup=2", learned.url(c.managerUrl, 30))
        assertEquals(Preset.FAST, chosen.preset(c.settings))
        assertEquals("http://tv.example:5102/auto/v8?cushion=3", chosen.url(c.managerUrl, 3))
        assertEquals(Preset.BALANCED, normal.preset(c.settings))
        // Back to Auto works at once, and a choice turns off the other feed.
        assertEquals(1, c.withPreset("8", null).channels[1].feed)
        assertEquals(0, c.withPreset("7", Preset.FAST).channels[0].feed)
    }

    @Test fun gradesComeFromTheServer() {
        val c = parseConfig(
            """{"manager_url":"http://tv.example:5102","settings":{"default_preset":"BALANCED"},"channels":[
            {"number":"7","name":"A","grade":{"level":"poor","reason":"26 stops in 1 hour 44 minutes","tip":"Try Auto."}},
            {"number":"8","name":"B","grade":{"level":"good","reason":"No stops in 2 hours","tip":null}},
            {"number":"9","name":"C","grade":null},
            {"number":"10","name":"D"},
            {"number":"11","name":"E","grade":{"level":"later","reason":"?"}}],
            "antenna":[{"key":"ant:8.1","number":"8.1","name":"F","url":"http://tv.example/8","grade":{"level":"fair","reason":"2 stops in 1 hour"}}]}"""
        )
        val lines = c.channels.associate { it.number to it.grade?.line }
        assertEquals("Poor: 26 stops in 1 hour 44 minutes. Try Auto.", lines["7"])
        assertEquals("Good: No stops in 2 hours.", lines["8"])
        assertEquals("Not enough viewing yet for a grade.", lines["9"])
        assertNull(lines["10"])                 // a server before 0.59
        assertNull(lines["11"])                 // a grade from a newer server
        assertEquals(Grade.Level.FAIR, c.antenna[0].grade?.level)
    }

    @Test fun autoSaysWhatItDoes() {
        val c = Channel("7", "A", "/auto/v7")
        assertEquals("Auto: uses Balanced, and changes by itself if this channel keeps stopping.", c.autoHint(Preset.BALANCED))
        assertEquals("Auto: this channel kept stopping, so it uses Smooth.", c.copy(auto = Auto(Preset.SMOOTH, 0)).autoHint(Preset.SMOOTH))
        assertEquals(true, c.copy(auto = Auto(Preset.SMOOTH, 1)).autoHint(Preset.SMOOTH)!!.contains("another feed"))
        assertNull(c.copy(preset = Preset.FAST).autoHint(Preset.FAST))
        assertNull(c.copy(antenna = true).autoHint(Preset.FAST))
        assertNull(c.copy(number = Playing.GAME).autoHint(Preset.SMOOTH))
    }

    @Test fun readsPictures() {
        val c = parseConfig(
            """{"manager_url":"http://tv.example:5102","settings":{"default_preset":"BALANCED"},
            "channels":[{"number":"9","name":"FOX","preset":null,"image":"http://tv.example/9.webp"},{"number":"3","name":"grit","preset":null,"image":null}],
            "antenna":[{"key":"ant:8.1","number":"8.1","name":"WAAA","url":"http://box.example/v8.1","preset":null,"network":"Fox","image":null}]}"""
        )
        assertEquals(listOf(null, "http://tv.example/9.webp", null), c.all.map { it.image })
        assertEquals(listOf("Fox", "F", "G"), c.all.map { it.badge })
    }

    @Test fun gamesTryTheAntennaFirst() {
        val g = parseGames(
            """{"problem":null,"games":[{"id":"1","title":"Panthers at Steelers","start":"2026-12-27T18:00Z","live":true,
            "mine":true,"networks":["Fox"],"options":[{"label":"Game channel","path":"/s/7","other_game":false}],
            "antenna":[{"key":"ant:8.1","number":"8.1","name":"FOX","url":"http://box.example/v8.1","preset":null,"other_game":true}]}]}"""
        ).games[0]
        assertEquals(emptyList<String>(), g.teams)              // an older settings server sends no full names
        val p = Playing.game(g)
        assertEquals(listOf("Antenna 8.1 FOX (may show a different game)", "IPTV: Game channel"), p.options.map { it.note })
        assertEquals("ant:8.1", p.option.channel.key)
        assertEquals("Panthers at Steelers", p.heading)
        assertEquals(true, p.isGame && g.playable)
    }

    @Test fun gameTimesReadLikeSpeech() {
        val zone = ZoneId.of("America/New_York")
        val now = Instant.parse("2026-12-27T02:00:00Z")          // Saturday evening in New York
        fun at(s: String) = gameTime(Instant.parse(s), now, zone)
        assertEquals("Today 11:00 PM", at("2026-12-27T04:00:00Z"))
        assertEquals("Tomorrow 1:00 PM", at("2026-12-27T18:00:00Z"))
        assertEquals("Mon 8:15 PM", at("2026-12-29T01:15:00Z"))
        assertEquals("Jan 9 1:00 PM", at("2027-01-09T18:00:00Z"))
    }

    @Test fun shortAddressesAreFilledIn() {
        assertEquals("http://10.0.0.5:5110", fullAddress(" 10.0.0.5 "))
        assertEquals("http://10.0.0.5:8080", fullAddress("10.0.0.5:8080/"))
        assertEquals("https://tv.example", fullAddress("https://tv.example"))
        assertEquals("", fullAddress(" "))
    }

    @Test fun `text size and titles like this one are optional`() {
        val old = parseConfig("""{"manager_url":"http://tv.example","settings":{},"channels":[]}""")
        assertEquals(1f to false, old.textScale to old.like)
        val new = parseConfig("""{"manager_url":"http://tv.example","settings":{},"channels":[],"text":"xlarge","like":true}""")
        assertEquals(1.3f to true, new.textScale to new.like)
        assertEquals(1f, textScale("something newer"))
    }

    @Test fun `cast on live TV and the page on the phone are optional`() {
        val old = parseConfig("""{"manager_url":"http://tv.example","settings":{},"channels":[]}""")
        assertEquals(false to false, old.liveCast to old.playing)
        val new = parseConfig("""{"manager_url":"http://tv.example","settings":{},"channels":[],"live_cast":true,"playing":true}""")
        assertEquals(true to true, new.liveCast to new.playing)
    }
}
