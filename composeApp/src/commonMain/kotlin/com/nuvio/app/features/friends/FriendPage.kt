package com.nuvio.app.features.friends

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.format.formatLocalTime
import com.nuvio.app.core.ui.LocalAppHostFront
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.features.party.PartyRepository
import com.nuvio.app.features.party.keyboardCrowds
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource

/** One friend: what runs there, the chat, and what both have in common. */
@Composable
internal fun FriendPage(
    friend: Friend,
    together: Boolean,
    onOpenMedia: (FriendMedia) -> Unit,
    onClose: () -> Unit,
    closeIcon: ImageVector,
) {
    val now = rememberServerNow()
    val partyState by PartyRepository.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val crowded = !together && keyboardCrowds(maxHeight)
        Column(modifier = Modifier.fillMaxSize()) {
            PanelHeader(
                title = friend.name,
                subtitle = if (friend.activity == null) friendStatusText(friend, now) else null,
                onBack = { FriendsPanelController.page.value = FriendsPage.List },
            ) {
                if (partyState.party != null) {
                    PanelButton(text = stringResource(Res.string.friends_invite_party)) {
                        scope.launch { FriendsRepository.invite(friend)?.let { showFriendsError(it) } }
                    }
                }
                PanelIcon(closeIcon, stringResource(Res.string.friends_close), onClose)
            }
            AnimatedVisibility(visible = !crowded) {
                Column {
                    friend.activity?.let { ActivityCard(friend, it, now, onOpenMedia) }
                    friend.lastWatched?.takeIf { friend.activity == null }?.let { LastWatchedCard(it, now, onOpenMedia) }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                PageTab(stringResource(Res.string.friends_tab_chat), selected = !together, modifier = Modifier.weight(1f)) {
                    FriendsPanelController.page.value = FriendsPage.Person(friend.userId)
                }
                PageTab(stringResource(Res.string.friends_tab_together), selected = together, modifier = Modifier.weight(1f)) {
                    FriendsPanelController.page.value = FriendsPage.Person(friend.userId, together = true)
                }
            }
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                if (together) {
                    TogetherContent(friend, onOpenMedia)
                } else {
                    FriendChat(friend, onOpenMedia)
                }
            }
        }
    }
}

@Composable
private fun PageTab(text: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val tokens = MaterialTheme.nuvio
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(if (selected) tokens.colors.textPrimary.copy(alpha = 0.1f) else tokens.colors.textPrimary.copy(alpha = 0f))
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge,
            color = if (selected) tokens.colors.textPrimary else tokens.colors.textMuted,
        )
    }
}

@Composable
private fun LastWatchedCard(last: FriendLastWatched, now: Long, onOpenMedia: (FriendMedia) -> Unit) {
    val tokens = MaterialTheme.nuvio
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(tokens.colors.surfaceCard)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = stringResource(Res.string.friends_last_watched_title),
            style = MaterialTheme.typography.labelSmall,
            color = tokens.colors.textMuted,
        )
        MediaRow(media = last.media.copy(title = last.media.label()), detail = momentText(last.at, now), onClick = { onOpenMedia(last.media) })
    }
}

@Composable
private fun ActivityCard(friend: Friend, activity: FriendActivity, now: Long, onOpenMedia: (FriendMedia) -> Unit) {
    val tokens = MaterialTheme.nuvio
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(tokens.colors.surfaceCard)
            .clickable { onOpenMedia(activity.media) }
            .padding(12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        MediaPoster(activity.media, width = 52.dp)
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = stringResource(if (activity.paused) Res.string.friends_paused else Res.string.friends_watching_now),
                style = MaterialTheme.typography.labelSmall,
                color = tokens.colors.accent,
            )
            Text(
                text = activity.media.label(),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = tokens.colors.textPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            friend.party?.takeIf { it.isNotEmpty() }?.let {
                Text(
                    text = stringResource(Res.string.friends_party_with, it.joinToString(", ")),
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.colors.textMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            activity.progress(now)?.let { ProgressLine(it, Modifier.padding(vertical = 4.dp)) }
            if (friend.canAsk) {
                WatchAlongButton(friend)
            } else {
                Text(
                    text = stringResource(Res.string.friends_error_cannot_answer),
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.colors.textMuted,
                )
            }
        }
    }
}

// ---- chat ------------------------------------------------------------------------------------

@Composable
private fun FriendChat(friend: Friend, onOpenMedia: (FriendMedia) -> Unit) {
    val tokens = MaterialTheme.nuvio
    val chats by FriendsRepository.chats.collectAsStateWithLifecycle()
    val older by FriendsRepository.olderAvailable.collectAsStateWithLifecycle()
    val messages = chats[friend.userId]
    val rows = remember(messages) { messages.orEmpty().asReversed() }
    val listState = rememberLazyListState()
    val owner = remember { Any() }
    val hostFront by LocalAppHostFront.current.collectAsStateWithLifecycle()
    DisposableEffect(friend.userId, hostFront) {
        if (hostFront) {
            FriendsRepository.openChat(friend.userId, owner)
        } else {
            FriendsRepository.closeChat(owner)
        }
        onDispose { FriendsRepository.closeChat(owner) }
    }
    val newest = rows.firstOrNull()
    LaunchedEffect(newest?.key) {
        if (newest != null && (newest.mine || listState.firstVisibleItemIndex <= 1)) listState.animateScrollToItem(0)
    }
    Column(modifier = Modifier.fillMaxSize()) {
        BoxWithConstraints(modifier = Modifier.weight(1f).fillMaxWidth()) {
            val bubbleWidth = maxWidth * 0.8f
            if (messages != null && messages.isEmpty()) {
                Text(
                    text = stringResource(Res.string.friends_chat_empty, friend.name),
                    modifier = Modifier.align(Alignment.Center).padding(24.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = tokens.colors.textMuted,
                    textAlign = TextAlign.Center,
                )
            }
            LazyColumn(
                state = listState,
                reverseLayout = true,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            ) {
                items(rows.size, key = { rows[it].key }) { index ->
                    MessageItem(
                        message = rows[index],
                        previous = rows.getOrNull(index + 1),
                        newest = index == 0,
                        maxWidth = bubbleWidth,
                        onOpenMedia = onOpenMedia,
                    )
                }
                if (friend.userId in older) {
                    item(key = "older") {
                        Box(modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
                            PanelButton(text = stringResource(Res.string.friends_chat_older)) {
                                FriendsRepository.loadOlder(friend.userId)
                            }
                        }
                    }
                }
            }
        }
        ChatComposer(friend)
    }
}

@Composable
private fun MessageItem(
    message: FriendMessage,
    previous: FriendMessage?,
    newest: Boolean,
    maxWidth: Dp,
    onOpenMedia: (FriendMedia) -> Unit,
) {
    val tokens = MaterialTheme.nuvio
    val showTime = previous == null || message.sentAt - previous.sentAt > 15 * 60_000L
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = if (previous?.mine == message.mine && !showTime) 4.dp else 12.dp),
        horizontalAlignment = if (message.mine) Alignment.End else Alignment.Start,
    ) {
        if (showTime) {
            Text(
                text = messageTime(message.sentAt, FriendsRepository.serverNowMs()),
                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                style = MaterialTheme.typography.labelSmall,
                color = tokens.colors.textMuted,
                textAlign = TextAlign.Center,
            )
        }
        val media = message.media
        if (media != null) {
            Column(
                modifier = Modifier
                    .widthIn(max = maxWidth)
                    .clip(RoundedCornerShape(16.dp))
                    .background(tokens.colors.surfaceCard)
                    .clickable { onOpenMedia(media) }
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(if (message.mine) Res.string.friends_you_recommended else Res.string.friends_recommended_you),
                    style = MaterialTheme.typography.labelSmall,
                    color = tokens.colors.accent,
                )
                MediaRow(media = media, detail = media.releaseInfo, onClick = { onOpenMedia(media) })
                if (message.body.isNotBlank()) {
                    Text(text = message.body, style = MaterialTheme.typography.bodyMedium, color = tokens.colors.textPrimary)
                }
            }
        } else {
            Text(
                text = message.body,
                modifier = Modifier
                    .widthIn(max = maxWidth)
                    .alpha(if (message.pending || message.failed) 0.55f else 1f)
                    .clip(RoundedCornerShape(16.dp))
                    .background(if (message.mine) tokens.colors.accent else tokens.colors.surfaceCard)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = if (message.mine) tokens.colors.onAccent else tokens.colors.textPrimary,
            )
        }
        when {
            message.failed -> Text(
                text = stringResource(Res.string.friends_chat_not_sent),
                modifier = Modifier
                    .clip(RoundedCornerShape(4.dp))
                    .clickable { FriendsRepository.retry(message) }
                    .padding(4.dp),
                style = MaterialTheme.typography.labelSmall,
                color = tokens.colors.danger,
            )
            newest && message.mine && message.read -> Text(
                text = stringResource(Res.string.friends_chat_read),
                modifier = Modifier.padding(top = 4.dp),
                style = MaterialTheme.typography.labelSmall,
                color = tokens.colors.textMuted,
            )
        }
    }
}

@Composable
private fun messageTime(sentAt: Long, now: Long): String {
    val clock = formatLocalTime(sentAt)
    return if (dayOf(sentAt, now) == FriendDay.Today) clock else momentText(sentAt, now)
}

@Composable
private fun ChatComposer(friend: Friend) {
    val tokens = MaterialTheme.nuvio
    var text by remember(friend.userId) { mutableStateOf(FriendsRepository.drafts.value[friend.userId].orEmpty()) }
    fun change(value: String) {
        text = value.take(FriendsRepository.MAX_MESSAGE)
        FriendsRepository.drafts.update { it + (friend.userId to text) }
    }
    val send = {
        if (text.isNotBlank()) {
            FriendsRepository.send(friend.userId, text)
            change("")
        }
    }
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        BasicTextField(
            value = text,
            onValueChange = { value ->
                // Enter sends, as in the watch party chat.
                if (value.length == text.length + 1 && value.count { it == '\n' } > text.count { it == '\n' }) send() else change(value)
            },
            modifier = Modifier.weight(1f),
            textStyle = MaterialTheme.typography.bodyMedium.copy(color = tokens.colors.textPrimary),
            cursorBrush = SolidColor(tokens.colors.accent),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = { send() }),
            maxLines = 4,
            decorationBox = { field ->
                Box(
                    modifier = Modifier
                        .heightIn(min = 40.dp)
                        .clip(RoundedCornerShape(20.dp))
                        .background(tokens.colors.surfaceCard)
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (text.isEmpty()) {
                        Text(
                            text = stringResource(Res.string.party_chat_placeholder),
                            style = MaterialTheme.typography.bodyMedium,
                            color = tokens.colors.textMuted,
                        )
                    }
                    field()
                }
            },
        )
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(if (text.isNotBlank()) tokens.colors.accent else tokens.colors.surfaceCard)
                .clickable(enabled = text.isNotBlank(), onClick = send),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.ArrowUpward,
                contentDescription = stringResource(Res.string.party_chat_send),
                tint = if (text.isNotBlank()) tokens.colors.onAccent else tokens.colors.textMuted,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

// ---- together --------------------------------------------------------------------------------

@Composable
private fun TogetherContent(friend: Friend, onOpenMedia: (FriendMedia) -> Unit) {
    val tokens = MaterialTheme.nuvio
    val scope = rememberCoroutineScope()
    val preferences by FriendsSettings.state.collectAsStateWithLifecycle()
    var profile by remember(friend.userId) { mutableStateOf<FriendProfile?>(null) }
    var shared by remember(friend.userId) { mutableStateOf<List<SharedTitle>>(emptyList()) }
    var confirmRemove by remember(friend.userId) { mutableStateOf(false) }
    LaunchedEffect(friend.userId) { shared = FriendsRepository.sharedList(friend.userId).orEmpty() }
    LaunchedEffect(friend.userId) {
        // The suggestions are worked out on the server the first time.
        repeat(12) {
            FriendsRepository.profile(friend.userId)?.let { profile = it }
            if (profile?.forBothReady == true) return@LaunchedEffect
            delay(3_000)
        }
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(bottom = 16.dp),
    ) {
        val time = profile?.together
        SettingsHeading(stringResource(Res.string.friends_together_time))
        Text(
            text = when {
                time == null -> "…"
                !time.counted -> stringResource(Res.string.friends_together_off)
                else -> watchTime(time.minutes)
            },
            style = if (time?.counted == false) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.headlineSmall,
            color = tokens.colors.textPrimary,
        )
        time?.titles.orEmpty().take(3).forEach {
            Text(
                text = "${it.title} · ${watchTime(it.minutes)}",
                style = MaterialTheme.typography.bodySmall,
                color = tokens.colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        SettingsHeading(stringResource(Res.string.friends_shared_list))
        if (shared.isEmpty()) {
            Text(
                text = stringResource(Res.string.friends_shared_empty),
                style = MaterialTheme.typography.bodySmall,
                color = tokens.colors.textMuted,
            )
        }
        shared.forEach { item ->
            MediaRow(
                media = item.media,
                detail = stringResource(Res.string.friends_shared_by, if (item.mine) stringResource(Res.string.friends_you) else friend.name),
                onClick = { onOpenMedia(item.media) },
            ) {
                PanelIcon(Icons.Rounded.Close, stringResource(Res.string.friends_shared_remove), {
                    scope.launch {
                        val error = FriendsRepository.removeShared(friend.userId, item.media.metaId)
                        if (error == null) shared = shared - item else showFriendsError(error)
                    }
                })
            }
        }

        SettingsHeading(stringResource(Res.string.friends_for_both))
        val both = profile?.forBoth.orEmpty()
        if (both.isEmpty()) {
            Text(
                text = stringResource(
                    if (profile?.forBothReady == true) Res.string.friends_for_both_empty else Res.string.friends_for_both_loading,
                ),
                style = MaterialTheme.typography.bodySmall,
                color = tokens.colors.textMuted,
            )
        }
        both.take(10).forEach { media ->
            MediaRow(media = media, detail = media.releaseInfo, onClick = { onOpenMedia(media) })
        }

        SettingsHeading(friend.name)
        SwitchRow(stringResource(Res.string.friends_mute), friend.userId in preferences.mutedFriends) { on ->
            FriendsSettings.update {
                it.copy(mutedFriends = if (on) it.mutedFriends + friend.userId else it.mutedFriends - friend.userId)
            }
        }
        Row(modifier = Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (confirmRemove) {
                PanelButton(text = stringResource(Res.string.friends_remove_confirm), primary = true) {
                    FriendsRepository.removeFriend(friend.userId)
                }
                PanelButton(text = stringResource(Res.string.action_cancel)) { confirmRemove = false }
            } else {
                PanelButton(text = stringResource(Res.string.friends_remove)) { confirmRemove = true }
            }
        }
    }
}

@Composable
private fun watchTime(minutes: Int): String =
    if (minutes < 60) {
        stringResource(Res.string.friends_minutes, minutes)
    } else {
        stringResource(Res.string.friends_hours_minutes, minutes / 60, minutes % 60)
    }
