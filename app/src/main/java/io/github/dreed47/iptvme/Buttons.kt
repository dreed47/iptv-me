package io.github.dreed47.iptvme

import java.time.Instant

/**
 * What a button on the remote can do from anywhere on the TV. Another app, such as Button Guard, finds these in the
 * manifest as activities with the action io.github.dreed47.buttonguard.ACTION, and starts the one that the viewer chose.
 * To add one, add it here and there, under the same [alias].
 */
enum class ButtonAction(val alias: String) {
    GUIDE("ButtonGuide"), TEAM("ButtonTeam"), SEARCH("ButtonSearch"), RESUME("ButtonKeepWatching");

    companion object {
        fun of(className: String?) = entries.find { it.alias == className?.substringAfterLast('.') }
    }
}

/** One press of a button. A second press for the same thing is a new one. A search can bring its [words] along. */
class ButtonPress(val action: ButtonAction, val words: String = "")

data class TeamGame(val sport: Sport, val game: Game) {
    val key get() = "g:${sport.key}:${game.id}"
}

/**
 * The game to show for the viewer's teams: one that is on now, or else the next one. When two are on, it's the one after
 * the game titled [playing], so another press switches between them.
 */
fun teamGame(found: List<Pair<Sport, Games>>, playing: String?, now: Instant): TeamGame? {
    val mine = found.flatMap { (sport, games) -> games.games.filter { it.mine }.map { TeamGame(sport, it) } }
    val on = mine.filter { it.game.live }
    val watchable = on.filter { it.game.playable }
    if (watchable.isNotEmpty()) return watchable[(watchable.indexOfFirst { it.game.title == playing } + 1) % watchable.size]
    return on.firstOrNull() ?: mine.filter { it.game.start > now }.minByOrNull { it.game.start }
}

/** The movie or series to carry on with: the last one watched. A series that was seen to its end has nothing left. */
fun toResume(movies: List<Movie>, series: List<Series>): Title? =
    continueWatching(movies, series).firstOrNull { it !is Series || it.next != null }
