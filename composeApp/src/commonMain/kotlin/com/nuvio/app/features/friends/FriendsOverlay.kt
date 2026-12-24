package com.nuvio.app.features.friends

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.KeyboardDoubleArrowLeft
import androidx.compose.material.icons.rounded.KeyboardDoubleArrowRight
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.ui.DialogButton
import com.nuvio.app.core.ui.DialogButtonStyle
import com.nuvio.app.core.ui.DialogButtons
import com.nuvio.app.core.ui.DialogSurface
import com.nuvio.app.core.ui.NuvioModalBottomSheet
import com.nuvio.app.core.ui.NuvioSurfaceCard
import com.nuvio.app.core.ui.NuvioToastController
import com.nuvio.app.core.ui.PlatformBackHandler
import com.nuvio.app.core.ui.ResizeForKeyboard
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.features.party.UnreadBadge
import com.nuvio.app.isDesktop
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource

internal val FriendsBarCollapsedWidth = 64.dp
internal val FriendsBarExpandedWidth = 320.dp
private val FriendsWindowWidth = 340.dp
private val FriendsIosDrawerWidth = 360.dp

/** False on narrow screens (iPhone) where a permanent right bar does not fit. */
internal val LocalFriendsBarAllowed = staticCompositionLocalOf { true }

/** True on the tabs screen when the docked right bar is currently shown. */
internal val LocalFriendsBarVisible = compositionLocalOf { false }

/**
 * WatchParty: screens showing a bottom action bar (like multi-select delete/download) suppress the
 * floating iOS "Freunde" pill so it never covers the action button on the bottom right.
 */
internal object FriendsFloatingButtonVisibility {
    private val activeSuppressors = MutableStateFlow(0)
    private val _suppressed = MutableStateFlow(false)
    val suppressed: StateFlow<Boolean> = _suppressed.asStateFlow()

    fun acquire() {
        val next = activeSuppressors.updateAndGet { it + 1 }
        _suppressed.value = next > 0
    }

    fun release() {
        val next = activeSuppressors.updateAndGet { (it - 1).coerceAtLeast(0) }
        _suppressed.value = next > 0
    }
}

@Composable
internal fun SuppressFriendsFloatingButton(active: Boolean) {
    if (!active) return
    DisposableEffect(Unit) {
        FriendsFloatingButtonVisibility.acquire()
        onDispose { FriendsFloatingButtonVisibility.release() }
    }
}

/** Version A is on: the bar stands at the right edge of the main pages. */
@Composable
internal fun rememberFriendsBarShown(): Boolean {
    if (!LocalFriendsBarAllowed.current) return false
    val available by FriendsRepository.available.collectAsStateWithLifecycle()
    val preferences by FriendsSettings.state.collectAsStateWithLifecycle()
    return available && preferences.layout == FriendsLayout.Bar
}

/** Space the main pages leave free for the bar. On narrow windows the open bar lies above the page. */
@Composable
internal fun rememberFriendsBarInset(screenWidth: Dp): Dp {
    if (!rememberFriendsBarShown()) return 0.dp
    val preferences by FriendsSettings.state.collectAsStateWithLifecycle()
    return if (preferences.expanded && screenWidth >= 1100.dp) FriendsBarExpandedWidth else FriendsBarCollapsedWidth
}

/** Version A: avatars with dots at the right edge, opens to the full list. */
@Composable
internal fun FriendsBar(onOpenMedia: (FriendMedia) -> Unit, modifier: Modifier = Modifier) {
    if (!rememberFriendsBarShown()) return
    if (!isDesktop) ResizeForKeyboard()
    val tokens = MaterialTheme.nuvio
    val preferences by FriendsSettings.state.collectAsStateWithLifecycle()
    val state by FriendsRepository.state.collectAsStateWithLifecycle()
    val width by animateDpAsState(
        targetValue = if (preferences.expanded) FriendsBarExpandedWidth else FriendsBarCollapsedWidth,
        animationSpec = tween(durationMillis = 200),
    )
    val contentInsets = if (isDesktop) {
        Modifier
    } else {
        Modifier
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Bottom + WindowInsetsSides.End))
            .imePadding()
    }
    Box(
        modifier = modifier
            .fillMaxHeight()
            .width(width)
            .clipToBounds()
            .background(tokens.colors.surface)
            // Clicks between the entries must not reach the page below.
            .pointerInput(Unit) { detectTapGestures { } }
            .then(contentInsets),
    ) {
        if (preferences.expanded) {
            FriendsPanel(
                onOpenMedia = onOpenMedia,
                onClose = { FriendsSettings.update { it.copy(expanded = false) } },
                closeIcon = Icons.Rounded.KeyboardDoubleArrowRight,
                modifier = Modifier
                    .fillMaxHeight()
                    .wrapContentWidth(Alignment.Start, unbounded = true)
                    .width(FriendsBarExpandedWidth),
            )
        } else {
            CollapsedFriends(state)
        }
    }
}

@Composable
internal fun CollapsedFriends(state: FriendsUiState) {
    Column(
        modifier = Modifier.fillMaxSize().padding(top = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        PanelIcon(Icons.Rounded.KeyboardDoubleArrowLeft, stringResource(Res.string.friends_open), {
            FriendsPanelController.show(FriendsPage.List, inBar = true)
        })
        val waiting = state.incoming.size + state.invites.size
        if (waiting > 0) {
            Box(modifier = Modifier.padding(top = 4.dp).clickable { FriendsPanelController.show(FriendsPage.List, inBar = true) }) {
                UnreadBadge(count = waiting)
            }
        }
        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            items(state.friends, key = { it.userId }) { friend ->
                Box(
                    modifier = Modifier
                        // Square, so that the dot and the number in the corners stay whole.
                        .clip(RoundedCornerShape(4.dp))
                        .clickable { FriendsPanelController.show(FriendsPage.Person(friend.userId), inBar = true) }
                        .padding(4.dp),
                ) {
                    FriendAvatar(friend, size = 40.dp)
                    if (friend.unread > 0) {
                        Box(modifier = Modifier.align(Alignment.TopEnd)) { UnreadBadge(count = friend.unread) }
                    }
                }
            }
        }
    }
}

/**
 * Version C: a small window at the bottom right on desktop; on iOS a compact floating button
 * that opens [FriendsIosPanelHost] as a sheet (iPhone) or drawer (iPad).
 */
@Composable
internal fun FriendsWindow(barVisible: Boolean, onOpenMedia: (FriendMedia) -> Unit, modifier: Modifier = Modifier) {
    val available by FriendsRepository.available.collectAsStateWithLifecycle()
    val preferences by FriendsSettings.state.collectAsStateWithLifecycle()
    val open by FriendsPanelController.windowOpen.collectAsStateWithLifecycle()
    val state by FriendsRepository.state.collectAsStateWithLifecycle()
    val pillSuppressed by FriendsFloatingButtonVisibility.suppressed.collectAsStateWithLifecycle()
    val showOnIos = !isDesktop && !open && !pillSuppressed && preferences.layout != FriendsLayout.Off
    val showOnDesktop = isDesktop && (preferences.layout == FriendsLayout.Window || open)
    if (!available || barVisible || (!showOnIos && !showOnDesktop)) return
    val tokens = MaterialTheme.nuvio
    BoxWithConstraints(modifier = modifier, contentAlignment = Alignment.BottomEnd) {
        val shape = RoundedCornerShape(16.dp)
        if (isDesktop && open) {
            FriendsPanel(
                onOpenMedia = onOpenMedia,
                onClose = { FriendsPanelController.windowOpen.value = false },
                closeIcon = Icons.Rounded.ExpandMore,
                modifier = Modifier
                    .width(FriendsWindowWidth)
                    .height(minOf(maxHeight * 0.75f, 560.dp))
                    .shadow(12.dp, shape)
                    .clip(shape)
                    .background(tokens.colors.surface)
                    .border(1.dp, tokens.colors.borderDefault, shape)
                    .pointerInput(Unit) { detectTapGestures { } },
            )
        } else {
            Row(
                modifier = Modifier
                    .shadow(8.dp, RoundedCornerShape(12.dp))
                    .clip(RoundedCornerShape(12.dp))
                    .background(tokens.colors.surface)
                    .border(1.dp, tokens.colors.borderDefault, RoundedCornerShape(12.dp))
                    .clickable { FriendsPanelController.windowOpen.value = true }
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.Groups, contentDescription = null, tint = tokens.colors.textSecondary, modifier = Modifier.size(20.dp))
                Text(
                    text = stringResource(Res.string.friends_window_button, state.onlineCount),
                    style = MaterialTheme.typography.labelLarge,
                    color = tokens.colors.textPrimary,
                )
                if (state.badge > 0) UnreadBadge(count = state.badge)
            }
        }
    }
}

/** iOS: sheet on iPhone / narrow split, slide-over drawer on iPad when opened outside the bar. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FriendsIosPanelHost(
    barVisible: Boolean,
    onOpenMedia: (FriendMedia) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (isDesktop || barVisible) return
    val available by FriendsRepository.available.collectAsStateWithLifecycle()
    val open by FriendsPanelController.windowOpen.collectAsStateWithLifecycle()
    if (!available || !open) return
    val barAllowed = LocalFriendsBarAllowed.current
    val close = { FriendsPanelController.windowOpen.value = false }
    val openMedia: (FriendMedia) -> Unit = { media ->
        close()
        onOpenMedia(media)
    }
    if (!barAllowed) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        NuvioModalBottomSheet(
            onDismissRequest = close,
            sheetState = sheetState,
            containerColor = MaterialTheme.nuvio.colors.surface,
            fullHeight = true,
        ) {
            ResizeForKeyboard()
            FriendsPanel(
                onOpenMedia = openMedia,
                onClose = close,
                closeIcon = Icons.Rounded.Close,
                barAllowed = false,
                modifier = Modifier
                    .fillMaxSize()
                    .navigationBarsPadding()
                    .imePadding(),
            )
        }
    } else {
        PlatformBackHandler(enabled = true, onBack = close)
        ResizeForKeyboard()
        FriendsIosDrawer(onOpenMedia = openMedia, onClose = close, modifier = modifier)
    }
}

/** Narrow drawer on the right edge of the iPad, the rest of the app stays visible behind it. */
@Composable
internal fun FriendsIosDrawer(
    onOpenMedia: (FriendMedia) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(modifier = modifier.fillMaxSize()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.45f))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onClose,
                ),
        )
        Box(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .fillMaxHeight()
                // The limit comes first: a width set by fillMaxWidth cannot be shrunk afterwards.
                .widthIn(max = FriendsIosDrawerWidth)
                .fillMaxWidth()
                .background(MaterialTheme.nuvio.colors.surface)
                .pointerInput(Unit) { detectTapGestures { } }
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Bottom + WindowInsetsSides.End))
                .imePadding(),
        ) {
            FriendsPanel(
                onOpenMedia = onOpenMedia,
                onClose = onClose,
                closeIcon = Icons.Rounded.KeyboardDoubleArrowRight,
                barAllowed = true,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

/** Notifications as small cards. The player shows them itself, nothing of Compose lies above its picture. */
@Composable
internal fun FriendsNotices(barVisible: Boolean, modifier: Modifier = Modifier) {
    val notices by FriendsRepository.notices.collectAsStateWithLifecycle()
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(8.dp), horizontalAlignment = Alignment.End) {
        notices.forEach { notice ->
            key(notice.id) {
                var shown by remember { mutableStateOf(false) }
                LaunchedEffect(Unit) { shown = true }
                AnimatedVisibility(
                    visible = shown,
                    enter = fadeIn(tween(200)) + slideInVertically(tween(200)) { it / 4 },
                    exit = fadeOut() + slideOutVertically { it / 4 },
                ) {
                    NoticeCard(notice, barVisible)
                }
            }
        }
    }
}

@Composable
private fun NoticeCard(notice: FriendNotice, barVisible: Boolean) {
    val friendId = notice.friend?.userId
    val invite = notice.invite
    NoticeCardSurface(
        notice = notice,
        onClick = {
            FriendsRepository.dismissNotice(notice.id)
            val target = if (friendId == null || invite != null || notice.kind == FriendNoticeKind.Request) {
                FriendsPage.List
            } else {
                FriendsPage.Person(friendId)
            }
            FriendsPanelController.show(target, inBar = barVisible)
        },
        modifier = Modifier.widthIn(max = FriendsWindowWidth).fillMaxWidth(),
    )
}

/** iOS player: invitation / "watch along?" prompt card with direct Accept / Decline buttons. */
@Composable
internal fun FriendPlayerPrompt(
    notice: FriendNotice?,
    visible: Boolean,
    modifier: Modifier = Modifier,
) {
    AnimatedVisibility(
        visible = visible && notice != null,
        modifier = modifier,
        enter = fadeIn(tween(200)) + slideInVertically(tween(200)) { -it / 4 },
        exit = fadeOut() + slideOutVertically { -it / 4 },
    ) {
        notice?.let {
            NoticeCardSurface(
                notice = it,
                onClick = null,
                modifier = Modifier.widthIn(max = FriendsWindowWidth).fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun NoticeCardSurface(
    notice: FriendNotice,
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val tokens = MaterialTheme.nuvio
    val shape = RoundedCornerShape(12.dp)
    val invite = notice.invite
    Column(
        modifier = modifier
            .shadow(12.dp, shape)
            .clip(shape)
            .background(tokens.colors.surface)
            .border(1.dp, tokens.colors.borderDefault, shape)
            .then(
                if (onClick != null) {
                    Modifier.clickable(onClick = onClick)
                } else {
                    Modifier.pointerInput(Unit) { detectTapGestures { } }
                },
            )
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            notice.friend?.let { PersonAvatar(it, size = 36.dp) }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = notice.text,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = tokens.colors.textPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                notice.detail?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodySmall,
                        color = tokens.colors.textSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            PanelIcon(Icons.Rounded.Close, stringResource(Res.string.friends_close), { FriendsRepository.dismissNotice(notice.id) })
        }
        if (invite != null) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PanelButton(
                    text = stringResource(if (invite.isAsk) Res.string.friends_allow else Res.string.friends_join),
                    primary = true,
                ) { FriendsRepository.accept(invite) }
                PanelButton(text = stringResource(Res.string.friends_decline)) { FriendsRepository.decline(invite) }
            }
        }
    }
}

/** "Send to friends": recommend a title, or put it on the list shared with someone. */
@Composable
internal fun FriendsShareDialog() {
    val media by FriendsPanelController.shareMedia.collectAsStateWithLifecycle()
    val title = media ?: return
    val state by FriendsRepository.state.collectAsStateWithLifecycle()
    val tokens = MaterialTheme.nuvio
    val scope = rememberCoroutineScope()
    var chosen by remember(title) { mutableStateOf(emptySet<String>()) }
    var note by remember(title) { mutableStateOf("") }
    var busy by remember(title) { mutableStateOf(false) }
    val close = { FriendsPanelController.shareMedia.value = null }
    fun run(done: org.jetbrains.compose.resources.StringResource, action: suspend () -> FriendsError?) {
        busy = true
        scope.launch {
            val error = action()
            busy = false
            if (error == null) {
                NuvioToastController.show(getString(done))
                close()
            } else {
                showFriendsError(error)
            }
        }
    }
    DialogSurface(
        onDismissRequest = close,
        modifier = if (isDesktop) Modifier else Modifier.imePadding(),
        title = stringResource(Res.string.friends_share_title),
        message = title.title,
    ) {
        if (state.friends.isEmpty()) {
            Text(
                text = stringResource(Res.string.friends_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = tokens.colors.textMuted,
            )
        }
        Column(modifier = Modifier.heightIn(max = 280.dp).verticalScroll(rememberScrollState())) {
            state.friends.forEach { friend ->
                val selected = friend.userId in chosen
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { chosen = if (selected) chosen - friend.userId else chosen + friend.userId }
                        .padding(8.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    PersonAvatar(friend.person, size = 32.dp)
                    Text(
                        text = friend.name,
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyMedium,
                        color = tokens.colors.textPrimary,
                    )
                    Box(modifier = Modifier.size(20.dp)) {
                        if (selected) Icon(Icons.Rounded.Check, contentDescription = null, tint = tokens.colors.accent)
                    }
                }
            }
        }
        PanelTextField(
            value = note,
            onValueChange = { note = it.take(FriendsRepository.MAX_NOTE) },
            placeholder = stringResource(Res.string.friends_share_note),
            onDone = {},
            modifier = Modifier.fillMaxWidth(),
        )
        DialogButtons {
            DialogButton(
                text = stringResource(Res.string.friends_share_list),
                enabled = !busy && chosen.isNotEmpty(),
                onClick = { run(Res.string.friends_share_list_done) { FriendsRepository.addShared(chosen.toList(), title) } },
            )
            DialogButton(
                text = stringResource(Res.string.friends_share_recommend),
                style = DialogButtonStyle.Primary,
                enabled = !busy && chosen.isNotEmpty(),
                onClick = { run(Res.string.friends_share_recommend_done) { FriendsRepository.recommend(chosen.toList(), title, note) } },
            )
        }
    }
}

/** Account page: the same settings as in the list, so it can be switched on again. */
@Composable
internal fun FriendsSettingsCard() {
    val available by FriendsRepository.available.collectAsStateWithLifecycle()
    if (!available) return
    val state by FriendsRepository.state.collectAsStateWithLifecycle()
    val inBar = LocalFriendsBarVisible.current
    NuvioSurfaceCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(Res.string.friends_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
            )
            PanelButton(
                text = stringResource(Res.string.friends_open_list),
                primary = true,
            ) {
                FriendsPanelController.show(FriendsPage.List, inBar = inBar)
            }
        }
        FriendsSettingsContent(state.me)
    }
}
