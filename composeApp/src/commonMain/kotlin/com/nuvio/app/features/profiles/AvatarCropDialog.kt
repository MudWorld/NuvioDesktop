package com.nuvio.app.features.profiles

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import com.nuvio.app.core.ui.DialogButton
import com.nuvio.app.core.ui.DialogButtonStyle
import com.nuvio.app.core.ui.DialogButtons
import com.nuvio.app.core.ui.DialogSurface
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource

/** Lets the user pick the part of the picture that becomes the round profile picture. */
@Composable
internal fun AvatarCropDialog(
    image: PickedAvatarImage,
    onDismiss: () -> Unit,
    onConfirm: (AvatarCropRect) -> Unit,
) {
    var crop by remember(image) { mutableStateOf(initialAvatarCrop(image.width, image.height)) }
    DialogSurface(
        onDismissRequest = onDismiss,
        title = stringResource(Res.string.profile_crop_title),
        message = stringResource(Res.string.profile_crop_hint),
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            val viewSize = min(maxWidth, 320.dp)
            val viewPx = with(LocalDensity.current) { viewSize.toPx() }
            Box(
                modifier = Modifier
                    .size(viewSize)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color.Black)
                    .pointerInput(image, viewPx) {
                        detectDragGestures { change, drag ->
                            change.consume()
                            crop = crop.panBy(image.width, image.height, drag.x, drag.y, viewPx)
                        }
                    },
            ) {
                Canvas(modifier = Modifier.size(viewSize)) {
                    val r = crop.rect(image.width, image.height)
                    drawImage(
                        image = image.preview,
                        srcOffset = IntOffset(r.left, r.top),
                        srcSize = IntSize(r.side, r.side),
                        dstSize = IntSize(size.width.toInt(), size.height.toInt()),
                        filterQuality = FilterQuality.High,
                    )
                    // Darken what the round picture will not show.
                    val outside = Path().apply {
                        fillType = PathFillType.EvenOdd
                        addRect(Rect(Offset.Zero, size))
                        addOval(Rect(Offset.Zero, size))
                    }
                    drawPath(outside, Color.Black.copy(alpha = 0.55f))
                    drawCircle(
                        color = Color.White.copy(alpha = 0.85f),
                        radius = size.minDimension / 2f - 1.dp.toPx(),
                        style = Stroke(width = 2.dp.toPx()),
                    )
                }
            }
        }
        Text(
            text = stringResource(Res.string.profile_crop_zoom),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Slider(
            value = crop.zoom,
            onValueChange = { crop = crop.withZoom(image.width, image.height, it) },
            valueRange = 1f..AVATAR_MAX_ZOOM,
            colors = SliderDefaults.colors(
                thumbColor = Color.White,
                activeTrackColor = Color.White,
                inactiveTrackColor = Color.White.copy(alpha = 0.2f),
            ),
        )
        DialogButtons {
            DialogButton(text = stringResource(Res.string.profile_crop_cancel), onClick = onDismiss)
            DialogButton(
                text = stringResource(Res.string.profile_crop_apply),
                onClick = { onConfirm(crop.rect(image.width, image.height)) },
                style = DialogButtonStyle.Primary,
            )
        }
    }
}
