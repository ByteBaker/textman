package dev.bytebaker.folio

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.text.SpannableString
import android.text.style.URLSpan
import android.text.util.Linkify
import android.widget.Toast
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal data class MessageLink(val text: String, val uri: Uri, val sensitive: Boolean = false) {
    val isPhone: Boolean get() = uri.scheme == "tel"
}

private fun messageLinks(body: String, verificationCode: String?): List<AnnotatedString.Range<MessageLink>> {
    val matches = SpannableString(body)
    Linkify.addLinks(matches, Linkify.WEB_URLS or Linkify.PHONE_NUMBERS)
    val links = matches.getSpans(0, body.length, URLSpan::class.java).mapNotNull { span ->
        val start = matches.getSpanStart(span)
        val end = matches.getSpanEnd(span)
        val link = MessageLink(body.substring(start, end), Uri.parse(span.url))
        when (link.uri.scheme) {
            "http", "https" -> AnnotatedString.Range(link, start, end)
            "tel" -> AnnotatedString.Range(link, start, end)
            else -> null
        }
    }.toMutableList()
    // Linkify misses short codes. Never turn digits within a URL or a longer number into a separate target.
    if (!verificationCode.isNullOrEmpty()) {
        val code = Regex("(?<![0-9])" + Regex.escape(verificationCode) + "(?![0-9])")
        for (match in code.findAll(body)) {
            val start = match.range.first
            val end = match.range.last + 1
            val existing = links.firstOrNull { start < it.end && end > it.start }
            if (existing != null) {
                if (!existing.item.isPhone || existing.item.text != verificationCode) continue
                links.remove(existing)
            }
            val link = MessageLink(verificationCode, Uri.fromParts("tel", verificationCode, null), sensitive = true)
            links.add(AnnotatedString.Range(link, start, end))
        }
        links.sortBy { it.start }
    }
    return links
}

@Composable
internal fun LinkedMessageText(
    body: String,
    verificationCode: String?,
    textOffset: Int,
    linksEnabled: Boolean,
    onTap: () -> Unit,
    onSelect: () -> Unit,
    onLink: (MessageLink) -> Unit,
) {
    val tapMessage by rememberUpdatedState(onTap)
    val linkAction by rememberUpdatedState(onLink)
    val selectMessage by rememberUpdatedState(onSelect)
    val matches = remember(body, verificationCode) { messageLinks(body, verificationCode) }
    val links = if (linksEnabled) matches else emptyList()
    val text = remember(body, links) {
        buildAnnotatedString {
            append(body)
            for (link in links) {
                addStyle(SpanStyle(textDecoration = TextDecoration.Underline), link.start, link.end)
            }
        }
    }
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    var showLinks by remember(body, linksEnabled) { mutableStateOf(false) }
    val modifier = if (links.isEmpty()) Modifier else Modifier
        .semantics {
            customActions = listOf(CustomAccessibilityAction("Links") { showLinks = true; true })
        }
        .pointerInput(links) {
            detectTapGestures(onLongPress = { selectMessage() }, onTap = { touch ->
                val link = layout?.let { result ->
                    val offset = result.getOffsetForPosition(touch)
                    // The nearest caret can be on either side of the character under the tap.
                    links.firstOrNull { range ->
                        (offset in range.start until range.end && result.getBoundingBox(offset).contains(touch)) ||
                            (offset - 1 in range.start until range.end && result.getBoundingBox(offset - 1).contains(touch))
                    }?.item
                }
                if (link == null) tapMessage() else linkAction(link)
            })
        }
    Text(text, modifier = modifier, onTextLayout = { layout = it },
        fontSize = (17 + textOffset).sp, lineHeight = (22 + textOffset).sp)
    if (showLinks) {
        AlertDialog(
            onDismissRequest = { showLinks = false },
            title = { Text("Links") },
            text = {
                LazyColumn(Modifier.heightIn(max = 320.dp)) {
                    items(links, key = { it.start }) { (link) ->
                        TextButton(onClick = { showLinks = false; linkAction(link) }, Modifier.fillMaxWidth()) {
                            Text(link.text)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showLinks = false }) { Text("Close") } },
        )
    }
}

@Composable
internal fun MessageLinkActions(link: MessageLink, onDismiss: () -> Unit) {
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(link.text, maxLines = 3, overflow = TextOverflow.Ellipsis) },
        dismissButton = {
            TextButton(onClick = {
                copyText(context, if (link.sensitive) "Verification code" else if (link.isPhone) "Phone number" else "Link",
                    if (link.isPhone) link.text else link.uri.toString(), sensitive = link.sensitive)
                onDismiss()
            }) { Text("Copy") }
        },
        confirmButton = {
            TextButton(onClick = {
                onDismiss()
                val intent = if (link.isPhone) Intent(Intent.ACTION_DIAL, link.uri)
                    else Intent(Intent.ACTION_VIEW, link.uri).addCategory(Intent.CATEGORY_BROWSABLE)
                try {
                    context.startActivity(intent)
                } catch (_: ActivityNotFoundException) {
                    val message = if (link.isPhone) "No dialer available" else "No app available to open this link"
                    Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
                }
            }) { Text(if (link.isPhone) "Call" else "Open link") }
        },
    )
}
