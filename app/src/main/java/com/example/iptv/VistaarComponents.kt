package com.example.iptv

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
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
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.example.stream.Channel
import com.example.stream.EpgNowNext
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.VistaarAccent
import com.example.ui.theme.VistaarAccentDark
import com.example.ui.theme.VistaarBg
import com.example.ui.theme.VistaarDim
import com.example.ui.theme.VistaarFill
import com.example.ui.theme.VistaarGlass
import com.example.ui.theme.VistaarHair
import com.example.ui.theme.VistaarInk
import com.example.ui.theme.VistaarInk2
import com.example.ui.theme.VistaarLive
import com.example.ui.theme.VistaarMuted
import com.example.ui.theme.VistaarStar
import com.example.ui.theme.VistaarSurface
import com.example.ui.theme.VistaarText
import kotlin.math.abs

private data class ArtPalette(
    val top: Color,
    val mid: Color,
    val bottom: Color,
    val orb1: Color,
    val orb2: Color,
)

// Exact curated atmospheric gradient palettes inspired by Vistaar's ArtView
private val VistaarPalettes = listOf(
    ArtPalette(Color(0xFF142238), Color(0xFF0E1829), Color(0xFF070A0F), Color(0xFF5AA9FF), Color(0xFF1E56A0)),
    ArtPalette(Color(0xFF281834), Color(0xFF181022), Color(0xFF08070B), Color(0xFF9F6EFF), Color(0xFF4C2A85)),
    ArtPalette(Color(0xFF132A2E), Color(0xFF0C1B1E), Color(0xFF070A0B), Color(0xFF2DD4BF), Color(0xFF0F766E)),
    ArtPalette(Color(0xFF31191D), Color(0xFF1D0F13), Color(0xFF080708), Color(0xFFFF6B6B), Color(0xFF9E2A2B)),
    ArtPalette(Color(0xFF2C2214), Color(0xFF1A140C), Color(0xFF090806), Color(0xFFF5B938), Color(0xFF92400E)),
    ArtPalette(Color(0xFF142030), Color(0xFF131B2E), Color(0xFF07080D), Color(0xFF60A5FA), Color(0xFF312E81)),
    ArtPalette(Color(0xFF1C2920), Color(0xFF101914), Color(0xFF070908), Color(0xFF4ADE80), Color(0xFF166534)),
    ArtPalette(Color(0xFF2B1B29), Color(0xFF19101A), Color(0xFF080609), Color(0xFFF472B6), Color(0xFF831843)),
)

fun vistaarAccentForSeed(seed: String): Color {
    val idx = abs(seed.hashCode()) % VistaarPalettes.size
    return VistaarPalettes[idx].orb1
}

@Composable
fun VistaarArtScene(
    seed: String,
    modifier: Modifier = Modifier,
) {
    val palette = remember(seed) {
        VistaarPalettes[abs(seed.hashCode()) % VistaarPalettes.size]
    }
    val offsetRatio = remember(seed) {
        ((abs(seed.hashCode() / 13) % 40) / 100f) + 0.18f
    }
    Canvas(modifier = modifier) {
        drawRect(
            brush = Brush.verticalGradient(
                colors = listOf(palette.top, palette.mid, palette.bottom),
            )
        )
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(palette.orb1.copy(alpha = 0.34f), Color.Transparent),
                center = Offset(size.width * offsetRatio, size.height * 0.28f),
                radius = size.maxDimension * 0.72f,
            ),
            radius = size.maxDimension * 0.72f,
            center = Offset(size.width * offsetRatio, size.height * 0.28f),
        )
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(palette.orb2.copy(alpha = 0.30f), Color.Transparent),
                center = Offset(size.width * (1f - offsetRatio * 0.65f), size.height * 0.85f),
                radius = size.maxDimension * 0.68f,
            ),
            radius = size.maxDimension * 0.68f,
            center = Offset(size.width * (1f - offsetRatio * 0.65f), size.height * 0.85f),
        )
    }
}

@Composable
fun VistaarAmbientGlow(
    accentColor: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        drawRect(
            brush = Brush.radialGradient(
                colors = listOf(
                    accentColor.copy(alpha = 0.22f),
                    accentColor.copy(alpha = 0.08f),
                    Color.Transparent,
                ),
                center = Offset(size.width * 0.78f, size.height * 0.30f),
                radius = size.maxDimension * 0.78f,
            )
        )
        drawRect(
            brush = Brush.horizontalGradient(
                colorStops = arrayOf(
                    0.0f to VistaarBg,
                    0.46f to VistaarBg.copy(alpha = 0.65f),
                    1.0f to Color.Transparent,
                )
            )
        )
    }
}

@Composable
fun VistaarBrandMark(
    modifier: Modifier = Modifier,
    size: Dp = 24.dp,
) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height

        val leftBlade = Path().apply {
            moveTo(w * 0.14f, h * 0.14f)
            lineTo(w * 0.42f, h * 0.14f)
            lineTo(w * 0.64f, h * 0.86f)
            lineTo(w * 0.36f, h * 0.86f)
            close()
        }
        drawPath(leftBlade, color = VistaarText)

        val rightBlade = Path().apply {
            moveTo(w * 0.88f, h * 0.14f)
            lineTo(w * 0.62f, h * 0.14f)
            lineTo(w * 0.46f, h * 0.64f)
            lineTo(w * 0.64f, h * 0.86f)
            close()
        }
        drawPath(rightBlade, color = VistaarAccent)
    }
}

@Composable
fun VistaarBrandLockup(
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (compact) 7.dp else 9.dp),
    ) {
        VistaarBrandMark(size = if (compact) 20.dp else 24.dp)
        Text(
            text = "Plus",
            color = VistaarText,
            fontSize = if (compact) 17.sp else 20.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = (-0.5).sp,
        )
        Text(
            text = "TV",
            color = VistaarAccent,
            fontSize = if (compact) 17.sp else 20.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = (-0.4).sp,
            modifier = Modifier.offset(x = if (compact) (-5).dp else (-7).dp),
        )
    }
}

@Composable
fun VistaarLiveBadge(
    modifier: Modifier = Modifier,
    text: String = "LIVE",
) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(99.dp))
            .background(VistaarLive)
            .padding(horizontal = 8.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(
            modifier = Modifier
                .size(5.dp)
                .clip(CircleShape)
                .background(Color.White)
        )
        Text(
            text = text,
            color = Color.White,
            fontSize = 9.5.sp,
            fontWeight = FontWeight.ExtraBold,
            letterSpacing = 0.7.sp,
            maxLines = 1,
        )
    }
}

@Composable
fun VistaarProgressBar(
    progress: Float,
    modifier: Modifier = Modifier,
    onLight: Boolean = false,
    height: Dp = 3.dp,
) {
    val trackColor = if (onLight) VistaarInk.copy(alpha = 0.18f) else Color.White.copy(alpha = 0.16f)
    val fillColor = if (onLight) VistaarAccentDark else VistaarAccent
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .clip(RoundedCornerShape(99.dp))
            .background(trackColor),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(progress.coerceIn(0.05f, 1f))
                .fillMaxHeight()
                .clip(RoundedCornerShape(99.dp))
                .background(fillColor),
        )
    }
}

@Composable
fun VistaarPillButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    isPrimary: Boolean = false,
    isSelected: Boolean = false,
    height: Dp = 40.dp,
    testTag: String = "",
    textColor: Color? = null,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    val scale by animateFloatAsState(
        targetValue = if (isFocused) 1.04f else 1f,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "pill_scale",
    )

    val bgColor = when {
        isFocused -> VistaarText
        isPrimary -> VistaarText
        isSelected -> Color.White.copy(alpha = 0.18f)
        else -> VistaarFill
    }
    val fgColor = when {
        isFocused -> VistaarInk
        isPrimary -> VistaarInk
        textColor != null -> textColor
        else -> VistaarText
    }

    Row(
        modifier = modifier
            .then(if (testTag.isNotEmpty()) Modifier.testTag(testTag) else Modifier)
            .scale(scale)
            .height(height)
            .clip(CircleShape)
            .background(bgColor, CircleShape)
            .border(
                width = if (isFocused || isPrimary) 0.dp else 1.dp,
                color = VistaarHair,
                shape = CircleShape,
            )
            .clickable(
                interactionSource = interactionSource,
                indication = LocalIndication.current,
                onClick = onClick,
            )
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = fgColor,
                modifier = Modifier.size(17.dp),
            )
            Spacer(modifier = Modifier.width(6.dp))
        }
        Text(
            text = text,
            color = fgColor,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            softWrap = false,
        )
    }
}

@Composable
fun VistaarCircleIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 40.dp,
    badgeColor: Color? = null,
    testTag: String = "",
    iconTint: Color? = null,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    val scale by animateFloatAsState(
        targetValue = if (isFocused) 1.07f else 1f,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "circle_scale",
    )

    val bgColor = if (isFocused) VistaarText else VistaarGlass
    val fgColor = when {
        isFocused -> VistaarInk
        iconTint != null -> iconTint
        else -> VistaarText
    }

    Box(
        modifier = modifier
            .then(if (testTag.isNotEmpty()) Modifier.testTag(testTag) else Modifier)
            .scale(scale)
            .size(size)
            .clip(CircleShape)
            .background(bgColor, CircleShape)
            .border(
                width = if (isFocused) 0.dp else 1.dp,
                color = VistaarHair,
                shape = CircleShape,
            )
            .clickable(
                interactionSource = interactionSource,
                indication = LocalIndication.current,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = fgColor,
            modifier = Modifier.size(19.dp),
        )
        if (badgeColor != null) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 7.dp, end = 7.dp)
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(badgeColor)
                    .border(1.dp, if (isFocused) VistaarText else VistaarBg, CircleShape),
            )
        }
    }
}

@Composable
fun VistaarArtworkCard(
    item: NumberedChannel,
    epg: EpgNowNext?,
    isFavorite: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onFocused: (() -> Unit)? = null,
) {
    val ch = item.channel
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    val scale by animateFloatAsState(
        targetValue = if (isFocused) 1.045f else 1f,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "card_scale",
    )

    if (isFocused && onFocused != null) {
        androidx.compose.runtime.LaunchedEffect(ch.stableKey) { onFocused() }
    }

    val shape = RoundedCornerShape(18.dp)
    val outerShape = RoundedCornerShape(21.dp)

    Column(
        modifier = modifier
            .scale(scale)
            .testTag("art_card_${item.number}"),
    ) {
        // Dark gap + crisp white ring on focus (Vistaar's ringOnFocus signature)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .clip(outerShape)
                .border(
                    width = if (isFocused) 2.5.dp else 0.dp,
                    color = if (isFocused) VistaarText else Color.Transparent,
                    shape = outerShape,
                )
                .padding(if (isFocused) 3.dp else 0.dp)
                .clip(shape)
                .background(VistaarSurface)
                .border(1.dp, if (isFocused) Color.Transparent else VistaarHair, shape)
                .clickable(
                    interactionSource = interactionSource,
                    indication = LocalIndication.current,
                    onClick = onClick,
                ),
        ) {
            VistaarArtScene(
                seed = "${ch.id}_${ch.name}_${ch.cat}",
                modifier = Modifier.fillMaxSize(),
            )
            if (epg?.posterUrl?.isNotBlank() == true) {
                AsyncImage(
                    model = epg.posterUrl,
                    contentDescription = epg.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            // Subtle bottom scrim for legibility
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            colorStops = arrayOf(
                                0.0f to Color.Black.copy(alpha = 0.08f),
                                0.45f to Color.Transparent,
                                1.0f to Color(0xD907080A),
                            )
                        )
                    )
            )
            // Top bar: Live badge & optional favorite star
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (epg != null) {
                    VistaarLiveBadge()
                } else {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(99.dp))
                            .background(Color.Black.copy(alpha = 0.46f))
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                    ) {
                        Text(
                            text = IptvViewModel.padChannelNumber(item.number),
                            color = VistaarText.copy(alpha = 0.9f),
                            fontSize = 9.5.sp,
                            fontFamily = JetBrainsMonoFontFamily,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
                if (isFavorite) {
                    Box(
                        modifier = Modifier
                            .size(22.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.55f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Star,
                            contentDescription = "Favorite",
                            tint = VistaarStar,
                            modifier = Modifier.size(13.dp),
                        )
                    }
                }
            }
            // Bottom overlay: Channel logo + current show + progress
            Column(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth()
                    .padding(11.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    IptvChannelLogo(
                        logoUrl = ch.logo,
                        channelName = ch.name,
                        size = 28.dp,
                        cornerRadius = 7.dp,
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = ch.name,
                            color = VistaarText,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (epg != null && epg.title.isNotBlank()) {
                            Text(
                                text = epg.title,
                                color = VistaarText.copy(alpha = 0.80f),
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
                if (epg != null && epg.startEpochMs > 0L && epg.endEpochMs > epg.startEpochMs) {
                    Spacer(modifier = Modifier.height(6.dp))
                    VistaarProgressBar(
                        progress = IptvViewModel.calcProgressFraction(epg.startEpochMs, epg.endEpochMs),
                        height = 2.5.dp,
                    )
                }
            }
        }
        Spacer(modifier = Modifier.height(6.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = ch.cat.ifBlank { "Live TV" },
                color = if (isFocused) VistaarText else VistaarMuted,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (ch.language.isNotBlank()) {
                Text(
                    text = IptvViewModel.formatLangLabel(ch.language),
                    color = if (isFocused) VistaarAccent else VistaarDim,
                    fontSize = 10.5.sp,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
fun VistaarBigLogoCard(
    item: NumberedChannel,
    epg: EpgNowNext?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val ch = item.channel
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    val scale by animateFloatAsState(
        targetValue = if (isFocused) 1.05f else 1f,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "logo_card_scale",
    )
    val outerShape = RoundedCornerShape(21.dp)
    val innerShape = RoundedCornerShape(18.dp)

    Column(
        modifier = modifier
            .scale(scale)
            .testTag("fav_card_${item.number}"),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 10f)
                .clip(outerShape)
                .border(
                    width = if (isFocused) 2.5.dp else 0.dp,
                    color = if (isFocused) VistaarText else Color.Transparent,
                    shape = outerShape,
                )
                .padding(if (isFocused) 3.dp else 0.dp)
                .clip(innerShape)
                .background(if (isFocused) VistaarText else VistaarSurface)
                .border(1.dp, if (isFocused) Color.Transparent else VistaarHair, innerShape)
                .clickable(
                    interactionSource = interactionSource,
                    indication = LocalIndication.current,
                    onClick = onClick,
                ),
            contentAlignment = Alignment.Center,
        ) {
            IptvChannelLogo(
                logoUrl = ch.logo,
                channelName = ch.name,
                size = 54.dp,
                cornerRadius = 12.dp,
                onLight = isFocused,
            )
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(10.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Star,
                    contentDescription = "Favorite",
                    tint = if (isFocused) VistaarAccentDark else VistaarStar,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = ch.name,
            color = if (isFocused) VistaarText else VistaarText.copy(alpha = 0.9f),
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
        Text(
            text = epg?.title?.ifBlank { ch.cat } ?: ch.cat.ifBlank { "Live TV" },
            color = if (isFocused) VistaarAccent else VistaarMuted,
            fontSize = 11.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
    }
}

@Composable
fun VistaarSegmentedToggle(
    leftLabel: String,
    rightLabel: String,
    leftSelected: Boolean,
    onSelectLeft: () -> Unit,
    onSelectRight: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(CircleShape)
            .background(Color.White.copy(alpha = 0.08f))
            .border(1.dp, VistaarHair, CircleShape)
            .padding(3.dp),
    ) {
        SegmentChip(
            label = leftLabel,
            selected = leftSelected,
            onClick = onSelectLeft,
            modifier = Modifier.weight(1f),
        )
        SegmentChip(
            label = rightLabel,
            selected = !leftSelected,
            onClick = onSelectRight,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun SegmentChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    val bg = when {
        isFocused -> VistaarText
        selected -> Color.White.copy(alpha = 0.20f)
        else -> Color.Transparent
    }
    val fg = when {
        isFocused -> VistaarInk
        selected -> VistaarText
        else -> VistaarMuted
    }
    Box(
        modifier = modifier
            .height(30.dp)
            .clip(CircleShape)
            .background(bg, CircleShape)
            .clickable(
                interactionSource = interactionSource,
                indication = LocalIndication.current,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = fg,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
    }
}

@Composable
fun VistaarKeyHintRow(
    hints: List<String>,
    modifier: Modifier = Modifier,
) {
    Text(
        text = hints.joinToString("  ·  "),
        color = VistaarDim,
        fontSize = 11.sp,
        fontWeight = FontWeight.Medium,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier,
    )
}
