package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.ui.viewmodel.CatalogRefreshFeedback
import com.example.ui.viewmodel.CatalogRefreshStatusKind
import kotlinx.coroutines.delay

const val CATALOG_FEEDBACK_AUTO_DISMISS_MS = 5_000L

@Composable
fun CatalogRefreshFloatingBannerOverlay(
    feedback: CatalogRefreshFeedback?,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    testTagPrefix: String = "discover_refresh",
    autoDismissDelayMs: Long = CATALOG_FEEDBACK_AUTO_DISMISS_MS
) {
    var lastNonNullFeedback by remember { mutableStateOf<CatalogRefreshFeedback?>(null) }
    if (feedback != null) {
        lastNonNullFeedback = feedback
    }
    val displayedFeedback = feedback ?: lastNonNullFeedback

    Box(
        modifier = modifier
            .fillMaxWidth()
            .windowInsetsPadding(
                WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)
            )
            .padding(top = 6.dp),
        contentAlignment = Alignment.TopCenter
    ) {
        AnimatedVisibility(
            visible = feedback != null,
            enter = fadeIn(animationSpec = tween(durationMillis = 180)) +
                slideInVertically(animationSpec = tween(durationMillis = 220)) { fullHeight ->
                    -fullHeight / 2
                },
            exit = fadeOut(animationSpec = tween(durationMillis = 160)) +
                slideOutVertically(animationSpec = tween(durationMillis = 180)) { fullHeight ->
                    -fullHeight / 2
                }
        ) {
            displayedFeedback?.let { active ->
                CatalogRefreshFeedbackBanner(
                    feedback = active,
                    onDismiss = {
                        if (feedback != null) {
                            onDismiss()
                        }
                    },
                    testTagPrefix = testTagPrefix,
                    autoDismissDelayMs = autoDismissDelayMs,
                    autoDismissEnabled = feedback != null
                )
            }
        }
    }
}

@Composable
fun CatalogRefreshFeedbackBanner(
    feedback: CatalogRefreshFeedback,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    testTagPrefix: String = "discover_refresh",
    autoDismissDelayMs: Long = CATALOG_FEEDBACK_AUTO_DISMISS_MS,
    autoDismissEnabled: Boolean = true
) {
    val currentOnDismiss by rememberUpdatedState(onDismiss)
    LaunchedEffect(feedback.id, feedback.autoDismissible, autoDismissDelayMs, autoDismissEnabled) {
        if (autoDismissEnabled && feedback.autoDismissible && autoDismissDelayMs > 0L) {
            val elapsed = (System.currentTimeMillis() - feedback.createdAtMs).coerceAtLeast(0L)
            val remainingMs = (autoDismissDelayMs - elapsed).coerceAtLeast(0L)
            delay(remainingMs)
            currentOnDismiss()
        }
    }

    val (containerColor, borderColor, contentColor) = when (feedback.kind) {
        CatalogRefreshStatusKind.UPDATED -> Triple(
            MaterialTheme.colorScheme.primaryContainer,
            MaterialTheme.colorScheme.primary,
            MaterialTheme.colorScheme.onBackground
        )
        CatalogRefreshStatusKind.ALREADY_CURRENT -> Triple(
            MaterialTheme.colorScheme.surface,
            MaterialTheme.colorScheme.outline,
            MaterialTheme.colorScheme.onSurfaceVariant
        )
        CatalogRefreshStatusKind.ERROR -> Triple(
            MaterialTheme.colorScheme.errorContainer,
            MaterialTheme.colorScheme.error,
            MaterialTheme.colorScheme.onErrorContainer
        )
    }

    Surface(
        color = containerColor,
        border = BorderStroke(1.dp, borderColor),
        shape = MaterialTheme.shapes.extraSmall,
        shadowElevation = 8.dp,
        tonalElevation = 2.dp,
        modifier = modifier
            .fillMaxWidth()
            .widthIn(max = 560.dp)
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .testTag("${testTagPrefix}_feedback_banner")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, top = 4.dp, bottom = 4.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = feedback.message,
                style = MaterialTheme.typography.bodySmall,
                color = contentColor,
                modifier = Modifier
                    .weight(1f)
                    .padding(vertical = 6.dp)
                    .testTag("${testTagPrefix}_feedback_text")
            )
            IconButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("${testTagPrefix}_feedback_dismiss")
            ) {
                Icon(
                    imageVector = Icons.Outlined.Close,
                    contentDescription = stringResource(R.string.discover_refresh_dismiss_cd),
                    tint = contentColor,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}
