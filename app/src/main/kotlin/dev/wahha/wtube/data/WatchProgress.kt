package dev.wahha.wtube.data

import android.util.Log
import dev.wahha.wtube.data.account.Account
import dev.wahha.wtube.data.account.Session
import dev.wahha.wtube.data.innertube.ResumeMark
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update

/** Where the account stopped in a video on any device, as YouTube's lists said at [seenAt]. */
data class AccountPosition(val positionMs: Long, val finished: Boolean, val seenAt: Long, val durationMs: Long = 0)

/**
 * How far each video was watched, here and on the account's other devices. The phone's own place comes
 * from [History]; the account's from the lists it loads (home, subscriptions, history, playlists), which
 * mark started videos. The account wins only when it is further than the phone (a video left on another device) or finished; see [accountWins].
 * The account's places live only as long as the process: every list loads them afresh.
 */
object WatchProgress {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private data class Marks(val owner: Session?, val positions: Map<String, AccountPosition> = emptyMap())
    private val accountState = MutableStateFlow(Marks(null))

    init {
        Account.session.onEach {
            accountState.update { old -> if (old.owner === Account.active) old else Marks(null) }
        }.launchIn(scope)
    }

    /** Watched share 0..1 of each started video, for the bars on thumbnails. */
    val fractions: StateFlow<Map<String, Float>> =
        combine(History.entries, accountState, Account.session) { entries, marks, session ->
            val account = marks.positions.takeIf { session === marks.owner }.orEmpty()
            val result = HashMap<String, Float>()
            for (entry in entries) {
                val duration = entry.video.duration * 1000L
                val fraction = when {
                    entry.positionMs > 0 && duration > 0 -> entry.positionMs.toFloat() / duration
                    entry.finished -> 1f
                    else -> 0f
                }
                if (fraction > 0f) result[entry.video.id] = fraction.coerceIn(0f, 1f)
            }
            val byId = if (session != null && account.isNotEmpty()) entries.associateBy { it.video.id } else emptyMap()
            if (session != null) for ((id, position) in account) {
                val local = byId[id]
                if (!accountWins(local, position)) continue
                val duration = local?.video?.duration?.times(1000L) ?: position.durationMs
                result[id] = if (position.finished) 1f else if (duration > 0) (position.positionMs.toFloat() / duration).coerceIn(0f, 1f) else continue
            }
            result
        }.stateIn(scope, SharingStarted.Eagerly, emptyMap())

    /** The videos that count as watched; changes only when one crosses the line, not with every saved position. */
    val watched: StateFlow<Set<String>> =
        fractions.map(Recommendations::watchedIds).distinctUntilChanged().stateIn(scope, SharingStarted.Eagerly, emptySet())

    /** Takes in the marks of a list the account loaded; [items] give the videos' lengths. */
    fun record(owner: Session?, marks: Map<String, ResumeMark>, items: List<Item>) {
        if (owner == null || owner !== Account.active || marks.isEmpty()) return
        val now = System.currentTimeMillis()
        val lengths = items.filterIsInstance<VideoItem>().associate { it.id to it.duration * 1000L }
        val found = marks.mapNotNull { (id, mark) ->
            val duration = lengths[id] ?: 0
            val positionMs = when {
                mark.startSeconds > 0 -> mark.startSeconds * 1000L
                duration > 0 -> duration * mark.percent / 100
                else -> return@mapNotNull null
            }
            // YouTube starts a video it counts as watched over, and its bar is then full.
            val finished = mark.percent >= FINISHED_PERCENT || duration > 0 && positionMs > duration - FINISHED_TAIL_MS
            id to AccountPosition(if (finished) 0 else positionMs, finished, now, duration)
        }.toMap()
        Log.i("WatchProgress", "Account marks: ${found.size} of ${items.size} items")
        accountState.update { old ->
            if (owner !== Account.active) return@update old
            val previous = old.positions.takeIf { owner === old.owner }.orEmpty()
            Marks(owner, ((previous - found.keys) + found).entries.toList().takeLast(3000).associate { it.toPair() })
        }
    }

    /**
     * Where to start [id]: the account's place when it is further than the phone's (another device watched on),
     * else the phone's; 0 from the start.
     */
    fun resumeMs(id: String): Long {
        val local = History.entryOf(id)
        val account = accountState.value.takeIf { it.owner === Account.active }?.positions?.get(id)
        if (account != null && accountWins(local, account)) return account.positionMs
        return local?.positionMs ?: 0
    }

    /**
     * YouTube gives no time for a mark, only when we loaded it ([AccountPosition.seenAt]), so "newer" cannot be
     * told. The account wins when the phone has no place, when it went [LEAD_MS] further, or when it finished
     * a video the phone has not and the phone's place is older than the load.
     */
    internal fun accountWins(local: HistoryEntry?, account: AccountPosition): Boolean = when {
        local == null -> true
        account.finished -> !local.finished && local.savedAt() < account.seenAt
        else -> account.positionMs > local.positionMs + LEAD_MS
    }

    // Opening a video moves watchedAt but not the place in it; entries from before 0.12 have no time and lose.
    private fun HistoryEntry.savedAt() = positionAt

    private const val LEAD_MS = 30_000L
    private const val FINISHED_PERCENT = 95
    private const val FINISHED_TAIL_MS = 15_000L
}
