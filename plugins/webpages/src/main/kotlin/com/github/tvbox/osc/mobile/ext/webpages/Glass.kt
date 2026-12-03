package com.github.tvbox.osc.mobile.ext.webpages

import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.HazePerformanceMode
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.blur.HazeBlurStyle
import dev.chrisbanes.haze.blur.HazeColorEffect
import dev.chrisbanes.haze.blur.hazeBlur
import dev.chrisbanes.haze.glass.GlassStyle
import dev.chrisbanes.haze.glass.hazeGlass

/**
 * Frosted-glass container for the webview's floating chrome (ball + action card).
 * Mirrors the host's own `GlassSurface` (same Haze APIs, same jars) so the plugin's
 * floating controls read like native koreplay chrome instead of a flat popup.
 */
@Composable
internal fun GlassSurface(
    hazeState: HazeState,
    modifier: Modifier = Modifier,
    shape: RoundedCornerShape = RoundedCornerShape(24.dp),
    radius: Dp = 24.dp,
    tint: Color = Color.Black.copy(alpha = 0.42f),
    content: @Composable BoxScope.() -> Unit,
) {
    Box(
        modifier = modifier
            .clip(shape)
            // Guaranteed-visible floor: always drawn by the normal Compose pipeline, independent
            // of whether Haze's blur/refraction shader actually renders on this device.
            .background(tint)
            .hazeBlur(
                input = HazeInput.Backdrop(hazeState),
                style = HazeBlurStyle {
                    blurRadius(radius)
                    colorEffects(listOf(HazeColorEffect.tint(tint)))
                },
                performanceMode = HazePerformanceMode.Default,
            ),
        content = content,
    )
}

/**
 * Liquid glass: refraction-driven, bends the backdrop at its edges with a specular highlight
 * and chromatic edge. Ported from the host's own `LiquidGlass` (same Haze APIs/jars, same
 * tuning) for the fullscreen webview ball and action card, so the plugin's premium floating
 * chrome looks identical to the host's own glass surfaces rather than a flatter imitation.
 *
 * Haze 2.0.1's refraction shader only runs on Android 13+ (API 33); below that its fallback
 * paints only tint/specular/edge with **no blur at all**. Below 13 this instead falls back to
 * [hazeBlur] real frosting, then hand-draws the same top highlight, gradient edge and bottom
 * darkening so it still reads as one block of glass with real thickness.
 */
@Composable
internal fun LiquidGlass(
    hazeState: HazeState,
    modifier: Modifier = Modifier,
    shape: RoundedCornerShape = RoundedCornerShape(28.dp),
    tint: Color = Color.Black.copy(alpha = 0.42f),
    specularIntensity: Float = 0.18f,
    chromaticAberration: Float = 0.12f,
    ambientResponse: Float = 0.18f,
    interactionSource: InteractionSource? = null,
    light: Boolean = tint.luminance() > 0.5f,
    content: @Composable BoxScope.() -> Unit,
) {
    val refraction = android.os.Build.VERSION.SDK_INT >= 33
    val material = if (refraction) {
        val style = GlassStyle.regular.then {
            shape(shape)
            tint(tint)
            specularIntensity(specularIntensity)
            ambientResponse(ambientResponse)
            chromaticAberrationStrength(chromaticAberration)
            edgeShadow(Color.Black.copy(alpha = if (light) 0.10f else 0.22f))
        }
        Modifier.hazeGlass(
            input = HazeInput.Backdrop(hazeState),
            style = style,
            performanceMode = HazePerformanceMode.Default,
            interactionSource = interactionSource,
        )
    } else {
        Modifier.hazeBlur(
            input = HazeInput.Backdrop(hazeState),
            style = HazeBlurStyle {
                blurRadius(26.dp)
                colorEffects(listOf(HazeColorEffect.tint(tint.copy(alpha = (tint.alpha + 0.12f).coerceAtMost(0.9f)))))
            },
            performanceMode = HazePerformanceMode.Default,
        )
    }
    Box(
        modifier = modifier
            .clip(shape)
            // Same guaranteed-visible floor as GlassSurface — see its comment. Doubly important
            // here since this chrome floats over arbitrary website content of any brightness.
            .background(tint)
            .then(material)
            .drawWithContent {
                drawContent()
                val stroke = 1.dp.toPx()
                val outline = shape.createOutline(size, layoutDirection, this)
                drawRect(
                    Brush.verticalGradient(
                        0f to Color.White.copy(alpha = if (light) 0.42f else 0.14f),
                        0.42f to Color.Transparent,
                        1f to Color.Black.copy(alpha = if (light) 0.04f else 0.14f),
                    ),
                )
                drawOutline(
                    outline,
                    Brush.verticalGradient(
                        listOf(
                            Color.White.copy(alpha = if (light) 0.85f else 0.32f),
                            Color.White.copy(alpha = if (light) 0.25f else 0.06f),
                        ),
                    ),
                    style = Stroke(width = stroke),
                )
            },
        content = content,
    )
}
