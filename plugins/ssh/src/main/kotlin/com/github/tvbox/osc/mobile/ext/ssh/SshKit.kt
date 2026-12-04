package com.github.tvbox.osc.mobile.ext.ssh

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraintsScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Self-contained design kit for the SSH plugin's own screens — a sibling of the webpages
 * plugin's ModernKit, tuned for a dense, data-heavy "server console" surface rather than a
 * content browser. Everything here reads off [MaterialTheme.colorScheme] so it tracks the
 * host app's light/dark theme instead of hardcoding colors.
 */
@Immutable
internal data class SshPalette(
    val dark: Boolean,
    val fill: Color,
    val fillStrong: Color,
    val separator: Color,
    val label: Color,
    val secondary: Color,
    val tertiary: Color,
    val accent: Color,
    val onAccent: Color,
    val accentSoft: Color,
    val good: Color,
    val warn: Color,
    val bad: Color,
)

@Composable
@ReadOnlyComposable
internal fun sshPalette(): SshPalette {
    val scheme = MaterialTheme.colorScheme
    val dark = scheme.background.luminance() < 0.4f
    val base = if (dark) Color.White else Color.Black
    return SshPalette(
        dark = dark,
        fill = base.copy(alpha = if (dark) 0.10f else 0.055f),
        fillStrong = base.copy(alpha = if (dark) 0.20f else 0.10f),
        separator = base.copy(alpha = if (dark) 0.14f else 0.09f),
        label = scheme.onSurface,
        secondary = scheme.onSurface.copy(alpha = 0.62f),
        tertiary = scheme.onSurface.copy(alpha = 0.38f),
        accent = scheme.primary,
        onAccent = scheme.onPrimary,
        accentSoft = scheme.primary.copy(alpha = if (dark) 0.22f else 0.12f),
        good = if (dark) Color(0xFF4ADE80) else Color(0xFF16A34A),
        warn = if (dark) Color(0xFFFBBF24) else Color(0xFFB45309),
        bad = if (dark) Color(0xFFFF6B6B) else Color(0xFFDC2626),
    )
}

internal object SshTokens {
    val CardRadius = 18.dp
    val FieldRadius = 14.dp
    val Gap = 12.dp
}

/** Green below [warnAt], amber below [badAt], red at or above it. */
internal fun SshPalette.levelColor(fraction: Double?, warnAt: Double = 0.75, badAt: Double = 0.9): Color = when {
    fraction == null -> tertiary
    fraction >= badAt -> bad
    fraction >= warnAt -> warn
    else -> good
}

// ================================================================ Interaction

internal fun Modifier.sshPressScale(source: MutableInteractionSource, pressed: Float = 0.96f): Modifier = composed {
    val isPressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(
        if (isPressed) pressed else 1f,
        spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium),
        label = "sshPressScale",
    )
    graphicsLayer { scaleX = scale; scaleY = scale }
}

@OptIn(ExperimentalFoundationApi::class)
internal fun Modifier.sshClick(
    enabled: Boolean = true,
    pressed: Float = 0.96f,
    role: Role? = Role.Button,
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit,
): Modifier = composed {
    val source = remember { MutableInteractionSource() }
    sshPressScale(source, pressed).combinedClickable(
        interactionSource = source, indication = null, enabled = enabled,
        role = role, onLongClick = onLongClick, onClick = onClick,
    )
}

internal fun Modifier.sshRowClick(enabled: Boolean = true, onClick: () -> Unit): Modifier = composed {
    val source = remember { MutableInteractionSource() }
    val isPressed by source.collectIsPressedAsState()
    val palette = sshPalette()
    val bg by animateColorAsState(
        if (isPressed) palette.fillStrong else Color.Transparent,
        tween(if (isPressed) 0 else 220), label = "sshRowPress",
    )
    background(bg).clickable(interactionSource = source, indication = null, enabled = enabled, onClick = onClick)
}

// ================================================================ Controls

@Composable
internal fun SshButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    destructive: Boolean = false,
    height: Dp = 48.dp,
) {
    val palette = sshPalette()
    val bg = if (!enabled) palette.fill else if (destructive) palette.bad else palette.accent
    val fg = if (!enabled) palette.tertiary else if (destructive) Color.White else palette.onAccent
    Row(
        modifier.height(height).sshClick(enabled = enabled, onClick = onClick)
            .clip(RoundedCornerShape(999.dp)).background(bg).padding(horizontal = 22.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) { Icon(icon, null, tint = fg, modifier = Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)) }
        Text(text, color = fg, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

@Composable
internal fun SshSoftPill(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    selected: Boolean = false,
) {
    val palette = sshPalette()
    val bg = if (selected) palette.accentSoft else palette.fill
    val fg = if (selected) palette.accent else palette.secondary
    Row(
        modifier.height(34.dp).sshClick(pressed = 0.94f, onClick = onClick)
            .clip(RoundedCornerShape(999.dp)).background(bg).padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) { Icon(icon, null, tint = fg, modifier = Modifier.size(15.dp)); Spacer(Modifier.width(5.dp)) }
        Text(text, color = fg, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

@Composable
internal fun SshIconButton(
    icon: ImageVector,
    contentDescription: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 40.dp,
    iconSize: Dp = 19.dp,
    tint: Color = sshPalette().label,
    enabled: Boolean = true,
) {
    val palette = sshPalette()
    Box(
        modifier.size(size).sshClick(enabled = enabled, pressed = 0.88f, onClick = onClick)
            .clip(CircleShape).background(palette.fill),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription, tint = if (enabled) tint else tint.copy(alpha = 0.35f), modifier = Modifier.size(iconSize))
    }
}

@Composable
internal fun SshHairline(modifier: Modifier = Modifier, start: Dp = 0.dp) {
    Box(modifier.fillMaxWidth().padding(start = start).height(0.6.dp).background(sshPalette().separator))
}

@Composable
internal fun SshCard(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val palette = sshPalette()
    Box(
        modifier.clip(RoundedCornerShape(SshTokens.CardRadius))
            .background(palette.fill)
            .border(1.dp, palette.separator, RoundedCornerShape(SshTokens.CardRadius)),
    ) { Column(Modifier.fillMaxWidth()) { content() } }
}

@Composable
internal fun SshStatusDot(color: Color, modifier: Modifier = Modifier, size: Dp = 9.dp) {
    Box(modifier.size(size).clip(CircleShape).background(color))
}

/** Small rounded-rect badge for text status ("在线", "离线", "处理中"...). */
@Composable
internal fun SshBadge(text: String, color: Color, modifier: Modifier = Modifier) {
    Box(modifier.clip(RoundedCornerShape(999.dp)).background(color.copy(alpha = 0.16f)).padding(horizontal = 9.dp, vertical = 3.dp)) {
        Text(text, color = color, fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}

/** Two-pill action footer: a soft dismiss pill and a solid confirm pill (accent or destructive). */
@Composable
internal fun SshDialogActions(
    dismissLabel: String,
    confirmLabel: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
    destructive: Boolean = false,
    confirmEnabled: Boolean = true,
) {
    val palette = sshPalette()
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(
            Modifier.weight(1f).height(46.dp).sshClick(pressed = 0.95f, onClick = onDismiss)
                .clip(RoundedCornerShape(14.dp)).background(palette.fill),
            contentAlignment = Alignment.Center,
        ) { Text(dismissLabel, color = palette.label, fontSize = 15.sp, fontWeight = FontWeight.SemiBold) }
        val confirmBg = if (!confirmEnabled) palette.fill else if (destructive) palette.bad else palette.accent
        val confirmFg = if (!confirmEnabled) palette.tertiary else if (destructive) Color.White else palette.onAccent
        Box(
            Modifier.weight(1f).height(46.dp).sshClick(enabled = confirmEnabled, pressed = 0.95f, onClick = onConfirm)
                .clip(RoundedCornerShape(14.dp)).background(confirmBg),
            contentAlignment = Alignment.Center,
        ) { Text(confirmLabel, color = confirmFg, fontSize = 15.sp, fontWeight = FontWeight.Bold) }
    }
}

/**
 * A segmented control for switching between a small, fixed set of sections (Files / Overview /
 * Containers / Transfers). Replaces a plain underline tab row with a pill that slides under the
 * selected label — the shape most "polished console" apps use for a primary section switch.
 */
@Composable
internal fun <T> SshSegmentedTabs(
    items: List<T>,
    selected: T,
    onSelect: (T) -> Unit,
    label: (T) -> String,
    modifier: Modifier = Modifier,
    badge: (T) -> Int? = { null },
    alert: (T) -> Boolean = { false },
) {
    val palette = sshPalette()
    Row(
        modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(palette.fill).padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        for (item in items) {
            val isSelected = item == selected
            val bg by animateColorAsState(if (isSelected) palette.accent else Color.Transparent, tween(180), label = "segBg")
            val fg = if (isSelected) palette.onAccent else palette.secondary
            Row(
                Modifier.weight(1f).heightIn(min = 44.dp).sshClick(pressed = 0.97f, onClick = { onSelect(item) })
                    .clip(RoundedCornerShape(13.dp)).background(bg),
                horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
            ) {
                val count = badge(item)
                Text(
                    if (count != null && count > 0) "${label(item)} ($count)" else label(item),
                    color = fg, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
                )
                if (alert(item) && !isSelected) {
                    Spacer(Modifier.width(5.dp))
                    SshStatusDot(palette.bad, size = 6.dp)
                }
            }
        }
    }
}

/**
 * A circular usage gauge drawn with a plain [Canvas] arc — no charting dependency needed for a
 * single-value ring. `fraction` is 0f..1f or null when the value is unknown.
 */
@Composable
internal fun SshRingGauge(
    fraction: Double?,
    label: String,
    modifier: Modifier = Modifier,
    size: Dp = 84.dp,
    stroke: Dp = 9.dp,
    valueText: String? = null,
    warnAt: Double = 0.75,
    badAt: Double = 0.9,
) {
    val palette = sshPalette()
    val color = palette.levelColor(fraction, warnAt, badAt)
    val animated by animateFloatAsState((fraction ?: 0.0).toFloat().coerceIn(0f, 1f), tween(650), label = "ring")
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(size), contentAlignment = Alignment.Center) {
            Canvas(Modifier.size(size)) {
                val strokePx = stroke.toPx()
                val arcSize = Size(size.toPx() - strokePx, size.toPx() - strokePx)
                val topLeft = Offset(strokePx / 2, strokePx / 2)
                drawArc(
                    color = palette.fillStrong, startAngle = -90f, sweepAngle = 360f, useCenter = false,
                    topLeft = topLeft, size = arcSize, style = Stroke(strokePx, cap = StrokeCap.Round),
                )
                if (fraction != null) drawArc(
                    color = color, startAngle = -90f, sweepAngle = 360f * animated, useCenter = false,
                    topLeft = topLeft, size = arcSize, style = Stroke(strokePx, cap = StrokeCap.Round),
                )
            }
            Text(
                valueText ?: (fraction?.let { "${Math.round(it * 1000) / 10.0}%" } ?: "—"),
                fontSize = 15.sp, fontWeight = FontWeight.Bold, color = palette.label,
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(label, fontSize = 12.sp, color = palette.secondary, fontWeight = FontWeight.Medium)
    }
}

/** A labeled horizontal usage bar — the "wide panel" counterpart of [SshRingGauge]. */
@Composable
internal fun SshLevelBar(
    label: String,
    fraction: Double?,
    modifier: Modifier = Modifier,
    valueText: String? = null,
    warnAt: Double = 0.75,
    badAt: Double = 0.9,
) {
    val palette = sshPalette()
    val color = palette.levelColor(fraction, warnAt, badAt)
    val animated by animateFloatAsState((fraction ?: 0.0).toFloat().coerceIn(0f, 1f), tween(650), label = "bar")
    Column(modifier) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, fontSize = 13.sp, color = palette.secondary, fontWeight = FontWeight.Medium)
            Text(
                valueText ?: (fraction?.let { "${Math.round(it * 1000) / 10.0}%" } ?: "—"),
                fontSize = 13.sp, color = palette.label, fontWeight = FontWeight.Bold,
            )
        }
        Spacer(Modifier.height(6.dp))
        Box(Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(999.dp)).background(palette.fillStrong)) {
            if (fraction != null) Box(
                Modifier.fillMaxWidth(animated.coerceIn(0f, 1f)).height(8.dp)
                    .clip(RoundedCornerShape(999.dp)).background(color),
            )
        }
    }
}

@Composable
internal fun SshSectionTitle(text: String, modifier: Modifier = Modifier, trailing: @Composable (() -> Unit)? = null) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        Text(text, fontSize = 16.sp, fontWeight = FontWeight.Bold, color = sshPalette().label)
        trailing?.invoke()
    }
}

@Composable
internal fun SshWarningStrip(text: String, modifier: Modifier = Modifier) {
    val palette = sshPalette()
    Row(
        modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(palette.bad.copy(alpha = 0.14f))
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.WarningAmber, null, tint = palette.bad, modifier = Modifier.size(17.dp))
        Spacer(Modifier.width(8.dp))
        Text(text, color = palette.bad, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
    }
}

/** True when the current layout should use a wide, multi-pane arrangement. */
@Composable
internal fun BoxWithConstraintsScope.sshWide(): Boolean = maxWidth >= 720.dp || (maxWidth >= 600.dp && maxWidth > maxHeight)
