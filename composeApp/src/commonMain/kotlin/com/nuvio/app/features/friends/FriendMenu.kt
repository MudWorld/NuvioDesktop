package com.nuvio.app.features.friends

import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.IntSize
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.ui.DialogButton
import com.nuvio.app.core.ui.DialogButtonStyle
import com.nuvio.app.core.ui.DialogButtons
import com.nuvio.app.core.ui.DialogSurface
import com.nuvio.app.core.ui.Menu
import com.nuvio.app.core.ui.MenuItem
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.core.ui.secondaryClickAt
import com.nuvio.app.features.party.PartyRepository
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource

/** What the friend watches now, or watched last. */
internal val Friend.openableMedia: FriendMedia?
    get() = (activity?.media ?: lastWatched?.media)?.takeIf { it.metaId.isNotBlank() }

/** A right click on a friend opens the menu at the mouse. */
@Composable
internal fun FriendMenuArea(
    friend: Friend,
    onOpenMedia: (FriendMedia) -> Unit,
    onShow: (FriendsPage) -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    var clickedAt by remember(friend.userId) { mutableStateOf<Offset?>(null) }
    var confirmRemove by remember(friend.userId) { mutableStateOf(false) }
    var size by remember { mutableStateOf(IntSize.Zero) }
    val density = LocalDensity.current
    Box(
        modifier = modifier
            .onSizeChanged { size = it }
            .secondaryClickAt(remember(friend.userId) { { position: Offset -> clickedAt = position } }),
    ) {
        content()
        val at = clickedAt ?: Offset.Zero
        Menu(
            expanded = clickedAt != null,
            onDismissRequest = { clickedAt = null },
            // The menu counts from the lower left corner of the entry.
            offset = with(density) { DpOffset(at.x.toDp(), (at.y - size.height).toDp()) },
        ) {
            FriendMenuItems(
                friend = friend,
                onOpenMedia = onOpenMedia,
                onShow = onShow,
                onRemove = { confirmRemove = true },
                onClose = { clickedAt = null },
            )
        }
    }
    if (confirmRemove) {
        RemoveFriendDialog(friend = friend, onDismiss = { confirmRemove = false })
    }
}

@Composable
internal fun FriendMenuItems(
    friend: Friend,
    onOpenMedia: (FriendMedia) -> Unit,
    onShow: (FriendsPage) -> Unit,
    onRemove: () -> Unit,
    onClose: () -> Unit,
) {
    val preferences by FriendsSettings.state.collectAsStateWithLifecycle()
    val partyState by PartyRepository.state.collectAsStateWithLifecycle()
    val partyAvailable by PartyRepository.available.collectAsStateWithLifecycle()
    val media = friend.openableMedia
    val muted = friend.userId in preferences.mutedFriends
    if (partyAvailable) {
        MenuItem(
            text = stringResource(
                if (partyState.party == null) Res.string.friends_menu_start_party else Res.string.friends_menu_invite,
            ),
            // Nobody would see the invitation before it runs out.
            enabled = friend.isOnline && !partyState.busy,
            onClick = {
                onClose()
                FriendsRepository.inviteToParty(friend)
            },
        )
    }
    if (friend.activity != null && friend.canAsk) {
        MenuItem(
            text = stringResource(Res.string.friends_watch_along),
            onClick = {
                onClose()
                FriendsRepository.watchAlong(friend)
            },
        )
    }
    MenuItem(
        text = stringResource(Res.string.friends_menu_message),
        onClick = {
            onClose()
            onShow(FriendsPage.Person(friend.userId))
        },
    )
    MenuItem(
        text = stringResource(Res.string.friends_menu_together),
        onClick = {
            onClose()
            onShow(FriendsPage.Person(friend.userId, together = true))
        },
    )
    if (media != null) {
        MenuItem(
            text = stringResource(Res.string.party_poll_open, media.title),
            onClick = {
                onClose()
                onOpenMedia(media)
            },
        )
    }
    MenuItem(
        text = stringResource(if (muted) Res.string.friends_menu_unmute else Res.string.friends_mute),
        onClick = {
            onClose()
            FriendsSettings.update {
                it.copy(mutedFriends = if (muted) it.mutedFriends - friend.userId else it.mutedFriends + friend.userId)
            }
        },
    )
    MenuItem(
        text = stringResource(Res.string.friends_remove),
        onClick = {
            onClose()
            onRemove()
        },
    )
}

@Composable
private fun RemoveFriendDialog(friend: Friend, onDismiss: () -> Unit) {
    DialogSurface(
        onDismissRequest = onDismiss,
        title = stringResource(Res.string.friends_remove),
    ) {
        Text(
            text = stringResource(Res.string.friends_menu_remove_message, friend.name),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.nuvio.colors.textSecondary,
        )
        DialogButtons {
            DialogButton(text = stringResource(Res.string.action_cancel), onClick = onDismiss)
            DialogButton(
                text = stringResource(Res.string.action_remove),
                style = DialogButtonStyle.Primary,
                onClick = {
                    onDismiss()
                    FriendsRepository.removeFriend(friend.userId)
                },
            )
        }
    }
}
