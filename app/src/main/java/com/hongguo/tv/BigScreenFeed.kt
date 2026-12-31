// SPDX-License-Identifier: GPL-3.0-only
package com.hongguo.tv

import android.view.KeyEvent as AndroidKeyEvent
import android.view.ViewGroup
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.hongguo.android.*
import kotlinx.coroutines.launch

/**
 * Big-screen (TV + car) swipe feed home: vertical video full-height in the centre,
 * info in the left black bar, big actions in the right black bar.
 * One decoder at a time via [tvPreview]; neighbours are cover images only.
 * Remote: ↑/↓ (or media/channel keys) switch drama, OK enters full playback,
 * → focuses the action column (↑/↓ then move between buttons, ← returns),
 * Menu opens episode selection, media play/pause toggles pause.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
internal fun BigScreenFeedHome(state: HongguoUiState, model: HongguoViewModel, entryFocus: FocusRequester) {
    val carMode = LocalCarMode.current
    val feed = state.home
    val items = feed.items
    val scope = rememberCoroutineScope()
    var savedPage by rememberSaveable(state.homeFeed) { mutableIntStateOf(0) }
    val pager = rememberPagerState(
        initialPage = savedPage.coerceIn(0, (items.size - 1).coerceAtLeast(0)),
        pageCount = { items.size },
    )
    val page = pager.currentPage.coerceIn(0, (items.size - 1).coerceAtLeast(0))
    val card = items.getOrNull(page)
    var commentsFor by rememberSaveable { mutableStateOf<String?>(null) }
    var retry by remember(card?.id) { mutableIntStateOf(0) }
    var actionsFocused by remember { mutableStateOf(false) }
    val feedFocus = remember { FocusRequester() }
    val firstActionFocus = remember { FocusRequester() }

    val preview = tvPreview(
        card = card.takeIf { state.selectedCard == null && !state.playerOpen },
        model = model,
        retry = retry,
        startMuted = !carMode,
        debounceMs = if (carMode) 150 else 300,
    )

    LaunchedEffect(pager.settledPage) { savedPage = pager.settledPage }
    LaunchedEffect(page, items.size, feed.hasMore, feed.error) {
        if (items.isNotEmpty() && page >= items.size - 4 && feed.hasMore && feed.error == null) model.loadMoreHome()
    }
    LaunchedEffect(Unit) {
        withFrameNanos { }
        if (!carMode) runCatching { feedFocus.requestFocus() }
    }

    fun goTo(target: Int) {
        if (items.isEmpty()) return
        val clamped = target.coerceIn(0, items.lastIndex)
        if (clamped != page) scope.launch { pager.animateScrollToPage(clamped) }
    }
    fun next() = goTo(page + 1)
    fun previous() = goTo(page - 1)

    // Episode 1 finished in the feed: roll on to the next drama like the phone feed.
    LaunchedEffect(preview.ended, card?.id) {
        if (preview.ended && card != null && page < items.lastIndex) next()
    }

    fun playFull() {
        val target = card ?: return
        val episodes = preview.detail?.episodes.orEmpty()
        val episode = episodes.firstOrNull()
        if (episode != null && preview.rendered && !preview.ended) {
            model.playFromPreview(target, episode, preview.player?.currentPosition?.coerceAtLeast(0) ?: 0)
        } else {
            model.playDrama(target)
        }
    }

    // Publish the shared media session from the feed too: the car cluster shows the current
    // drama and steering-wheel left/right (media previous/next) switch drama, matching the
    // on-screen previous/next buttons. The full player publishes at higher priority.
    val sessionContext = LocalContext.current
    val latestPreview by rememberUpdatedState(preview)
    DisposableEffect(model) {
        onDispose { MediaSessionController.clear(MediaSessionController.OWNER_BIG_SCREEN_FEED) }
    }
    LaunchedEffect(card?.id, page, items.size, preview.paused, preview.rendered, preview.ended, state.playerOpen, state.selectedCard?.id) {
        val current = card
        if (current == null || state.playerOpen || state.selectedCard != null) {
            MediaSessionController.clear(MediaSessionController.OWNER_BIG_SCREEN_FEED)
            return@LaunchedEffect
        }
        val callbacks = MediaSessionCallbacks(
            onPlay = { latestPreview.paused = false },
            onPause = { latestPreview.paused = true },
            onNext = { next() },
            onPrevious = { previous() },
            onStop = { latestPreview.paused = true },
            onSeekTo = { latestPreview.player?.seekTo(it) },
            onSeekBy = { delta ->
                latestPreview.player?.let { player ->
                    val upper = player.duration.takeIf { it > 0 } ?: Long.MAX_VALUE
                    player.seekTo((player.currentPosition + delta).coerceIn(0L, upper))
                }
            },
        )
        while (true) {
            val player = latestPreview.player
            MediaSessionController.publish(
                context = sessionContext,
                ownerId = MediaSessionController.OWNER_BIG_SCREEN_FEED,
                priority = MediaSessionController.PRIORITY_FEED,
                info = MediaSessionInfo(
                    title = episodeSessionTitle(current.title, 1),
                    subtitle = episodeSessionSubtitle(current.episodeCount, "第 ${page + 1} / ${items.size} 部"),
                    album = current.title,
                    coverUrl = current.cover,
                    playing = !latestPreview.paused && !latestPreview.ended,
                    buffering = player != null && !latestPreview.rendered && !latestPreview.ended,
                    positionMs = player?.currentPosition?.coerceAtLeast(0L) ?: 0L,
                    durationMs = player?.duration?.takeIf { it > 0 } ?: 0L,
                    bufferedMs = player?.bufferedPosition?.coerceAtLeast(0L) ?: 0L,
                    hasPrevious = page > 0,
                    hasNext = page < items.lastIndex,
                    trackNumber = 1,
                    trackCount = current.episodeCount,
                ),
                callbacks = callbacks,
            )
            kotlinx.coroutines.delay(5_000L)
        }
    }

    val commentsOpen = commentsFor != null && commentsFor == card?.id
    BackHandler(enabled = commentsOpen) { commentsFor = null }

    Box(
        Modifier
            .fillMaxSize()
            .testTag("bigscreen_feed")
            .focusRequester(feedFocus)
            .focusable()
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (event.key) {
                    Key.DirectionDown -> if (actionsFocused || commentsOpen) false else { next(); true }
                    Key.DirectionUp -> if (actionsFocused || commentsOpen) false else { previous(); true }
                    Key.DirectionRight -> if (!actionsFocused && !commentsOpen) {
                        runCatching { firstActionFocus.requestFocus() }; true
                    } else false
                    Key.DirectionLeft -> if (actionsFocused) {
                        runCatching { feedFocus.requestFocus() }; true
                    } else false
                    Key.DirectionCenter, Key.Enter, Key.NumPadEnter ->
                        if (!actionsFocused && !commentsOpen && card != null) { playFull(); true } else false
                    Key.Menu -> if (card != null && !commentsOpen) { model.openDrama(card); true } else false
                    else -> when (event.nativeKeyEvent.keyCode) {
                        AndroidKeyEvent.KEYCODE_MEDIA_NEXT,
                        AndroidKeyEvent.KEYCODE_CHANNEL_UP -> if (!commentsOpen &&
                            (event.nativeKeyEvent.keyCode == AndroidKeyEvent.KEYCODE_CHANNEL_UP ||
                                // Car foreground but paused: do not consume wheel keys,
                                // they belong to whichever app is actually playing (.20).
                                ((!carMode || (!preview.paused && !preview.ended)) &&
                                    MediaCommandGate.tryAcquire(MediaCommand.NEXT)))) { next(); true } else false
                        AndroidKeyEvent.KEYCODE_MEDIA_PREVIOUS,
                        AndroidKeyEvent.KEYCODE_CHANNEL_DOWN -> if (!commentsOpen &&
                            (event.nativeKeyEvent.keyCode == AndroidKeyEvent.KEYCODE_CHANNEL_DOWN ||
                                ((!carMode || (!preview.paused && !preview.ended)) &&
                                    MediaCommandGate.tryAcquire(MediaCommand.PREVIOUS)))) { previous(); true } else false
                        AndroidKeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
                        AndroidKeyEvent.KEYCODE_MEDIA_PAUSE,
                        AndroidKeyEvent.KEYCODE_MEDIA_PLAY -> {
                            if (carMode && (preview.paused || preview.ended)) {
                                false
                            } else {
                                if (MediaCommandGate.tryAcquire(MediaCommand.PLAY_PAUSE)) {
                                    preview.paused = !preview.paused
                                }
                                true
                            }
                        }
                        else -> false
                    }
                }
            },
    ) {
        TvAmbientBackdrop(card?.cover, alpha = 0.30f)

        if (card == null) {
            Column(
                Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterVertically),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (feed.loading || !feed.loaded) {
                    CircularProgressIndicator(Modifier.size(30.dp), strokeWidth = 2.5.dp, color = TvPalette.Peach)
                }
                Text(
                    when {
                        feed.loading || !feed.loaded -> "正在加载精选剧集…"
                        feed.error != null -> feed.error
                        else -> "这批推荐已看完"
                    },
                    color = TvPalette.Muted,
                    fontSize = 17.sp,
                )
                if (!feed.loading) {
                    TvButton(
                        label = "重新加载",
                        onClick = { savedPage = 0; model.refreshHome() },
                        primary = true,
                        icon = AppIcons.Refresh,
                        modifier = Modifier.focusRequester(entryFocus),
                    )
                }
            }
            return@Box
        }

        Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            // Left black bar: info + primary actions.
            Column(
                Modifier.width(330.dp).fillMaxHeight(),
                verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically),
            ) {
                val detail = preview.detail
                val meta = buildList {
                    if (card.episodeCount > 0) add("全 ${card.episodeCount} 集")
                    add("第 ${page + 1} / ${items.size} 部")
                    val heat = detail?.heatText?.takeIf { it.isNotBlank() }
                        ?: detail?.hotScore?.takeIf { it > 0 }?.let { "热度 ${formatRailCount(it, "")}" }
                    if (!heat.isNullOrBlank()) add(heat)
                }.joinToString(" · ")
                Text(meta, fontSize = 14.sp, color = TvPalette.Peach, fontWeight = FontWeight.SemiBold)
                Text(
                    card.title,
                    color = Color.White,
                    fontSize = 30.sp,
                    lineHeight = 37.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
                if (card.summary.isNotBlank()) {
                    Text(
                        card.summary,
                        fontSize = 15.sp,
                        lineHeight = 23.sp,
                        maxLines = 5,
                        overflow = TextOverflow.Ellipsis,
                        color = Color(0xFFD5CDD0),
                    )
                }
                Spacer(Modifier.height(6.dp))
                TvButton(
                    label = "立即播放",
                    onClick = ::playFull,
                    primary = true,
                    icon = AppIcons.PlayFilled,
                    modifier = Modifier.fillMaxWidth().testTag("feed_play"),
                )
                TvButton(
                    label = "选集",
                    onClick = { model.openDrama(card) },
                    icon = AppIcons.FormatListBulleted,
                    modifier = Modifier.fillMaxWidth().testTag("feed_episodes"),
                )
                Text(
                    if (carMode) "上下滑动切换 · 点视频暂停 · 双击全屏播放"
                    else "↑/↓ 切换 · OK 播放 · → 操作栏 · 菜单键选集",
                    color = TvPalette.Muted,
                    fontSize = 12.5.sp,
                )
            }

            // Centre: full-height vertical video pager.
            Box(
                Modifier.weight(1f).fillMaxHeight(),
                contentAlignment = Alignment.Center,
            ) {
                VerticalPager(
                    state = pager,
                    modifier = Modifier.fillMaxHeight().aspectRatio(9f / 16f).testTag("feed_pager"),
                    beyondViewportPageCount = 1,
                ) { pagerPage ->
                    val pageCard = items.getOrNull(pagerPage) ?: return@VerticalPager
                    Box(
                        Modifier
                            .fillMaxSize()
                            .clip(RoundedCornerShape(14.dp))
                            .background(Color(0xFF0E0D10))
                            .border(1.dp, Color(0x24FFFFFF), RoundedCornerShape(14.dp)),
                        contentAlignment = Alignment.Center,
                    ) {
                        val isCurrent = pagerPage == page
                        if (!isCurrent || !preview.rendered) {
                            AsyncImage(
                                model = ImageRequest.Builder(LocalContext.current).data(pageCard.cover)
                                    .size(540, 960).crossfade(false).build(),
                                contentDescription = pageCard.title,
                                modifier = Modifier.fillMaxSize(),
                                contentScale = ContentScale.Crop,
                            )
                        }
                        if (isCurrent) {
                            val mediaPlayer = preview.player
                            if (mediaPlayer != null) {
                                AndroidView(
                                    factory = { context ->
                                        PlayerView(context).apply {
                                            useController = false
                                            resizeMode = AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                                            descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                                            isFocusable = false
                                            isClickable = false
                                        }
                                    },
                                    update = { view ->
                                        view.alpha = if (preview.rendered) 1f else 0f
                                        view.player = mediaPlayer
                                    },
                                    onRelease = { it.player = null },
                                    modifier = Modifier.fillMaxSize().testTag("feed_video"),
                                )
                            }
                            // Touch layer: tap pause/play, double-tap full playback.
                            Box(
                                Modifier
                                    .fillMaxSize()
                                    .pointerInput(card.id) {
                                        detectTapGestures(
                                            onTap = { preview.paused = !preview.paused },
                                            onDoubleTap = { playFull() },
                                        )
                                    },
                            )
                            if (preview.paused) {
                                Box(
                                    Modifier
                                        .size(76.dp)
                                        .clip(CircleShape)
                                        .background(Color.Black.copy(alpha = 0.55f)),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(AppIcons.PlayFilled, "已暂停", Modifier.size(38.dp), tint = Color.White)
                                }
                            }
                            if (!preview.rendered && !preview.failed) {
                                CircularProgressIndicator(
                                    Modifier.size(34.dp),
                                    strokeWidth = 3.dp,
                                    color = TvPalette.Peach,
                                )
                            }
                            if (preview.failed) {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(12.dp),
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(14.dp))
                                        .background(Color.Black.copy(alpha = 0.72f))
                                        .padding(20.dp),
                                ) {
                                    Text("这一部暂时播不了", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                                    TvButton("重试", { retry++ }, primary = true, icon = AppIcons.Refresh)
                                    TvButton("下一部", ::next, icon = AppIcons.ExpandMore)
                                }
                            }
                            Box(
                                Modifier
                                    .align(Alignment.BottomCenter)
                                    .fillMaxWidth()
                                    .height(64.dp)
                                    .background(
                                        Brush.verticalGradient(
                                            listOf(Color.Transparent, Color.Black.copy(alpha = 0.72f)),
                                        ),
                                    ),
                            )
                            Text(
                                when {
                                    preview.failed -> "加载失败"
                                    preview.paused -> "已暂停"
                                    preview.rendered -> "第 1 集 · ${if (preview.muted) "静音" else "有声"}"
                                    else -> "准备播放…"
                                },
                                color = Color.White,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.align(Alignment.BottomStart).padding(14.dp),
                            )
                        }
                    }
                }
            }

            // Right black bar: switch + social actions, all remote/touch reachable.
            val isFavorite = state.favorites.any { it.card.id == card.id }
            Column(
                Modifier
                    .width(168.dp)
                    .fillMaxHeight()
                    .onFocusChanged { actionsFocused = it.hasFocus },
                verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically),
            ) {
                TvButton(
                    label = "上一部",
                    onClick = ::previous,
                    enabled = page > 0,
                    icon = AppIcons.ExpandLess,
                    modifier = Modifier.fillMaxWidth().focusRequester(firstActionFocus).testTag("feed_prev"),
                )
                TvButton(
                    label = "下一部",
                    onClick = ::next,
                    enabled = page < items.lastIndex,
                    icon = AppIcons.ExpandMore,
                    modifier = Modifier.fillMaxWidth().testTag("feed_next"),
                )
                Spacer(Modifier.height(8.dp))
                TvButton(
                    label = "收藏 ${formatRailCount(preview.detail?.favorites ?: 0, "")}".trim(),
                    onClick = { model.toggleFavorite(card) },
                    selected = isFavorite,
                    icon = if (isFavorite) AppIcons.StarFilled else AppIcons.Star,
                    modifier = Modifier.fillMaxWidth().testTag("feed_favorite"),
                )
                TvButton(
                    label = "评论 ${formatRailCount(card.commentCount, "")}".trim(),
                    onClick = { commentsFor = card.id },
                    icon = AppIcons.Comment,
                    modifier = Modifier.fillMaxWidth().testTag("feed_comments"),
                )
                TvButton(
                    label = if (preview.muted) "开启声音" else "静音",
                    onClick = {
                        preview.muted = !preview.muted
                        preview.player?.volume = if (preview.muted) 0f else 1f
                    },
                    icon = if (preview.muted) AppIcons.VolumeOff else AppIcons.VolumeUp,
                    modifier = Modifier.fillMaxWidth().testTag("feed_mute"),
                )
                TvButton(
                    label = "换一批",
                    onClick = {
                        savedPage = 0
                        scope.launch { pager.scrollToPage(0) }
                        model.refreshHome()
                    },
                    enabled = !feed.loading,
                    icon = AppIcons.Refresh,
                    modifier = Modifier.fillMaxWidth().testTag("feed_refresh"),
                )
            }
        }

        if (commentsOpen) {
            val episode = preview.detail?.episodes?.firstOrNull()
            Box(
                Modifier
                    .align(Alignment.CenterEnd)
                    .fillMaxHeight()
                    .width(460.dp)
                    .background(Color(0xF2111014))
                    .border(1.dp, TvPalette.Line)
                    .testTag("feed_comments_panel"),
            ) {
                if (episode != null && preview.detail != null) {
                    val detail = preview.detail!!
                    EpisodeCommentsDrawer(
                        seriesId = detail.id,
                        episodeId = episode.id,
                        episodeNumber = episode.index.coerceAtLeast(1),
                        accountKey = state.historyOwnerId,
                        onLogin = { commentsFor = null; model.selectTab(AppTab.ACCOUNT) },
                        onDismiss = { commentsFor = null },
                        side = true,
                        modifier = Modifier.fillMaxSize(),
                        loadPage = { cursor ->
                            model.loadEpisodeComments(detail.id, episode.id, cursor, expectedOwner = state.historyOwnerId)
                        },
                        sendComment = { text ->
                            model.sendEpisodeComment(detail.id, episode.id, text, expectedOwner = state.historyOwnerId)
                        },
                    )
                } else {
                    EpisodeCommentsDrawerPlaceholder(
                        message = if (preview.failed) "剧集信息加载失败" else "正在加载评论…",
                        loading = !preview.failed,
                        onRetry = { retry++ },
                        onDismiss = { commentsFor = null },
                        side = true,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
    }
}
