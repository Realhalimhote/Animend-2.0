package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.runtime.rememberUpdatedState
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
fun CatalogRefreshFeedbackBanner(
    feedback: CatalogRefreshFeedback,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    testTagPrefix: String = "discover_refresh",
    autoDismissDelayMs: Long = CATALOG_FEEDBACK_AUTO_DISMISS_MS
) {
    val currentOnDismiss by rememberUpdatedState(onDismiss)
    LaunchedEffect(feedback.id, feedback.autoDismissible, autoDismissDelayMs) {
        if (feedback.autoDismissible && autoDismissDelayMs > 0L) {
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
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 8.dp)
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
