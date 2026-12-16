package app.telemote.designsystem

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.telemote.designsystem.generated.Tokens

/**
 * The direction pad: four arrow segments around an OK button. It stays left-to-right in every
 * language (physical direction). Pass null for [select] on a TV without an OK key.
 *
 * Touches are hit-tested on the round shape: each part answers inside its own outline, and the
 * gaps belong to the nearest part, so there are no dead spots. A finger that slides off its part
 * (beyond the touch slop) cancels the press, as on a key.
 */
@Composable
fun RemoteDPad(
    select: RemoteControlAction?,
    selectTitle: String,
    direction: (DPadDirection) -> RemoteControlAction,
    modifier: Modifier = Modifier,
    diameter: Dp = Tokens.Size.dpadDiameter.dp,
) {
    val geometry = remember(diameter) { DPadGeometry(diameter.value.toDouble()) }
    val haptics = LocalHaptics.current
    val delay = LocalRemotePressDelay.current
    val colors = TelemoteTheme.colors
    val currentSelect by rememberUpdatedState(select)
    val currentDirection by rememberUpdatedState(direction)
    var touched by remember { mutableStateOf<DPadTarget?>(null) }
    val touch = remember { TouchedPart() }
    val reporter = remember(haptics) { PressReporter(haptics) { isPressed -> touched = if (isPressed) touch.target else null } }

    fun actionFor(target: DPadTarget): RemoteControlAction? =
        when (target) {
            DPadTarget.Select -> currentSelect
            is DPadTarget.Segment -> currentDirection(target.direction)
        }

    PhysicalDirection {
        Box(
            modifier = modifier
                .size(diameter)
                .pointerInput(geometry, reporter, delay) {
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        val target = geometry.target(down.position.toPadPoint(this)) ?: return@awaitEachGesture
                        val first = actionFor(target) ?: return@awaitEachGesture
                        touch.target = target
                        val slop = viewConfiguration.touchSlop / density
                        trackPress(down, delay, reporter, { actionFor(target) ?: first }) {
                            awaitRelease(down.id, target, geometry, slop.toDouble(), this@pointerInput)
                        }
                    }
                },
        ) {
            Box(
                Modifier
                    .size(diameter)
                    .shadow(6.dp, CircleShape, clip = false, ambientColor = colors.shadow, spotColor = colors.shadow)
                    .background(colors.remoteButton, CircleShape),
            )
            for (segment in DPadDirection.entries) {
                DPadSegment(
                    geometry = geometry,
                    segment = segment,
                    action = currentDirection(segment),
                    isTouched = touched == DPadTarget.Segment(segment),
                )
            }
            Box(Modifier.size(diameter).border(1.5.dp, colors.dpadRing.copy(alpha = 0.5f), CircleShape))
            select?.let { action ->
                DPadSelect(geometry, action, selectTitle, isTouched = touched == DPadTarget.Select)
            }
        }
    }
}

/** The part a finger is on, set when the gesture starts (not observed). */
private class TouchedPart {
    var target: DPadTarget? = null
}

/** One segment: its fill and arrow, TalkBack and hardware keys. Touches go to the whole pad. */
@Composable
private fun DPadSegment(geometry: DPadGeometry, segment: DPadDirection, action: RemoteControlAction, isTouched: Boolean) {
    val frame = geometry.frame(segment)
    val shape = remember(geometry, segment) { PolygonShape(geometry.normalizedOutline(segment)) }
    val labelOffset = geometry.labelOffset(segment)
    PartBox(
        action = action,
        shape = shape,
        prominence = RemoteKeyProminence.Standard,
        isTouched = isTouched,
        modifier = Modifier
            .absoluteOffset(frame.left.dp, frame.top.dp)
            .size(frame.width.dp, frame.height.dp),
    ) {
        Box(
            modifier = Modifier
                .align(Alignment.Center)
                .absoluteOffset(labelOffset.x.dp, labelOffset.y.dp)
                .size(SEGMENT_SYMBOL_SLOT.dp),
            contentAlignment = Alignment.Center,
        ) {
            RemoteSymbol(segment.icon)
        }
    }
}

/** The OK button in the middle. Its word stops growing at [CAPPED_FONT_SCALE]; TalkBack reads it at any size. */
@Composable
private fun DPadSelect(geometry: DPadGeometry, action: RemoteControlAction, title: String, isTouched: Boolean) {
    val offset = (geometry.outerRadius - geometry.centerDiameter / 2).dp
    PartBox(
        action = action,
        shape = CircleShape,
        prominence = RemoteKeyProminence.Accent,
        isTouched = isTouched,
        modifier = Modifier
            .absoluteOffset(offset, offset)
            .size(geometry.centerDiameter.dp),
    ) {
        CappedFontScale {
            val style = Tokens.Typography.headline.textStyle
            Text(
                text = title,
                style = style,
                maxLines = 1,
                textAlign = TextAlign.Center,
                autoSize = TextAutoSize.StepBased(minFontSize = 10.sp, maxFontSize = style.fontSize),
                modifier = Modifier.align(Alignment.Center).padding(Tokens.Spacing.sm.dp),
            )
        }
    }
}

/** A part of the pad: drawn like a key, pressed by the pad's touch handler or by a hardware key. */
@Composable
private fun PartBox(
    action: RemoteControlAction,
    shape: Shape,
    prominence: RemoteKeyProminence,
    isTouched: Boolean,
    modifier: Modifier,
    content: @Composable androidx.compose.foundation.layout.BoxScope.() -> Unit,
) {
    val haptics = LocalHaptics.current
    val current by rememberUpdatedState(action)
    var isKeyPressed by remember { mutableStateOf(false) }
    var isFocused by remember { mutableStateOf(false) }
    val keyReporter = remember(haptics) { PressReporter(haptics) { isKeyPressed = it } }
    val look = rememberKeyLook(prominence, isPressed = isTouched || isKeyPressed, isFocused = isFocused)
    Box(
        modifier = modifier
            .remoteSemantics(action, mergesDescendants = true) { current.onActivate() }
            .remoteKeys(keyReporter, onFocusChange = { isFocused = it }) { current }
            .keyBody(shape, look),
    ) {
        RemoteKeyContent(prominence) { content() }
    }
}

/** The square an arrow is centered in: as large as a symbol gets ([RemoteSymbol]). */
private const val SEGMENT_SYMBOL_SLOT = 36f

private fun Offset.toPadPoint(density: Density): PadPoint = PadPoint((x / density.density).toDouble(), (y / density.density).toDouble())

/**
 * Waits for the finger [pointer] to lift while it stays on [target] (the change), or to leave it,
 * be taken by a scroll or vanish (null).
 */
private suspend fun AwaitPointerEventScope.awaitRelease(
    pointer: PointerId,
    target: DPadTarget,
    geometry: DPadGeometry,
    slop: Double,
    density: Density,
): PointerInputChange? {
    while (true) {
        val event = awaitPointerEvent(PointerEventPass.Main)
        val change = event.changes.firstOrNull { it.id == pointer } ?: return null
        if (change.changedToUp()) return change
        if (change.isConsumed || !geometry.isOn(target, change.position.toPadPoint(density), slop)) return null
        val check = awaitPointerEvent(PointerEventPass.Final)
        if (check.changes.any { it.id == pointer && it.isConsumed }) return null
    }
}
