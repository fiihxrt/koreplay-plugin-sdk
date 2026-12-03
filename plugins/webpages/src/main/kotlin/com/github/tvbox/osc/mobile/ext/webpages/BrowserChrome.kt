package com.github.tvbox.osc.mobile.ext.webpages

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.FullscreenExit
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.chrisbanes.haze.HazeState
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/**
 * Floating fullscreen chrome for the plugin's webview reader: a liquid-glass orb that docks to
 * an edge and expands into a liquid-glass action card. Uses the same [LiquidGlass] surface and
 * motion language as the rest of koreplay's premium floating chrome (cast sheet, peek tooltip,
 * nav glass) rather than a flat popup, in both portrait and landscape.
 *
 * Tint is deliberately dark/opaque (not a light frost): this chrome floats over arbitrary website
 * content of any brightness, and on hardware that can't run Haze's refraction shader (pre-Android
 * 13, or a software-rendered emulator) the "glass" is just this tint with a flat blur — it has to
 * stay legible on its own without relying on the shader actually running.
 */
@Composable
internal fun BrowserChrome(
    hazeState: HazeState,
    canGoBack: Boolean,
    onBack: () -> Unit,
    onReload: () -> Unit,
    onSwitchSite: () -> Unit,
    onExitFullscreen: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var xFraction by rememberSaveable { mutableFloatStateOf(1f) }
    var yFraction by rememberSaveable { mutableFloatStateOf(0.65f) }
    var expanded by remember { mutableStateOf(false) }
    var dragging by remember { mutableStateOf(false) }
    var idle by remember { mutableStateOf(false) }
    var interaction by remember { mutableIntStateOf(0) }

    LaunchedEffect(interaction, expanded, dragging) {
        idle = false
        if (!expanded && !dragging) {
            delay(2800)
            idle = true
        }
    }
    val alpha by animateFloatAsState(
        targetValue = if (idle) 0.55f else 1f,
        animationSpec = tween(250),
        label = "webpagesBallAlpha",
    )

    BoxWithConstraints(modifier.fillMaxSize().padding(10.dp)) {
        val density = LocalDensity.current
        val ballSize = minOf(42.dp, maxWidth, maxHeight).coerceAtLeast(0.dp)
        val ballPx = with(density) { ballSize.toPx() }
        val widthPx = with(density) { maxWidth.toPx() }
        val heightPx = with(density) { maxHeight.toPx() }
        val maxX = (widthPx - ballPx).coerceAtLeast(0f)
        val maxY = (heightPx - ballPx).coerceAtLeast(0f)
        val ballX by animateFloatAsState(
            targetValue = xFraction.coerceIn(0f, 1f) * maxX,
            animationSpec = if (dragging) snap() else spring(dampingRatio = 0.78f, stiffness = 480f),
            label = "webpagesBallDock",
        )
        val ballY = yFraction.coerceIn(0f, 1f) * maxY

        if (expanded) {
            Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { expanded = false } })
        }

        LiquidGlass(
            hazeState = hazeState,
            shape = CircleShape,
            tint = Color.Black.copy(alpha = 0.64f),
            light = false,
            modifier = Modifier
                .offset { IntOffset(ballX.roundToInt(), ballY.roundToInt()) }
                .size(ballSize)
                .graphicsLayer { this.alpha = alpha }
                .testTag("webpagesFloatingBall")
                .semantics {
                    contentDescription = "网页悬浮球"
                    stateDescription = if (expanded) "菜单已展开" else "可拖动，点击打开网页控制"
                }
                .pointerInput(maxX, maxY) {
                    fun dock() {
                        xFraction = if (xFraction < 0.5f) 0f else 1f
                        dragging = false
                        interaction++
                    }
                    detectDragGestures(
                        onDragStart = {
                            if (maxX > 0f) xFraction = ballX / maxX
                            dragging = true
                            expanded = false
                            interaction++
                        },
                        onDragEnd = { dock() },
                        onDragCancel = { dock() },
                    ) { change, amount ->
                        change.consume()
                        if (maxX > 0f) xFraction = (xFraction + amount.x / maxX).coerceIn(0f, 1f)
                        if (maxY > 0f) yFraction = (yFraction + amount.y / maxY).coerceIn(0f, 1f)
                    }
                }
                .modernClick(pressed = 0.90f, onClick = { expanded = !expanded; interaction++ }),
        ) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.MoreHoriz, contentDescription = null, tint = Color.White,
                    modifier = Modifier.size(20.dp))
            }
        }

        val wide = maxWidth > maxHeight
        val columns = if (wide) 4 else 2
        val cellSize = if (wide) 76.dp else 84.dp
        val rows = (4 + columns - 1) / columns
        // Exact grid size: Column/Row below carry NO outer padding of their own, so this
        // matches their laid-out size pixel for pixel — a mismatch here is what clips the
        // bottom row's labels.
        val menuWidth = cellSize * columns
        val menuHeight = cellSize * rows
        val menuWidthPx = with(density) { menuWidth.toPx() }
        val menuHeightPx = with(density) { menuHeight.toPx() }
        val gapPx = with(density) { 12.dp.toPx() }
        val menuX = (if (xFraction >= 0.5f) ballX + ballPx - menuWidthPx else ballX)
            .coerceIn(0f, (widthPx - menuWidthPx).coerceAtLeast(0f))
        val menuY = (if (ballY >= menuHeightPx + gapPx) ballY - menuHeightPx - gapPx
            else ballY + ballPx + gapPx)
            .coerceIn(0f, (heightPx - menuHeightPx).coerceAtLeast(0f))

        AnimatedVisibility(
            visible = expanded,
            enter = ModernPopEnter,
            exit = ModernPopExit,
            modifier = Modifier.offset { IntOffset(menuX.roundToInt(), menuY.roundToInt()) },
        ) {
            fun action(callback: () -> Unit) {
                expanded = false
                interaction++
                callback()
            }
            LiquidGlass(
                hazeState = hazeState,
                shape = RoundedCornerShape(28.dp),
                tint = Color.Black.copy(alpha = 0.70f),
                light = false,
                modifier = Modifier
                    .width(menuWidth)
                    .height(menuHeight)
                    .testTag("webpagesFloatingMenu")
                    .pointerInput(Unit) { detectTapGestures {} },
            ) {
                val icons = listOf(Icons.AutoMirrored.Rounded.ArrowBack, Icons.Rounded.Refresh, Icons.Rounded.SwapHoriz, Icons.Rounded.FullscreenExit)
                val labels = listOf("后退", "刷新", "切换站点", "退出全屏")
                val enabledFlags = listOf(canGoBack, true, true, true)
                val callbacks = listOf<() -> Unit>(
                    { action(onBack) }, { action(onReload) }, { action(onSwitchSite) }, { action(onExitFullscreen) },
                )
                Column(Modifier.fillMaxSize()) {
                    for (r in 0 until rows) {
                        Row(Modifier.fillMaxWidth().weight(1f)) {
                            for (col in 0 until columns) {
                                val i = r * columns + col
                                if (i < icons.size) {
                                    ChromeTile(labels[i], icons[i], enabledFlags[i], Modifier.weight(1f).fillMaxHeight(), callbacks[i])
                                } else {
                                    Box(Modifier.weight(1f).fillMaxHeight())
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ChromeTile(
    label: String,
    icon: ImageVector,
    enabled: Boolean,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    val alpha = if (enabled) 1f else 0.32f
    Column(
        modifier
            .modernClick(enabled = enabled, pressed = 0.92f, onClick = onClick)
            .padding(6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically),
    ) {
        Box(
            Modifier.size(34.dp).graphicsLayer { this.alpha = alpha }
                .background(Color.White.copy(alpha = 0.18f), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
        }
        Text(
            label,
            color = Color.White.copy(alpha = alpha),
            fontSize = 11.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
