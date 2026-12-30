package io.github.tophtab.lspstore.ui.components

import android.text.Html
import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import coil.size.Precision
import io.github.tophtab.lspstore.data.device.PackageIcon
import io.github.tophtab.lspstore.domain.model.InstalledModule
import io.github.tophtab.lspstore.domain.model.Module
import io.github.tophtab.lspstore.ui.design.Extension
import io.github.tophtab.lspstore.ui.design.KomiText
import io.github.tophtab.lspstore.ui.theme.KomiTextRole
import java.time.Instant

@Composable
fun ModuleAvatar(
    module: Module,
    size: Int = 48,
    installed: InstalledModule? = null,
) {
    val avatar = module.contributorAvatarUrl
    val shape = MaterialTheme.shapes.small
    val monogram =
        module.title
            .trim()
            .take(2)
            .uppercase()
    when {
        installed != null -> {
            PackageAvatar(
                packageName = installed.packageName,
                label = module.title,
                lastUpdateTime = installed.lastUpdateTime,
                size = size,
            )
        }

        !avatar.isNullOrBlank() -> {
            AsyncImage(
                model = avatar,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier =
                    Modifier
                        .size(size.dp)
                        .clip(shape)
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh),
            )
        }

        else -> {
            MonogramTile(monogram, size, shape)
        }
    }
}

/**
 * Launcher icon for an installed package, with the same tile treatment as
 * [ModuleAvatar]. Used by the installed list, where only the package name is
 * known.
 */
@Composable
fun PackageAvatar(
    packageName: String,
    label: String?,
    lastUpdateTime: Long,
    size: Int = 44,
) {
    val context = LocalContext.current
    val sizePx = with(LocalDensity.current) { size.dp.roundToPx() }
    val request =
        remember(context, packageName, lastUpdateTime, sizePx) {
            ImageRequest
                .Builder(context)
                .data(PackageIcon(packageName, lastUpdateTime, sizePx))
                .size(sizePx)
                .precision(Precision.EXACT)
                .build()
        }
    val shape = MaterialTheme.shapes.small
    Box(Modifier.size(size.dp).clip(shape)) {
        Box(Modifier.clearAndSetSemantics {}) {
            MonogramTile(
                label
                    .orEmpty()
                    .trim()
                    .take(2)
                    .uppercase(),
                size,
                shape,
            )
        }
        AsyncImage(
            model = request,
            contentDescription = label,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

@Composable
private fun MonogramTile(
    monogram: String,
    size: Int,
    shape: androidx.compose.ui.graphics.Shape,
) {
    val glyphFontSize = with(LocalDensity.current) { (size * 0.36f).dp.toSp() }
    Surface(
        modifier = Modifier.size(size.dp),
        shape = shape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Box(contentAlignment = Alignment.Center) {
            if (monogram.isBlank()) {
                Icon(
                    Icons.Filled.Extension,
                    contentDescription = null,
                    modifier = Modifier.size((size * 0.4f).dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                KomiText(
                    text = monogram,
                    role = KomiTextRole.Title,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = glyphFontSize,
                    maxLines = 1,
                )
            }
        }
    }
}

fun formatRelativeTime(instant: Instant?): String {
    if (instant == null) return ""
    return DateUtils
        .getRelativeTimeSpanString(
            instant.toEpochMilli(),
            System.currentTimeMillis(),
            DateUtils.MINUTE_IN_MILLIS,
        ).toString()
}

/**
 * Memoises [formatRelativeTime] across recompositions until [instant] or the
 * active locale/configuration changes.
 */
@Composable
fun rememberRelativeTime(instant: Instant?): String {
    val configuration = LocalConfiguration.current
    return remember(instant, configuration) {
        formatRelativeTime(instant)
    }
}

internal fun htmlToPlainText(raw: String?): String? =
    raw
        ?.takeIf { it.isNotBlank() }
        ?.let { Html.fromHtml(it, Html.FROM_HTML_MODE_LEGACY).toString().trim() }
        ?.takeIf { it.isNotEmpty() }
