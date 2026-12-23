package dev.bytebaker.folio

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun SenderAvatar(address: String, selected: Boolean = false, contact: ContactBadge? = null,
    onSelect: (() -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    val name = senderTitle(address, contact)
    val logo = if (!selected && contact?.photo == null && LocalSenderLogos.current) {
        remember(address) { senderLogo(address) }
    } else null
    val background = when {
        selected -> colors.primary
        logo != null -> Color.White
        else -> colors.primaryContainer
    }
    val action = if (onSelect == null) Modifier else {
        val label = contact?.numberLabel?.let { " | $it" }.orEmpty()
        Modifier.clickable(role = Role.Button, onClick = onSelect).semantics {
            contentDescription = (if (selected) "Deselect " else "Select ") + name + label
        }
    }
    Box(Modifier.size(40.dp).clip(CircleShape).background(background).then(action),
        contentAlignment = Alignment.Center) {
        Box(Modifier.clearAndSetSemantics { }) {
            when {
                selected -> Icon(Icons.Default.Check, null, tint = colors.onPrimary)
                contact?.photo != null -> Image(contact.photo.asImageBitmap(), null,
                    Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                logo != null -> {
                    // Both a 28 dp square and a 36 x 12 dp wordmark fit inside the circle.
                    val mark = painterResource(logo)
                    val wide = mark.intrinsicSize.width >= 3 * mark.intrinsicSize.height
                    Image(mark, null, Modifier.size(if (wide) 36.dp else 28.dp), contentScale = ContentScale.Fit)
                }
                else -> {
                    val initials = remember(address, name, contact?.name) {
                        if (contact?.name == null && MessagingActions.canReply(address)) "#"
                        else name.split(' ', '-').filter { it.isNotBlank() }.take(2)
                            .joinToString("") { it.take(1) }.uppercase()
                    }
                    Text(initials, Modifier.size(34.dp).wrapContentSize(), color = colors.onPrimaryContainer,
                        maxLines = 1, autoSize = TextAutoSize.StepBased(8.sp, 16.sp, 1.sp))
                }
            }
        }
    }
}
