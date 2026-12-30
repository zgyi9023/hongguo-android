// SPDX-License-Identifier: GPL-3.0-only
package com.hongguo.android

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hongguo.account.AccountViewModel
import com.hongguo.account.protocol.RelatedWork
import com.hongguo.account.protocol.RelatedWorks
import com.hongguo.account.protocol.SeasonChoice
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Season browsing (TV/car/phone unified rule): tapping a season only loads and
 * shows that season's episodes; playback switches only when an episode is tapped.
 */
internal class SeasonBrowseState(
    private val model: HongguoViewModel,
    private val scope: kotlinx.coroutines.CoroutineScope,
) {
    var work by mutableStateOf<RelatedWork?>(null)
        private set
    var detail by mutableStateOf<DramaDetail?>(null)
        private set
    var loading by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    private var job: Job? = null

    fun browse(target: RelatedWork) {
        if (work?.series?.id == target.series.id && detail != null) return
        work = target
        detail = null
        error = null
        loading = true
        job?.cancel()
        job = scope.launch {
            try {
                val loaded = model.seasonDetail(target)
                if (work?.series?.id == target.series.id) detail = loaded
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (work?.series?.id == target.series.id) error = "这一季加载失败，再点一次重试"
            } finally {
                if (work?.series?.id == target.series.id) loading = false
            }
        }
    }

    fun clear() {
        job?.cancel()
        work = null
        detail = null
        error = null
        loading = false
    }
}

@Composable
internal fun rememberSeasonBrowse(model: HongguoViewModel, key: String): SeasonBrowseState {
    val scope = rememberCoroutineScope()
    return remember(key) { SeasonBrowseState(model, scope) }
}

@Composable
internal fun SeasonSelector(
    detail: DramaDetail,
    state: HongguoUiState,
    accountModel: AccountViewModel,
    dark: Boolean = true,
    browsingId: String? = null,
    onCurrent: (() -> Unit)? = null,
    largeTouch: Boolean = false,
    onPlay: (RelatedWork) -> Unit,
) {
    if (state.detail?.id != detail.id) return
    SeasonRow(detail.id, rememberSeasonChoices(state), accountModel, dark, browsingId, onCurrent, largeTouch, onPlay)
}

@Composable
internal fun rememberSeasonChoices(state: HongguoUiState): List<SeasonChoice> {
    val detail = state.detail ?: return emptyList()
    if (state.offlinePlayback || state.related.isEmpty()) return emptyList()
    return remember(detail.id, detail.title, state.related) {
        RelatedWorks.seasonChoices(detail.id, detail.title, state.related)
    }
}

/** Keep the current season visible when a long series opens, including in the narrow TV panel. */
@Composable
internal fun SeasonRow(
    seriesId: String,
    choices: List<SeasonChoice>,
    accountModel: AccountViewModel,
    dark: Boolean = true,
    browsingId: String? = null,
    onCurrent: (() -> Unit)? = null,
    largeTouch: Boolean = false,
    onPlay: (RelatedWork) -> Unit,
) {
    if (choices.isEmpty()) return
    key(seriesId) {
        val current = choices.indexOfFirst { it.work == null }
        val scroll = rememberLazyListState(initialFirstVisibleItemIndex = (current - 1).coerceAtLeast(0))
        LazyRow(Modifier.fillMaxWidth().testTag("season_selector"), state = scroll,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(choices, key = { it.number }) { choice ->
                val work = choice.work
                if (work != null && work.upcoming) {
                    UpcomingSeason(choice.number, work, accountModel, dark, largeTouch)
                } else {
                    SeasonButton(
                        choice.number, dark, current = work == null,
                        browsing = work != null && work.series.id == browsingId,
                        onCurrent = onCurrent,
                        largeTouch = largeTouch,
                    ) {
                        if (work != null) onPlay(work)
                    }
                }
            }
        }
    }
}

@Composable
private fun UpcomingSeason(number: Int, work: RelatedWork, accountModel: AccountViewModel, dark: Boolean, largeTouch: Boolean = false) {
    val account by accountModel.reservationState.collectAsStateWithLifecycle()
    val local by accountModel.localState.collectAsStateWithLifecycle()
    val id = work.series.id
    val action = account.reservationAction(id, account.reservationCard(id),
        accountModel.sessionKey, accountModel.ownerKey, local.ready)
    var confirming by remember(id, action) { mutableStateOf(false) }
    if (confirming) {
        ReservationConfirmation(action, accountModel, work.series.title, work, "season_reserve_confirm") {
            confirming = false
        }
    }
    SeasonButton(number, dark, action = action, release = work.releaseText.ifBlank { "待上线" }, largeTouch = largeTouch) {
        confirming = true
    }
}

@Composable
private fun SeasonButton(
    number: Int,
    dark: Boolean,
    current: Boolean = false,
    browsing: Boolean = false,
    onCurrent: (() -> Unit)? = null,
    action: ReservationAction? = null,
    release: String = "",
    largeTouch: Boolean = false,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(12.dp)
    val background = when {
        current -> Orange
        browsing -> Orange.copy(alpha = .22f)
        dark -> Color.White.copy(alpha = .10f)
        else -> CardSurface
    }
    val text = when {
        current -> OnOrange
        browsing -> if (dark) PlayerOverlayAccent else AccentInk
        dark -> Color.White
        else -> Ink
    }
    // With onCurrent (TV browse mode) the playing season stays focusable so the
    // user can return the episode grid to it; phone keeps it inert.
    val click = if (current && onCurrent == null) Modifier else Modifier.focusProperties { canFocus = action?.enabled != false }
        .reservationFocus(shape)
        .clickable(enabled = action?.enabled != false, role = Role.Button,
            onClickLabel = action?.label ?: if (current) "回到第${number}季" else "浏览第${number}季",
            onClick = { if (current) onCurrent?.invoke() else onClick() })
    Row(
        Modifier.testTag("season_$number").clip(shape).background(background)
            .then(if (browsing) Modifier.border(1.5.dp, Orange, shape) else Modifier)
            .semantics(mergeDescendants = true) { selected = current }
            .then(click).heightIn(min = if (largeTouch) 56.dp else 46.dp).padding(horizontal = if (largeTouch) 18.dp else 14.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        Text("第${number}季", fontSize = if (largeTouch) 16.sp else 14.sp, color = text,
            fontWeight = if (current) FontWeight.Bold else FontWeight.Medium, maxLines = 1)
        if (action != null) {
            Column {
                Text(if (action.reserved && !action.busy) "已预约" else action.label,
                    fontWeight = FontWeight.SemiBold, color = if (dark) PlayerOverlayAccent else AccentInk,
                    fontSize = 12.sp, lineHeight = 16.sp, maxLines = 1)
                Text(release, color = if (dark) Color.White.copy(alpha = .72f) else Muted,
                    fontSize = 11.sp, lineHeight = 15.sp, maxLines = 1)
            }
        }
    }
}
