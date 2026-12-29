package io.emansec.hex.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.emansec.hex.ui.theme.HexPalette

/**
 * Clean flat surface container with tonal elevation (no heavy borders around every card).
 */
@Composable
fun ObsidianCard(
    modifier: Modifier = Modifier,
    elevated: Boolean = false,
    accentBorder: Color? = null,
    cornerRadius: Dp = 18.dp,
    contentPadding: PaddingValues = PaddingValues(16.dp),
    content: @Composable ColumnScope.() -> Unit
) {
    val shape = RoundedCornerShape(cornerRadius)
    val bg = if (elevated) HexPalette.Surface2 else HexPalette.Surface1

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(bg)
            .then(
                if (accentBorder != null) {
                    Modifier.border(0.75.dp, accentBorder.copy(alpha = 0.42f), shape)
                } else if (elevated) {
                    Modifier.border(0.5.dp, HexPalette.Hairline, shape)
                } else {
                    Modifier
                }
            )
            .padding(contentPadding),
        content = content
    )
}

/**
 * Keycap-inspired tactile button with draw-phase scale deferral (zero recomposition during press).
 */
@Composable
fun TactileActionButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    primary: Boolean = true,
    accentColor: Color = HexPalette.AccentPrimary,
    enabled: Boolean = true
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scaleState = animateFloatAsState(
        targetValue = if (pressed && enabled) 0.975f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = Spring.StiffnessHigh
        ),
        label = "btn_scale"
    )

    val shape = RoundedCornerShape(12.dp)
    val bgBrush = when {
        !enabled -> Brush.verticalGradient(listOf(HexPalette.Surface2, HexPalette.Surface2))
        primary -> Brush.verticalGradient(
            listOf(
                accentColor.copy(alpha = 0.96f),
                Color(0xFF5A67DF)
            )
        )
        else -> Brush.verticalGradient(
            listOf(
                Color(0xFF28282D),
                Color(0xFF202024)
            )
        )
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .graphicsLayer {
                val s = scaleState.value
                scaleX = s
                scaleY = s
            }
            .defaultMinSize(minHeight = 46.dp)
            .clip(shape)
            .background(bgBrush)
            .border(
                width = 0.5.dp,
                brush = Brush.verticalGradient(
                    listOf(
                        Color.White.copy(alpha = if (primary) 0.22f else 0.10f),
                        Color.Transparent
                    )
                ),
                shape = shape
            )
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                enabled = enabled,
                onClick = onClick
            )
            .padding(horizontal = 16.dp, vertical = 10.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = if (enabled) HexPalette.InkPrimary else HexPalette.InkDisabled,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/**
 * Quiet, borderless tonal status badge using Inter Variable (replaces noisy monospace pills).
 */
@Composable
fun QuietStatusBadge(
    label: String,
    tint: Color,
    background: Color,
    showDot: Boolean = false,
    modifier: Modifier = Modifier
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        modifier = modifier
            .clip(RoundedCornerShape(999.dp))
            .background(background)
            .padding(horizontal = 9.dp, vertical = 4.dp)
    ) {
        if (showDot) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(tint)
            )
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = tint,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Clip
        )
    }
}

/**
 * Concentric segmented control (outer 14.dp - 4.dp gap = inner 10.dp, borderless options).
 */
@Composable
fun SegmentedChoiceRow(
    options: List<Pair<String, String>>,
    selectedKey: String,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val labelFontSize = if (options.size >= 4) 12.sp else 13.sp
    val itemHorizPad = if (options.size >= 4) 3.dp else 8.dp
    val outerShape = RoundedCornerShape(14.dp)
    val innerShape = RoundedCornerShape(10.dp)

    Row(
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        modifier = modifier
            .fillMaxWidth()
            .clip(outerShape)
            .background(HexPalette.CanvasVoid)
            .padding(4.dp)
    ) {
        for (i in options.indices) {
            val (key, title) = options[i]
            val selected = key.equals(selectedKey, ignoreCase = true)
            val bg by animateColorAsState(
                targetValue = if (selected) HexPalette.Surface3 else Color.Transparent,
                animationSpec = tween(150),
                label = "seg_bg"
            )
            val fg by animateColorAsState(
                targetValue = if (selected) HexPalette.InkPrimary else HexPalette.InkSubtle,
                animationSpec = tween(150),
                label = "seg_fg"
            )

            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 40.dp)
                    .clip(innerShape)
                    .background(bg)
                    .clickable { onSelect(key) }
                    .padding(horizontal = itemHorizPad, vertical = 6.dp)
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelMedium,
                    color = fg,
                    fontSize = labelFontSize,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}
