package com.nuvio.app.features.party

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.features.player.formatPlaybackTime
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource

private const val TILES_PER_ROW = 3

/** The people of the party next to each other, the open seat last. */
@Composable
internal fun MemberTiles(
    party: ActiveParty,
    ringColor: Color,
    onRemove: (PartyMember) -> Unit,
    onInvite: () -> Unit,
    selfBehindMs: Long?,
) {
    val seats: List<PartyMember?> = if (party.members.size < party.maxMembers) party.members + null else party.members
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        seats.chunked(TILES_PER_ROW).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { member ->
                    if (member == null) {
                        OpenSeatTile(onInvite, Modifier.weight(1f))
                    } else {
                        key(member.id) {
                            MemberTile(
                                party = party,
                                member = member,
                                ringColor = ringColor,
                                onRemove = if (party.isHost && member.id != party.memberId) {
                                    { onRemove(member) }
                                } else {
                                    null
                                },
                                selfBehindMs = selfBehindMs,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
                repeat(TILES_PER_ROW - row.size) { Box(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun MemberTile(
    party: ActiveParty,
    member: PartyMember,
    ringColor: Color,
    onRemove: (() -> Unit)?,
    selfBehindMs: Long?,
    modifier: Modifier = Modifier,
) {
    val tokens = MaterialTheme.nuvio
    val isSelf = member.id == party.memberId
    val isHost = member.id == party.hostMemberId
    val behindMs = if (isSelf) selfBehindMs else party.behindMs(member)
    Box(modifier = modifier) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            PartyAvatar(
                member = member,
                size = 48.dp,
                presence = party.presenceState(member),
                ringColor = ringColor,
            )
            Text(
                text = if (isSelf) stringResource(Res.string.party_you) else member.displayName,
                modifier = Modifier.padding(top = 8.dp),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = tokens.colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val status = when {
                behindMs != null -> stringResource(Res.string.party_behind, formatPlaybackTime(behindMs))
                isHost -> stringResource(Res.string.party_host)
                else -> stringResource(party.statusRes(member))
            }
            Text(
                text = status,
                style = MaterialTheme.typography.bodySmall,
                color = if (isHost && behindMs == null) tokens.colors.accent else tokens.colors.textMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (onRemove != null) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .size(28.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onRemove),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = stringResource(Res.string.action_remove),
                    modifier = Modifier.size(16.dp),
                    tint = tokens.colors.textMuted,
                )
            }
        }
    }
}

@Composable
private fun OpenSeatTile(onInvite: () -> Unit, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onInvite)
            .padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        OpenSeat(size = 48.dp)
        Text(
            text = stringResource(Res.string.party_open_seat),
            modifier = Modifier.padding(top = 8.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.nuvio.colors.textSecondary,
            textAlign = TextAlign.Center,
            maxLines = 2,
        )
    }
}
