package dev.wahha.wtube.ui.feed

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.wahha.wtube.R
import dev.wahha.wtube.data.FeedCache
import dev.wahha.wtube.data.Item
import dev.wahha.wtube.data.ItemsPage
import dev.wahha.wtube.data.PlaylistItem
import dev.wahha.wtube.data.innertube.Actions
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.wahha.wtube.data.account.Account
import dev.wahha.wtube.data.account.Session
import dev.wahha.wtube.data.account.SessionExpiredException
import dev.wahha.wtube.data.innertube.Feeds
import dev.wahha.wtube.ui.account.ExpiredBanner
import dev.wahha.wtube.ui.components.ErrorState
import dev.wahha.wtube.ui.components.FeedGrid
import dev.wahha.wtube.ui.components.FeedSkeleton
import dev.wahha.wtube.ui.components.FreshAtTopEffect
import dev.wahha.wtube.ui.components.ItemView
import dev.wahha.wtube.ui.components.ListFooter
import dev.wahha.wtube.ui.components.LoadMoreEffect
import dev.wahha.wtube.ui.components.LocalBottomInset
import dev.wahha.wtube.ui.components.MessageState
import dev.wahha.wtube.ui.components.PageHeader
import dev.wahha.wtube.ui.components.PagedList
import dev.wahha.wtube.ui.components.fullRow
import dev.wahha.wtube.ui.components.staleStrip
import dev.wahha.wtube.ui.components.systemBottom
import dev.wahha.wtube.ui.components.systemTop
import dev.wahha.wtube.ui.icon.History
import dev.wahha.wtube.ui.icon.WIcons
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

class FeedViewModel(browseId: String) : ViewModel() {
    private var owner by mutableStateOf<Session?>(null)
    fun isCurrent(session: Session?): Boolean = owner === session?.takeUnless { it.expired }
    val list = PagedList(viewModelScope, Item::url, cache = { FeedCache.account(browseId).takeIf { owner === Account.active } }) { page ->
        val requestOwner = owner ?: throw SessionExpiredException()
        if (browseId == Feeds.PLAYLISTS) {
            Feeds.playlists(page, owner = requestOwner).let { ItemsPage(it.items.map(::withNewName), it.next) }
        } else {
            Feeds.feed(browseId, page, owner = requestOwner)
        }
    }

    private fun withNewName(item: Item) = if (item is PlaylistItem) Actions.withNewName(item) else item

    init {
        viewModelScope.launch {
            Account.session.collect { session ->
                val current = session?.takeUnless { it.expired }
                if (owner !== current) {
                    owner = current
                    list.clear()
                    if (current != null) list.refresh()
                }
            }
        }
        if (browseId == Feeds.PLAYLISTS) {
            viewModelScope.launch { Actions.playlistsChanged.drop(1).collect { if (owner != null) list.refresh() } }
            viewModelScope.launch { Actions.renamedPlaylists.drop(1).collect { list.change { items -> items.map(::withNewName) } } }
        }
    }
}

/** One of the account's lists that has no screen of its own: YouTube history, all channels, playlists. */
@Composable
fun FeedScreen(browseId: String) {
    val vm: FeedViewModel = viewModel(key = browseId) { FeedViewModel(browseId) }
    val list = vm.list
    val session by Account.session.collectAsStateWithLifecycle()
    val listState = rememberLazyGridState()
    LoadMoreEffect(listState) { list.loadMore() }
    FreshAtTopEffect(list, listState)
    val title = when (browseId) {
        Feeds.HISTORY -> R.string.library_youtube_history
        Feeds.CHANNELS -> R.string.subscriptions_channels_all
        Feeds.PLAYLISTS -> R.string.library_playlists
        else -> R.string.app_name
    }

    FeedGrid(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            top = systemTop(),
            bottom = systemBottom() + LocalBottomInset.current,
        ),
    ) {
        fullRow(key = "header") {
            PageHeader(stringResource(title))
        }
        fullRow(key = "expired") { ExpiredBanner(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) }
        when {
            !vm.isCurrent(session) -> fullRow(key = "switching") { FeedSkeleton(compact = true) }
            session?.expired != false -> fullRow(key = "signed_out") { MessageState(WIcons.History, stringResource(R.string.account_sign_in)) }
            list.initialLoading -> fullRow(key = "skeleton") { FeedSkeleton(compact = true) }
            list.items.isEmpty() && list.error != null -> fullRow(key = "error") { ErrorState(list.error!!, list::retry) }
            list.items.isEmpty() && list.endReached -> fullRow(key = "empty") { MessageState(WIcons.History, stringResource(R.string.feed_empty)) }
            else -> {
                staleStrip(list)
                items(list.items, key = { it.url }) { ItemView(it, compact = true) }
                fullRow(key = "footer") { ListFooter(list.loading, list.pageError, list::retry, list.needsMore) }
            }
        }
    }
}
