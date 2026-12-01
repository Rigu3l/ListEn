package com.killywilly.listen.ui.components

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil.compose.SubcomposeAsyncImage

/**
 * Album art with a deterministic fallback.
 *
 * MediaStore's albumart endpoint is missing or stale on a fair number of OEM
 * builds, so the placeholder is a real design element — a two-stop gradient
 * keyed off the album id, not a grey box.
 *
 * [size] is optional: pass null and drive the box from the caller's modifier
 * (the full player does this with fillMaxWidth + aspectRatio).
 */
@Composable
fun AlbumArt(
    artworkUri: Uri?,
    seed: Long,
    modifier: Modifier = Modifier,
    size: Dp? = 48.dp,
    cornerRadius: Dp = 12.dp
) {
    val shape = RoundedCornerShape(cornerRadius)
    val sized = if (size != null) modifier.size(size) else modifier

    Box(
        modifier = sized
            .clip(shape)
            .background(fallbackBrush(seed)),
        contentAlignment = Alignment.Center
    ) {
        if (artworkUri != null) {
            SubcomposeAsyncImage(
                model = artworkUri,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
                loading = {},
                error = { FallbackGlyph(size ?: 48.dp) }
            )
        } else {
            FallbackGlyph(size ?: 48.dp)
        }
    }
}

@Composable
private fun FallbackGlyph(size: Dp) {
    Icon(
        imageVector = Icons.Rounded.MusicNote,
        contentDescription = null,
        tint = Color.White.copy(alpha = 0.55f),
        modifier = Modifier.size(size * 0.42f)
    )
}

private fun fallbackBrush(seed: Long): Brush {
    // Stable hue per album so the same record always looks the same.
    val hue = ((seed * 47L) % 360L + 360L) % 360L
    val start = hsl(hue.toFloat(), 0.42f, 0.30f)
    val end = hsl((hue + 42f) % 360f, 0.34f, 0.14f)
    return Brush.linearGradient(listOf(start, end))
}

private fun hsl(h: Float, s: Float, l: Float): Color {
    val c = (1f - kotlin.math.abs(2f * l - 1f)) * s
    val x = c * (1f - kotlin.math.abs((h / 60f) % 2f - 1f))
    val m = l - c / 2f
    val (r, g, b) = when {
        h < 60f -> Triple(c, x, 0f)
        h < 120f -> Triple(x, c, 0f)
        h < 180f -> Triple(0f, c, x)
        h < 240f -> Triple(0f, x, c)
        h < 300f -> Triple(x, 0f, c)
        else -> Triple(c, 0f, x)
    }
    return Color(r + m, g + m, b + m)
}

@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text.uppercase(),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier
    )
}
