package com.github.tvbox.osc.mobile.ext.webpages

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.border
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * A small, self-contained port of the host app's "Modern" (iOS-flavored) design kit —
 * press-scale interactions, soft translucent fills derived from the live theme, hairline
 * separators, pill buttons — so this plugin's own surfaces (sheets, lists, dialogs, floating
 * chrome) read as part of koreplay rather than generic default Material. The host's own kit
 * lives in its app module and is not on the plugin's compile classpath, so the pieces this
 * screen needs are reproduced here against [MaterialTheme.colorScheme] directly.
 */
@Immutable
internal data class ModernPalette(
    val dark: Boolean,
    val card: Color,
    val fill: Color,
    val fillStrong: Color,
    val separator: Color,
    val label: Color,
    val secondary: Color,
    val tertiary: Color,
    val accent: Color,
    val onAccent: Color,
    val accentSoft: Color,
)

@Composable
@ReadOnlyComposable
internal fun modernPalette(): ModernPalette {
    val scheme = MaterialTheme.colorScheme
    val dark = scheme.background.luminance() < 0.4f
    val base = if (dark) Color.White else Color.Black
    return ModernPalette(
        dark = dark,
        card = scheme.surface,
        fill = base.copy(alpha = if (dark) 0.10f else 0.055f),
        fillStrong = base.copy(alpha = if (dark) 0.20f else 0.10f),
        separator = base.copy(alpha = if (dark) 0.14f else 0.09f),
        label = scheme.onSurface,
        secondary = scheme.onSurface.copy(alpha = 0.62f),
        tertiary = scheme.onSurface.copy(alpha = 0.38f),
        accent = scheme.primary,
        onAccent = scheme.onPrimary,
        accentSoft = scheme.primary.copy(alpha = if (dark) 0.22f else 0.12f),
    )
}

internal object ModernTokens {
    val SheetRadius = 22.dp
    val CardRadius = 16.dp
    val FieldHeight = 44.dp

    val LargeTitle = 20.sp
    val Headline = 16.sp
    val Body = 15.sp
    val Subhead = 14.sp
    val Footnote = 12.sp
}

// ================================================================ Interaction

/** Press-and-settle spring scale (no ripple) — the hand-feel the rest of koreplay uses. */
internal fun Modifier.pressScale(source: MutableInteractionSource, pressed: Float = 0.96f): Modifier = composed {
    val isPressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(
        if (isPressed) pressed else 1f,
        spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium),
        label = "pressScale",
    )
    graphicsLayer { scaleX = scale; scaleY = scale }
}

@OptIn(ExperimentalFoundationApi::class)
internal fun Modifier.modernClick(
    enabled: Boolean = true,
    pressed: Float = 0.96f,
    role: Role? = Role.Button,
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit,
): Modifier = composed {
    val source = remember { MutableInteractionSource() }
    pressScale(source, pressed).combinedClickable(
        interactionSource = source,
        indication = null,
        enabled = enabled,
        role = role,
        onLongClick = onLongClick,
        onClick = onClick,
    )
}

/** List-row press: the whole row dims briefly instead of scaling (iOS table-row feel). */
internal fun Modifier.rowClick(enabled: Boolean = true, onClick: () -> Unit): Modifier = composed {
    val source = remember { MutableInteractionSource() }
    val isPressed by source.collectIsPressedAsState()
    val palette = modernPalette()
    val bg by animateColorAsState(
        if (isPressed) palette.fillStrong else Color.Transparent,
        tween(if (isPressed) 0 else 220),
        label = "rowPress",
    )
    background(bg).clickable(interactionSource = source, indication = null, enabled = enabled, onClick = onClick)
}

// ================================================================ Controls

@Composable
internal fun ModernIconButton(
    icon: ImageVector,
    contentDescription: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 36.dp,
    iconSize: Dp = 19.dp,
    tint: Color = modernPalette().label,
    enabled: Boolean = true,
) {
    val palette = modernPalette()
    Box(
        modifier
            .size(size)
            .modernClick(enabled = enabled, pressed = 0.88f, onClick = onClick)
            .clip(CircleShape)
            .background(palette.fill),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription, tint = if (enabled) tint else tint.copy(alpha = 0.35f), modifier = Modifier.size(iconSize))
    }
}

/** Accent-filled pill action — the one prominent call to action per screen. */
@Composable
internal fun ModernButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    height: Dp = 44.dp,
) {
    val palette = modernPalette()
    Row(
        modifier
            .height(height)
            .modernClick(onClick = onClick)
            .clip(RoundedCornerShape(999.dp))
            .background(palette.accent)
            .padding(horizontal = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(icon, null, tint = palette.onAccent, modifier = Modifier.size(17.dp))
            Spacer(Modifier.width(6.dp))
        }
        Text(text, color = palette.onAccent, fontSize = ModernTokens.Body, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

/** Small pill, e.g. a sheet header's "add" action — soft fill, accent text. */
@Composable
internal fun ModernSoftPill(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, icon: ImageVector? = null) {
    val palette = modernPalette()
    Row(
        modifier
            .height(32.dp)
            .modernClick(pressed = 0.94f, onClick = onClick)
            .clip(RoundedCornerShape(999.dp))
            .background(palette.accentSoft)
            .padding(horizontal = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(icon, null, tint = palette.accent, modifier = Modifier.size(15.dp))
            Spacer(Modifier.width(5.dp))
        }
        Text(text, color = palette.accent, fontSize = ModernTokens.Footnote, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

@Composable
internal fun Hairline(modifier: Modifier = Modifier, start: Dp = 0.dp) {
    Box(modifier.fillMaxWidth().padding(start = start).height(0.6.dp).background(modernPalette().separator))
}

/**
 * Labeled form field in the iOS-forms idiom: a small caption above a bordered, icon-led field
 * — not a floating-label fill. Built on [BasicTextField] so every inset is deliberate; a
 * hairline border (not just a tonal fill) is what keeps the field legible as its own shape
 * even against a card background close to the same tone, which a flat fill alone does not.
 */
@Composable
internal fun ModernLabeledField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    icon: ImageVector,
    modifier: Modifier = Modifier,
    singleLine: Boolean = true,
    minLines: Int = 1,
    maxLines: Int = 1,
    isError: Boolean = false,
) {
    val palette = modernPalette()
    val borderColor = if (isError) Color(0xFFFF3B30).copy(alpha = 0.55f) else palette.separator
    Column(modifier.fillMaxWidth()) {
        Text(
            label,
            color = if (isError) Color(0xFFFF3B30) else palette.secondary,
            fontSize = ModernTokens.Footnote,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(start = 4.dp, bottom = 6.dp),
        )
        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(palette.fill)
                .border(1.dp, borderColor, RoundedCornerShape(14.dp))
                .padding(horizontal = 13.dp, vertical = 12.dp),
        ) {
            Icon(icon, null, tint = palette.tertiary, modifier = Modifier.size(18.dp).padding(top = 1.dp))
            Spacer(Modifier.width(10.dp))
            BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = singleLine,
            minLines = minLines,
            maxLines = maxLines,
            textStyle = TextStyle(color = palette.label, fontSize = ModernTokens.Body),
            cursorBrush = SolidColor(palette.accent),
            modifier = Modifier.weight(1f),
            decorationBox = { inner ->
                Box {
                    if (value.isEmpty()) {
                        Text(placeholder, color = palette.tertiary, fontSize = ModernTokens.Body)
                    }
                    inner()
                }
            },
            )
        }
    }
}

/**
 * Two-pill action footer shared by the remove-confirm and add/edit dialogs: a soft-fill
 * "ghost" button for the dismissive action and a solid-fill accent (or destructive-red) pill
 * for the confirming one. Each has real button weight — a filled, clipped, pressable shape —
 * rather than a hairline-split row of bare text, which reads as two links floating in empty
 * space instead of two buttons.
 */
@Composable
internal fun ModernDialogActions(
    dismissLabel: String,
    confirmLabel: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
    destructive: Boolean = false,
) {
    val palette = modernPalette()
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            Modifier.weight(1f).height(46.dp)
                .modernClick(pressed = 0.95f, onClick = onDismiss)
                .clip(RoundedCornerShape(14.dp))
                .background(palette.fill),
            contentAlignment = Alignment.Center,
        ) {
            Text(dismissLabel, color = palette.label, fontSize = ModernTokens.Body, fontWeight = FontWeight.SemiBold)
        }
        val confirmBg = if (destructive) Color(0xFFFF3B30) else palette.accent
        val confirmFg = if (destructive) Color.White else palette.onAccent
        Box(
            Modifier.weight(1f).height(46.dp)
                .modernClick(pressed = 0.95f, onClick = onConfirm)
                .clip(RoundedCornerShape(14.dp))
                .background(confirmBg),
            contentAlignment = Alignment.Center,
        ) {
            Text(confirmLabel, color = confirmFg, fontSize = ModernTokens.Body, fontWeight = FontWeight.Bold)
        }
    }
}

/** Shared pop-in/pop-out for small floating surfaces (menus, popovers). */
// transformOrigin is supplied explicitly (matching the host's own scaleIn/scaleOut call shape)
// so this resolves to the primary function rather than its defaulted-parameter bridge, which
// the current SDK snapshot does not export.
internal val ModernPopEnter = scaleIn(spring(dampingRatio = 0.72f, stiffness = 420f), initialScale = 0.86f, transformOrigin = TransformOrigin.Center) +
    fadeIn(animationSpec = tween(120))
internal val ModernPopExit = scaleOut(tween(140), targetScale = 0.9f, transformOrigin = TransformOrigin.Center) + fadeOut(animationSpec = tween(120))

/** Stable accent-tinted initial avatar for a site/entry with no icon of its own. */
@Composable
internal fun InitialAvatar(label: String, modifier: Modifier = Modifier, size: Dp = 36.dp) {
    val hues = remember {
        listOf(
            Color(0xFF5E5CE6), Color(0xFF0A84FF), Color(0xFF30B0C7), Color(0xFF34C759),
            Color(0xFFFF9500), Color(0xFFFF375F), Color(0xFFAF52DE), Color(0xFFFF9F0A),
        )
    }
    val trimmed = label.trim()
    val letter = if (trimmed.isNotEmpty()) trimmed[0].uppercaseChar().toString() else "?"
    val color = hues[(label.hashCode().let { if (it < 0) -it else it }) % hues.size]
    Box(
        modifier.size(size).clip(CircleShape).background(color.copy(alpha = 0.18f)),
        contentAlignment = Alignment.Center,
    ) {
        Text(letter, color = color, fontSize = ModernTokens.Body, fontWeight = FontWeight.Bold)
    }
}
