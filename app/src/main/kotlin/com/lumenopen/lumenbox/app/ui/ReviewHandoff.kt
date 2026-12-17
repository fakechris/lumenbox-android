package com.lumenopen.lumenbox.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import com.lumenopen.lumenbox.app.R
import com.lumenopen.lumenbox.contract.InboxDecisionItem
import com.lumenopen.lumenbox.inbox.InboxLanding
import java.net.URI
import java.net.URLEncoder

internal fun reviewWebUrl(organisationOrigin: String?, workId: String?): String? {
    if (organisationOrigin == null || workId.isNullOrBlank()) return null
    val origin = runCatching { URI(organisationOrigin) }.getOrNull() ?: return null
    if (!origin.scheme.equals("https", ignoreCase = true) || origin.host == null ||
        origin.rawUserInfo != null || origin.rawQuery != null || origin.rawFragment != null ||
        origin.rawPath !in listOf("", "/")
    ) return null
    return "${origin.toASCIIString().trimEnd('/')}/?task=${URLEncoder.encode(workId, "UTF-8")}"
}

@Composable
internal fun ReviewHandoff(
    item: InboxDecisionItem,
    organisationOrigin: String?,
    landing: InboxLanding,
    onOpenLanding: (InboxLanding) -> Unit,
    openUrl: ((String) -> Unit)? = null,
) {
    val uriHandler = LocalUriHandler.current
    val url = reviewWebUrl(organisationOrigin, item.workId)
    var browserFailed by remember(url) { mutableStateOf(false) }
    if (url != null) {
        OutlinedButton(onClick = {
            browserFailed = runCatching { (openUrl ?: uriHandler::openUri)(url) }.isFailure
        }) {
            Text(stringResource(R.string.inbox_review_open_web))
        }
    }
    if (url == null || browserFailed) {
        Text(
            stringResource(
                when {
                    landing is InboxLanding.InPlace -> R.string.inbox_review_find_on_board
                    url == null -> R.string.inbox_review_no_web_address
                    else -> R.string.inbox_review_browser_unavailable
                },
            ),
            style = MaterialTheme.typography.bodySmall,
        )
    }
    if (landing !is InboxLanding.InPlace) {
        OutlinedButton(onClick = { onOpenLanding(landing) }) {
            Text(
                stringResource(
                    if (landing is InboxLanding.TaskDetail) R.string.inbox_review_open_task
                    else R.string.board_open_conversation,
                ),
            )
        }
    }
}
