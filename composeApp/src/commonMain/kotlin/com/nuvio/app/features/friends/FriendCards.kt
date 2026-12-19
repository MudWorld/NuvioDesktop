package com.nuvio.app.features.friends

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.features.party.PartyMedia
import com.nuvio.app.features.party.UnreadBadge
import com.nuvio.app.features.party.displayTitle
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource

/** The wide picture of a title; the poster stands in where there is none. */
internal val FriendMedia.widePicture: String?
    get() = background?.takeIf { it.isNotBlank() } ?: poster?.takeIf { it.isNotBlank() }

/** Faces sit in the upper part of posters. */
private val PictureAlignment = BiasAlignment(0f, -0.4f)

/** A film picture with a dark strip at the bottom that carries the text. */
@Composable
internal fun PictureCard(
    picture: String?,
    height: Dp,
    modifier: Modifier = Modifier,
    progress: Float? = null,
    onClick: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.nuvio.colors.surfaceCard)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
    ) {
        Box(
            modifier = if (picture != null) Modifier.fillMaxWidth().height(height) else Modifier.fillMaxWidth(),
            contentAlignment = Alignment.BottomStart,
        ) {
            if (picture != null) {
                AsyncImage(
                    model = picture,
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                    alignment = PictureAlignment,
                )
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.68f))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            ) {
                content()
            }
        }
        progress?.let { ProgressLine(it) }
    }
}

@Composable
internal fun CardTitle(text: String, maxLines: Int = 1) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        fontWeight = FontWeight.SemiBold,
        color = Color.White,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
internal fun CardDetail(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = Color.White.copy(alpha = 0.78f),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

/** "Tom · noch 1:41 Std.", "Tom · Pausiert" or only the name when the length is unknown. */
@Composable
internal fun friendCardText(friend: Friend, now: Long): String {
    val activity = friend.activity ?: return friend.name
    val minutesLeft = activity.minutesLeft(now)
    val detail = when {
        activity.paused -> stringResource(Res.string.friends_paused)
        minutesLeft == null -> return friend.name
        minutesLeft < 60 ->
            stringResource(Res.string.friends_time_left, stringResource(Res.string.friends_minutes, minutesLeft))
        else -> stringResource(
            Res.string.friends_time_left_hours,
            minutesLeft / 60,
            (minutesLeft % 60).toString().padStart(2, '0'),
        )
    }
    return "${friend.name} · $detail"
}

/** A friend who is watching, with the picture of the title. */
@Composable
internal fun FriendMovieCard(friend: Friend, activity: FriendActivity, now: Long) {
    PictureCard(
        picture = activity.media.widePicture,
        height = 148.dp,
        modifier = Modifier.padding(vertical = 4.dp),
        progress = activity.progress(now),
        onClick = { FriendsPanelController.page.value = FriendsPage.Person(friend.userId) },
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PersonAvatar(friend.person, size = 32.dp)
            Column(modifier = Modifier.weight(1f)) {
                CardTitle(activity.media.label())
                CardDetail(friendCardText(friend, now))
            }
            if (friend.unread > 0) {
                UnreadBadge(count = friend.unread)
            } else if (friend.canAsk) {
                WatchAlongButton(friend)
            }
        }
    }
}

/** The small picture of the title a friend watched last. */
@Composable
internal fun LastWatchedPicture(media: FriendMedia) {
    val picture = media.widePicture ?: return
    AsyncImage(
        model = picture,
        contentDescription = null,
        modifier = Modifier
            .size(width = 64.dp, height = 36.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.nuvio.colors.surfaceCard),
        contentScale = ContentScale.Crop,
        alignment = PictureAlignment,
    )
}

/** The title the watch party watches. */
@Composable
internal fun PartyMovieCard(media: PartyMedia, onClick: () -> Unit, modifier: Modifier = Modifier) {
    PictureCard(
        picture = media.toFriendMedia().widePicture,
        height = 160.dp,
        modifier = modifier,
        onClick = onClick,
    ) {
        Column {
            CardDetail(stringResource(Res.string.party_lobby_watching_kicker))
            CardTitle(media.displayTitle(), maxLines = 2)
        }
    }
}
