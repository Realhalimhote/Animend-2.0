package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.domain.model.AnimeSummary
import java.util.Locale

data class TitleCardPalette(
    val topColor: Color,
    val bottomColor: Color,
    val accentColor: Color
)

private val FallbackTitleCardPalette = TitleCardPalette(
    topColor = Color(0xFF28262A),
    bottomColor = Color(0xFF151416),
    accentColor = Color(0xFFA8323E)
)

fun titleCardPaletteForGenre(primaryGenre: String?): TitleCardPalette {
    val normalized = primaryGenre?.trim()?.lowercase(Locale.ROOT).orEmpty()
    return when {
        normalized == "action" -> TitleCardPalette(Color(0xFF4C1D22), Color(0xFF1D1214), Color(0xFFD96470))
        normalized == "adventure" -> TitleCardPalette(Color(0xFF422C16), Color(0xFF1B1611), Color(0xFFDCA352))
        normalized == "comedy" -> TitleCardPalette(Color(0xFF3E3717), Color(0xFF1A1811), Color(0xFFD6C35A))
        normalized == "drama" -> TitleCardPalette(Color(0xFF3B2038), Color(0xFF181218), Color(0xFFC27FB9))
        normalized == "fantasy" -> TitleCardPalette(Color(0xFF2A244A), Color(0xFF14131E), Color(0xFF9489DF))
        normalized == "horror" -> TitleCardPalette(Color(0xFF3E151B), Color(0xFF140F10), Color(0xFFCC5460))
        normalized == "mystery" -> TitleCardPalette(Color(0xFF18343E), Color(0xFF10171A), Color(0xFF63AEC6))
        normalized == "romance" -> TitleCardPalette(Color(0xFF48202D), Color(0xFF1B1216), Color(0xFFDC7E9C))
        normalized == "sci-fi" || normalized == "science fiction" ->
            TitleCardPalette(Color(0xFF163143), Color(0xFF10161C), Color(0xFF60ADDC))
        normalized == "slice of life" -> TitleCardPalette(Color(0xFF20392A), Color(0xFF121814), Color(0xFF76B88E))
        normalized == "sports" -> TitleCardPalette(Color(0xFF472517), Color(0xFF1A1311), Color(0xFFDD8559))
        normalized == "supernatural" -> TitleCardPalette(Color(0xFF302045), Color(0xFF15121B), Color(0xFFA980DC))
        normalized == "suspense" || normalized == "thriller" ->
            TitleCardPalette(Color(0xFF262C39), Color(0xFF121418), Color(0xFF8E9DBE))
        normalized == "award winning" -> TitleCardPalette(Color(0xFF3F301B), Color(0xFF191511), Color(0xFFD2AC72))
        normalized == "gourmet" -> TitleCardPalette(Color(0xFF45261B), Color(0xFF1A1311), Color(0xFFD88768))
        normalized == "girls love" || normalized == "boys love" ->
            TitleCardPalette(Color(0xFF3D2136), Color(0xFF181217), Color(0xFFC684B5))
        normalized == "avant garde" -> TitleCardPalette(Color(0xFF1A3933), Color(0xFF111816), Color(0xFF63B8A6))
        normalized == "ecchi" || normalized == "erotica" || normalized == "hentai" ->
            TitleCardPalette(Color(0xFF401825), Color(0xFF171013), Color(0xFFCA5F81))
        else -> FallbackTitleCardPalette
    }
}

@Composable
fun HairlineDivider(modifier: Modifier = Modifier) {
    HorizontalDivider(
        modifier = modifier,
        thickness = 1.dp,
        color = MaterialTheme.colorScheme.outline
    )
}

@Composable
fun EditorialSectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    kicker: String? = null,
    actionLabel: String? = null,
    onActionClick: (() -> Unit)? = null
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Bottom
    ) {
        Column(modifier = Modifier.weight(1f)) {
            if (!kicker.isNullOrBlank()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(5.dp)
                            .background(
                                color = MaterialTheme.colorScheme.primary,
                                shape = MaterialTheme.shapes.extraSmall
                            )
                    )
                    Text(
                        text = kicker.uppercase(Locale.ROOT),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(modifier = Modifier.height(4.dp))
            }
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (actionLabel != null && onActionClick != null) {
            TextButton(
                onClick = onActionClick,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                modifier = Modifier.minimumInteractiveComponentSize()
            ) {
                Text(
                    text = actionLabel,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }
    }
}

@Composable
fun AnimePosterArtwork(
    title: String,
    type: String?,
    year: Int?,
    primaryGenre: String? = null,
    modifier: Modifier = Modifier
) {
    val shape = MaterialTheme.shapes.small
    val palette = remember(primaryGenre) { titleCardPaletteForGenre(primaryGenre) }
    val gradient = remember(palette) {
        Brush.verticalGradient(
            colors = listOf(palette.topColor, palette.bottomColor)
        )
    }

    BoxWithConstraints(
        modifier = modifier
            .aspectRatio(2f / 3f)
            .clip(shape)
            .background(brush = gradient)
            .border(1.dp, palette.accentColor.copy(alpha = 0.42f), shape)
            .drawBehind {
                // Subtle diagonal editorial plate linework using genre accent
                val lineColor = palette.accentColor.copy(alpha = 0.14f)
                drawLine(
                    color = lineColor,
                    start = Offset(0f, size.height * 0.24f),
                    end = Offset(size.width, size.height * 0.08f),
                    strokeWidth = 1.dp.toPx()
                )
                drawLine(
                    color = lineColor,
                    start = Offset(0f, size.height * 0.80f),
                    end = Offset(size.width, size.height * 0.68f),
                    strokeWidth = 1.dp.toPx()
                )
                // Crisp left accent bar
                drawRect(
                    color = palette.accentColor.copy(alpha = 0.85f),
                    topLeft = Offset.Zero,
                    size = androidx.compose.ui.geometry.Size(3.dp.toPx(), size.height)
                )
            }
    ) {
        val isCompact = maxWidth < 96.dp
        val isLarge = maxWidth >= 190.dp
        val innerPadding = when {
            isCompact -> 7.dp
            isLarge -> 18.dp
            else -> 11.dp
        }
        val titleStyle = when {
            isCompact -> MaterialTheme.typography.labelMedium.copy(
                fontFamily = MaterialTheme.typography.headlineSmall.fontFamily,
                fontWeight = FontWeight.SemiBold,
                fontSize = 11.sp,
                lineHeight = 13.5.sp
            )
            isLarge -> MaterialTheme.typography.headlineSmall.copy(
                lineHeight = 28.sp
            )
            else -> MaterialTheme.typography.titleMedium.copy(
                fontFamily = MaterialTheme.typography.headlineSmall.fontFamily,
                fontSize = 14.sp,
                lineHeight = 18.sp
            )
        }
        val formatLabel = type?.trim()?.takeIf { it.isNotBlank() }?.uppercase(Locale.ROOT) ?: "ANIME"
        val yearLabel = year?.toString()
        val genreLabel = primaryGenre?.trim()?.takeIf { it.isNotBlank() }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(start = innerPadding + 3.dp, end = innerPadding, top = innerPadding, bottom = innerPadding),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = formatLabel,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontSize = if (isCompact) 9.sp else 10.sp,
                        letterSpacing = 0.8.sp
                    ),
                    color = palette.accentColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                Box(
                    modifier = Modifier
                        .size(if (isCompact) 4.dp else 6.dp)
                        .background(palette.accentColor)
                )
            }

            Text(
                text = title,
                style = titleStyle,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = if (isCompact) 3 else 4,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth()
            )

            Column(verticalArrangement = Arrangement.spacedBy(if (isCompact) 3.dp else 6.dp)) {
                HorizontalDivider(
                    thickness = 1.dp,
                    color = palette.accentColor.copy(alpha = 0.35f)
                )
                if (isCompact && genreLabel != null) {
                    Text(
                        text = genreLabel.uppercase(Locale.ROOT),
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 8.sp,
                            letterSpacing = 0.3.sp,
                            lineHeight = 9.5.sp
                        ),
                        color = palette.accentColor.copy(alpha = 0.92f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = yearLabel ?: "—",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = if (isCompact) 9.sp else 11.sp
                        ),
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.85f),
                        maxLines = 1
                    )
                    if (!isCompact && genreLabel != null) {
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = genreLabel.uppercase(Locale.ROOT),
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontSize = 9.5.sp,
                                letterSpacing = 0.4.sp
                            ),
                            color = palette.accentColor.copy(alpha = 0.92f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun AnimePosterItem(
    anime: AnimeSummary,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    width: Dp? = 136.dp,
    showMatchReason: Boolean = false,
    titleOverride: String? = null
) {
    val shownTitle = titleOverride?.takeIf { it.isNotBlank() } ?: anime.displayTitle
    val sizeModifier = if (width != null) modifier.width(width) else modifier.fillMaxWidth()
    Column(
        modifier = sizeModifier
            .clip(MaterialTheme.shapes.small)
            .clickable(onClick = onClick)
            .padding(bottom = 4.dp)
            .semantics(mergeDescendants = true) {}
    ) {
        AnimePosterArtwork(
            title = shownTitle,
            type = anime.type,
            year = anime.year,
            primaryGenre = anime.genres.firstOrNull(),
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = shownTitle,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onBackground,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(modifier = Modifier.height(3.dp))
        val metaParts = buildList {
            anime.type?.takeIf { it.isNotBlank() }?.let { add(it) }
            anime.year?.let { add(it.toString()) }
            anime.score?.takeIf { it > 0.0 }?.let {
                add(String.format(Locale.US, "★ %.2f", it))
            }
        }
        if (metaParts.isNotEmpty()) {
            Text(
                text = metaParts.joinToString(" · "),
                style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 0.2.sp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (showMatchReason && !anime.matchReason.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = anime.matchReason,
                style = MaterialTheme.typography.labelSmall.copy(
                    fontSize = 11.sp,
                    letterSpacing = 0.1.sp
                ),
                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.88f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.testTag("poster_reason_${anime.animeId}")
            )
        }
    }
}

@Composable
fun EditorialSelectableTag(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val bgColor = if (selected) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        MaterialTheme.colorScheme.surface
    }
    val borderColor = if (selected) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.outline
    }
    val textColor = if (selected) {
        MaterialTheme.colorScheme.onBackground
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }

    Surface(
        onClick = onClick,
        modifier = modifier.minimumInteractiveComponentSize(),
        shape = MaterialTheme.shapes.small,
        color = bgColor,
        border = BorderStroke(1.dp, borderColor)
    ) {
        Box(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium.copy(letterSpacing = 0.3.sp),
                color = textColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
fun MetadataPill(
    label: String,
    modifier: Modifier = Modifier,
    highlighted: Boolean = false
) {
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.small,
        color = if (highlighted) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surface
        },
        border = BorderStroke(
            1.dp,
            if (highlighted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
        )
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium.copy(letterSpacing = 0.25.sp),
            color = if (highlighted) {
                MaterialTheme.colorScheme.onBackground
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
fun EditorialEmptyState(
    icon: ImageVector,
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onActionClick: (() -> Unit)? = null
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(32.dp)
        )
        Spacer(modifier = Modifier.height(16.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onBackground,
            textAlign = TextAlign.Center
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
        if (actionLabel != null && onActionClick != null) {
            Spacer(modifier = Modifier.height(20.dp))
            EditorialOutlinedButton(
                text = actionLabel,
                onClick = onActionClick,
                accentBorder = true
            )
        }
    }
}

@Composable
fun EditorialPrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.minimumInteractiveComponentSize(),
        shape = MaterialTheme.shapes.extraSmall,
        color = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
        contentColor = if (enabled) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
        shadowElevation = 0.dp,
        tonalElevation = 0.dp
    ) {
        Box(
            modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = text,
                style = MaterialTheme.typography.labelLarge
            )
        }
    }
}

@Composable
fun EditorialOutlinedButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    accentBorder: Boolean = false,
    enabled: Boolean = true
) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.minimumInteractiveComponentSize(),
        shape = MaterialTheme.shapes.extraSmall,
        color = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onBackground,
        border = BorderStroke(
            1.dp,
            if (accentBorder) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
        ),
        shadowElevation = 0.dp,
        tonalElevation = 0.dp
    ) {
        Box(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = text,
                style = MaterialTheme.typography.labelLarge
            )
        }
    }
}

@Composable
fun EditorialSurfaceCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    content: @Composable () -> Unit
) {
    val border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    if (onClick != null) {
        Surface(
            onClick = onClick,
            modifier = modifier,
            shape = MaterialTheme.shapes.extraSmall,
            color = MaterialTheme.colorScheme.surface,
            border = border,
            shadowElevation = 0.dp,
            tonalElevation = 0.dp,
            content = content
        )
    } else {
        Surface(
            modifier = modifier,
            shape = MaterialTheme.shapes.extraSmall,
            color = MaterialTheme.colorScheme.surface,
            border = border,
            shadowElevation = 0.dp,
            tonalElevation = 0.dp,
            content = content
        )
    }
}
