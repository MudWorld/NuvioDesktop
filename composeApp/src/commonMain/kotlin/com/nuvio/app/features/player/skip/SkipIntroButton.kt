package com.nuvio.app.features.player.skip

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.player_skip
import nuvio.composeapp.generated.resources.player_skip_intro
import nuvio.composeapp.generated.resources.player_skip_outro
import nuvio.composeapp.generated.resources.player_skip_recap
import nuvio.composeapp.generated.resources.player_skip_movie_credits
import nuvio.composeapp.generated.resources.player_skip_to_post_credits
import org.jetbrains.compose.resources.stringResource

private val SkipChipShape = RoundedCornerShape(10.dp)
private val SkipChipHeight = 38.dp
private val SkipChipTouchMinHeight = 44.dp
private val SkipChipContainer = Color(0xDA1C1C20)

@Composable
fun SkipIntroButton(
    interval: SkipInterval?,
    dismissed: Boolean,
    controlsVisible: Boolean,
    onSkip: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    skipsToPostCredits: Boolean = false,
) {
    var lastType by remember { mutableStateOf(interval?.type) }
    var lastSkipsToPostCredits by remember { mutableStateOf(skipsToPostCredits) }
    val canSkip = interval?.internalSkipAction(emptyList()) != null
    if (canSkip) {
        lastType = interval?.type
        lastSkipsToPostCredits = skipsToPostCredits
    }
    val shouldShow = canSkip && (!dismissed || controlsVisible)

    var autoHidden by remember { mutableStateOf(false) }
    var manuallyDismissed by remember { mutableStateOf(false) }
    val progress = remember { Animatable(0f) }

    LaunchedEffect(interval?.startTime, interval?.type) {
        autoHidden = false
        manuallyDismissed = false
        progress.snapTo(0f)
    }

    LaunchedEffect(dismissed) {
        if (!dismissed) {
            if (!manuallyDismissed) {
                autoHidden = false
                progress.snapTo(0f)
            }
        } else {
            manuallyDismissed = true
        }
    }

    LaunchedEffect(shouldShow, autoHidden, controlsVisible) {
        if (shouldShow && !autoHidden && !controlsVisible) {
            progress.animateTo(
                1f,
                animationSpec = tween(
                    durationMillis = ((1f - progress.value) * 10000).toInt().coerceAtLeast(1),
                    easing = LinearEasing,
                ),
            )
            autoHidden = true
        }
    }

    val isVisible = shouldShow && (!autoHidden || controlsVisible)

    AnimatedVisibility(
        visible = isVisible,
        enter = fadeIn(tween(300)) + scaleIn(tween(300), initialScale = 0.8f),
        exit = fadeOut(tween(200)) + scaleOut(tween(200), targetScale = 0.8f),
        modifier = modifier,
    ) {
        val showCountdown = !(controlsVisible || autoHidden || dismissed)
        val remainingFraction = (1f - progress.value).coerceIn(0f, 1f)
        val barTrackColor = if (showCountdown) Color.White.copy(alpha = 0.18f) else Color.Transparent
        val barFillColor = if (showCountdown) Color.White.copy(alpha = 0.78f) else Color.Transparent
        val interactionSource = remember { MutableInteractionSource() }

        // Keep the visible pill slim (38.dp) while ensuring >= 44.dp touch target height on iOS.
        Box(
            modifier = Modifier
                .heightIn(min = SkipChipTouchMinHeight)
                .clickable(
                    enabled = canSkip,
                    interactionSource = interactionSource,
                    indication = null,
                ) { onSkip() },
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .width(IntrinsicSize.Max)
                    .height(SkipChipHeight)
                    .clip(SkipChipShape)
                    .background(SkipChipContainer)
                    .border(1.dp, Color.White.copy(alpha = 0.22f), SkipChipShape)
                    .indication(interactionSource, LocalIndication.current),
            ) {
                Row(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Default.SkipNext,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = skipLabel(lastType, lastSkipsToPostCredits),
                        color = Color.White,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        modifier = Modifier.padding(start = 8.dp),
                    )
                }
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp)
                        .height(2.dp)
                        .clip(RoundedCornerShape(1.dp))
                        .background(barTrackColor),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(remainingFraction)
                            .height(2.dp)
                            .background(barFillColor),
                    )
                }
            }
        }
    }
}

internal enum class SkipButtonLabelKind {
    INTRO,
    OUTRO,
    RECAP,
    MOVIE_CREDITS,
    TO_POST_CREDITS,
    GENERIC,
}

internal fun resolveSkipButtonLabelKind(type: String?, skipsToPostCredits: Boolean): SkipButtonLabelKind =
    when (type?.trim()?.lowercase()) {
        "intro", "op", "opening", "mixed-op" -> SkipButtonLabelKind.INTRO
        "outro", "ed", "ending", "mixed-ed", "credits" ->
            if (skipsToPostCredits) SkipButtonLabelKind.TO_POST_CREDITS else SkipButtonLabelKind.OUTRO
        "recap" -> SkipButtonLabelKind.RECAP
        "movie-credits" ->
            if (skipsToPostCredits) SkipButtonLabelKind.TO_POST_CREDITS else SkipButtonLabelKind.MOVIE_CREDITS
        else -> SkipButtonLabelKind.GENERIC
    }

@Composable
private fun skipLabel(type: String?, skipsToPostCredits: Boolean): String =
    when (resolveSkipButtonLabelKind(type, skipsToPostCredits)) {
        SkipButtonLabelKind.INTRO -> stringResource(Res.string.player_skip_intro)
        SkipButtonLabelKind.OUTRO -> stringResource(Res.string.player_skip_outro)
        SkipButtonLabelKind.RECAP -> stringResource(Res.string.player_skip_recap)
        SkipButtonLabelKind.MOVIE_CREDITS -> stringResource(Res.string.player_skip_movie_credits)
        SkipButtonLabelKind.TO_POST_CREDITS -> stringResource(Res.string.player_skip_to_post_credits)
        SkipButtonLabelKind.GENERIC -> stringResource(Res.string.player_skip)
    }
