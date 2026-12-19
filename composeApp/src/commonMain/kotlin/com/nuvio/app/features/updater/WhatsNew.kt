package com.nuvio.app.features.updater

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.DialogButton
import com.nuvio.app.core.ui.DialogButtonStyle
import com.nuvio.app.core.ui.DialogButtons
import com.nuvio.app.core.ui.DialogSurface
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.features.streams.StreamLinkCacheStorage
import com.nuvio.app.isDesktop
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.whats_new_fixed
import nuvio.composeapp.generated.resources.whats_new_new
import nuvio.composeapp.generated.resources.whats_new_ok
import nuvio.composeapp.generated.resources.whats_new_title
import org.jetbrains.compose.resources.stringResource

/** What one PC patch brought. [id] only ever grows; see [WhatsNewNotes]. */
internal data class PatchNotes(
    val id: Int,
    val added: List<String> = emptyList(),
    val fixed: List<String> = emptyList(),
)

internal object WhatsNew {
    private const val STORAGE_KEY = "watchparty_whats_new_seen_v1"
    private const val MAX_PATCHES = 3

    /**
     * The notes to show, newest first. Somebody who skipped patches also sees those; on the very first
     * start with this window only the newest one.
     */
    fun unseen(notes: List<PatchNotes>, lastSeenId: Int?): List<PatchNotes> {
        val newestFirst = notes.sortedByDescending { it.id }
        if (lastSeenId == null) return newestFirst.take(1)
        return newestFirst.filter { it.id > lastSeenId }.take(MAX_PATCHES)
    }

    fun pending(): List<PatchNotes> =
        unseen(WhatsNewNotes.all, runCatching { StreamLinkCacheStorage.loadEntry(STORAGE_KEY) }.getOrNull()?.toIntOrNull())

    fun markSeen() {
        val newest = WhatsNewNotes.all.maxOfOrNull { it.id } ?: return
        runCatching { StreamLinkCacheStorage.saveEntry(STORAGE_KEY, newest.toString()) }
    }
}

/** Opens once after an update of the PC app and tells what is new and what was fixed. */
@Composable
internal fun WhatsNewDialog() {
    if (!isDesktop) return
    var notes by remember { mutableStateOf(WhatsNew.pending()) }
    if (notes.isEmpty()) return
    val close = {
        WhatsNew.markSeen()
        notes = emptyList()
    }
    DialogSurface(
        onDismissRequest = close,
        title = stringResource(Res.string.whats_new_title, AppUpdaterPlatform.currentVersionName),
    ) {
        WhatsNewContent(notes = notes, onClose = close)
    }
}

@Composable
internal fun WhatsNewContent(notes: List<PatchNotes>, onClose: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Column(
            modifier = Modifier.fillMaxWidth().heightIn(max = 520.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            WhatsNewSection(stringResource(Res.string.whats_new_new), notes.flatMap { it.added })
            WhatsNewSection(stringResource(Res.string.whats_new_fixed), notes.flatMap { it.fixed })
        }
        DialogButtons {
            DialogButton(
                text = stringResource(Res.string.whats_new_ok),
                onClick = onClose,
                style = DialogButtonStyle.Primary,
            )
        }
    }
}

@Composable
private fun WhatsNewSection(title: String, lines: List<String>) {
    if (lines.isEmpty()) return
    val colors = MaterialTheme.nuvio.colors
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            color = colors.textPrimary,
        )
        lines.forEach { line ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(text = "•", style = MaterialTheme.typography.bodyMedium, color = colors.textMuted)
                Text(text = line, style = MaterialTheme.typography.bodyMedium, color = colors.textSecondary)
            }
        }
    }
}
