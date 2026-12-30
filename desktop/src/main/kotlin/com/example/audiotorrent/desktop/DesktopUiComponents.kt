package com.example.audiotorrent.desktop

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.HorizontalScrollbar
import androidx.compose.foundation.TooltipArea
import androidx.compose.foundation.TooltipPlacement
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Tracks whether any text input field currently holds focus so global keyboard shortcuts
 * (Space, arrows, M, F, etc.) never hijack typing.
 */
class DesktopTextInputFocusTracker {
  private val focusedCount = mutableIntStateOf(0)
  val isTextInputFocused: Boolean get() = focusedCount.intValue > 0

  fun setFocused(wasFocused: Boolean, nowFocused: Boolean): Boolean {
    if (!wasFocused && nowFocused) focusedCount.intValue++
    else if (wasFocused && !nowFocused) focusedCount.intValue = (focusedCount.intValue - 1).coerceAtLeast(0)
    return nowFocused
  }
}

val LocalDesktopTextInputFocusTracker = staticCompositionLocalOf<DesktopTextInputFocusTracker?> { null }

/** Attach to every text field so typing cleanly suspends global player shortcuts. */
@Composable
fun Modifier.trackDesktopTextInputFocus(): Modifier {
  val tracker = LocalDesktopTextInputFocusTracker.current ?: return this
  val state = remember { BooleanArray(1) }
  androidx.compose.runtime.DisposableEffect(tracker) {
    onDispose {
      if (state[0]) {
        state[0] = tracker.setFocused(true, false)
      }
    }
  }
  return this.onFocusChanged { focusState ->
    state[0] = tracker.setFocused(state[0], focusState.isFocused)
  }
}

fun Modifier.handPointer(enabled: Boolean = true): Modifier =
  if (enabled) pointerHoverIcon(PointerIcon.Hand) else this

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun DesktopTooltip(
  text: String,
  modifier: Modifier = Modifier,
  delayMillis: Int = 450,
  content: @Composable () -> Unit,
) {
  TooltipArea(
    tooltip = {
      Surface(
        shape = RoundedCornerShape(6.dp),
        color = MaterialTheme.colorScheme.inverseSurface,
        shadowElevation = 4.dp,
        modifier = Modifier.shadow(2.dp, RoundedCornerShape(6.dp)),
      ) {
        Text(
          text = text,
          style = MaterialTheme.typography.labelSmall,
          color = MaterialTheme.colorScheme.inverseOnSurface,
          modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
        )
      }
    },
    delayMillis = delayMillis,
    tooltipPlacement = TooltipPlacement.CursorPoint(offset = DpOffset(0.dp, 18.dp)),
    modifier = modifier,
    content = content,
  )
}

/**
 * Desktop-friendly horizontal shelf with mouse-hover chevron scroll arrows and subtle horizontal
 * scrollbar so mouse users can smoothly glide through Discover and History without trackpads.
 */
@Composable
fun DesktopHorizontalShelf(
  modifier: Modifier = Modifier,
  state: LazyListState = rememberLazyListState(),
  contentPadding: PaddingValues = PaddingValues(0.dp),
  itemSpacing: Dp = 12.dp,
  scrollStepPx: Float = 480f,
  content: LazyListScope.() -> Unit,
) {
  val scope = rememberCoroutineScope()
  val hoverSource = remember { MutableInteractionSource() }
  val hovered by hoverSource.collectIsHoveredAsState()
  val canBack by remember(state) { derivedStateOf { state.canScrollBackward } }
  val canForward by remember(state) { derivedStateOf { state.canScrollForward } }

  Column(modifier = modifier.fillMaxWidth().hoverable(hoverSource), verticalArrangement = Arrangement.spacedBy(4.dp)) {
    Box(Modifier.fillMaxWidth()) {
      LazyRow(
        state = state,
        contentPadding = contentPadding,
        horizontalArrangement = Arrangement.spacedBy(itemSpacing),
        modifier = Modifier.fillMaxWidth(),
        content = content,
      )

      androidx.compose.animation.AnimatedVisibility(
        visible = canBack && hovered,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = Modifier.align(Alignment.CenterStart).padding(start = 4.dp),
      ) {
        ShelfScrollButton(
          icon = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
          description = "Scroll left",
          onClick = { scope.launch { state.animateScrollBy(-scrollStepPx) } },
        )
      }

      androidx.compose.animation.AnimatedVisibility(
        visible = canForward && hovered,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = Modifier.align(Alignment.CenterEnd).padding(end = 4.dp),
      ) {
        ShelfScrollButton(
          icon = Icons.AutoMirrored.Filled.KeyboardArrowRight,
          description = "Scroll right",
          onClick = { scope.launch { state.animateScrollBy(scrollStepPx) } },
        )
      }
    }

    if (canBack || canForward) {
      HorizontalScrollbar(
        adapter = rememberScrollbarAdapter(state),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 2.dp),
      )
    }
  }
}

@Composable
private fun ShelfScrollButton(
  icon: androidx.compose.ui.graphics.vector.ImageVector,
  description: String,
  onClick: () -> Unit,
) {
  Surface(
    onClick = onClick,
    shape = CircleShape,
    color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.94f),
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    shadowElevation = 4.dp,
    modifier = Modifier.size(34.dp).handPointer(),
  ) {
    Box(contentAlignment = Alignment.Center) {
      Icon(icon, contentDescription = description, tint = MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(20.dp))
    }
  }
}

/** Wraps any vertically scrolling list with a sleek desktop [VerticalScrollbar] on the right edge. */
@Composable
fun DesktopVerticalScrollContainer(
  listState: LazyListState,
  modifier: Modifier = Modifier,
  scrollbarPadding: PaddingValues = PaddingValues(end = 2.dp, top = 4.dp, bottom = 4.dp),
  content: @Composable BoxScope.() -> Unit,
) {
  Box(modifier = modifier) {
    content()
    VerticalScrollbar(
      adapter = rememberScrollbarAdapter(listState),
      modifier = Modifier
        .align(Alignment.CenterEnd)
        .fillMaxHeight()
        .padding(scrollbarPadding),
    )
  }
}

/**
 * Sleek desktop-proportioned slider (4.5 dp track + 13 dp circular thumb) replacing Material3
 * Expressive's oversized mobile 16 dp track / 44 dp vertical bar handle.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DesktopSlimSlider(
  value: Float,
  onValueChange: (Float) -> Unit,
  modifier: Modifier = Modifier,
  enabled: Boolean = true,
  valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
  steps: Int = 0,
  onValueChangeFinished: (() -> Unit)? = null,
) {
  val interaction = remember { MutableInteractionSource() }
  val activeColor = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.25f)
  val trackBg = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = if (enabled) 0.22f else 0.12f)
  val surfaceColor = MaterialTheme.colorScheme.surface

  Slider(
    value = value,
    onValueChange = onValueChange,
    onValueChangeFinished = onValueChangeFinished,
    enabled = enabled,
    valueRange = valueRange,
    steps = steps,
    interactionSource = interaction,
    thumb = {
      Box(
        modifier = Modifier
          .size(13.dp)
          .clip(CircleShape)
          .background(activeColor)
          .border(1.5.dp, surfaceColor, CircleShape),
      )
    },
    track = { sliderState ->
      val span = (sliderState.valueRange.endInclusive - sliderState.valueRange.start).coerceAtLeast(1e-6f)
      val fraction = ((sliderState.value - sliderState.valueRange.start) / span).coerceIn(0f, 1f)
      Box(
        modifier = Modifier.fillMaxWidth().height(16.dp),
        contentAlignment = Alignment.CenterStart,
      ) {
        Box(
          modifier = Modifier
            .fillMaxWidth()
            .height(4.5.dp)
            .clip(CircleShape)
            .background(trackBg),
        )
        Box(
          modifier = Modifier
            .fillMaxWidth(fraction)
            .height(4.5.dp)
            .clip(CircleShape)
            .background(activeColor),
        )
      }
    },
    modifier = modifier.height(24.dp).handPointer(),
  )
}

/** Crisp custom typographic T + mini settings gear vector matching Android's reader header glyph. */
@Composable
fun TextSettingsGlyph(tint: Color, modifier: Modifier = Modifier) {
  Canvas(modifier.size(20.dp)) {
    val stroke = 1.65.dp.toPx()
    val fine = 1.25.dp.toPx()
    val w = size.width
    val h = size.height

    val tLeft = w * 0.14f
    val tRight = w * 0.58f
    val tTop = h * 0.18f
    val tCenterX = (tLeft + tRight) * 0.5f
    val tBottom = h * 0.72f
    drawLine(tint, Offset(tLeft, tTop), Offset(tRight, tTop), strokeWidth = stroke, cap = StrokeCap.Round)
    drawLine(tint, Offset(tLeft, tTop), Offset(tLeft, tTop + h * 0.08f), strokeWidth = fine, cap = StrokeCap.Round)
    drawLine(tint, Offset(tRight, tTop), Offset(tRight, tTop + h * 0.08f), strokeWidth = fine, cap = StrokeCap.Round)
    drawLine(tint, Offset(tCenterX, tTop), Offset(tCenterX, tBottom), strokeWidth = stroke, cap = StrokeCap.Round)
    drawLine(tint, Offset(tCenterX - w * 0.10f, tBottom), Offset(tCenterX + w * 0.10f, tBottom), strokeWidth = fine, cap = StrokeCap.Round)

    val cx = w * 0.75f
    val cy = h * 0.73f
    val ringR = w * 0.145f
    val toothOut = w * 0.215f
    drawCircle(tint, radius = ringR, center = Offset(cx, cy), style = Stroke(width = fine))
    for (i in 0 until 6) {
      val angle = i * PI / 3.0
      val cosA = cos(angle).toFloat()
      val sinA = sin(angle).toFloat()
      drawLine(
        color = tint,
        start = Offset(cx + cosA * ringR, cy + sinA * ringR),
        end = Offset(cx + cosA * toothOut, cy + sinA * toothOut),
        strokeWidth = fine,
        cap = StrokeCap.Round,
      )
    }
  }
}
