package dev.bytebaker.folio.transport

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.bytebaker.folio.MessagingActions
import dev.bytebaker.folio.phoneKey

/** Only the trailing query is editable. The outbox persists the whole draft. */
internal class RecipientInput(raw: String, private val country: String) {
    private val initial = raw.split(';', ',').map(String::trim).filter(String::isNotEmpty)
    var numbers by mutableStateOf(unique(initial.filter(MessagingActions::canReply)))
        private set
    var query by mutableStateOf(initial.filterNot(MessagingActions::canReply).joinToString(";"))
        private set
    var focused by mutableStateOf(false)
    val pickedNames = mutableStateMapOf<String, String>()

    private fun unique(items: List<String>) = items.distinctBy { phoneKey(it, country) ?: it.filter(Char::isDigit) }

    private fun update(writer: SmsWriter, values: List<String>, text: String = "") {
        val item = writer.entry ?: return
        if (writer.busy || item.status != SendStatus.DRAFT) return
        numbers = unique(values)
        query = text
        val recipient = (numbers + text).filter(String::isNotBlank).joinToString(";")
        if (item.recipient != recipient) writer.edit(item.copy(recipient = recipient))
    }

    fun type(text: String, writer: SmsWriter) {
        val parts = text.split(',', ';', '\n')
        val complete = parts.dropLast(1).map(String::trim).filter(String::isNotEmpty)
        if (complete.all(MessagingActions::canReply)) update(writer, numbers + complete, parts.last())
        else update(writer, numbers, text)
    }

    fun commit(writer: SmsWriter): Boolean {
        if (query.isBlank()) return numbers.isNotEmpty()
        if (!MessagingActions.canReply(query)) return false
        update(writer, numbers + query.trim())
        return true
    }

    fun pick(contact: SmsContact, writer: SmsWriter) {
        if (contact.name.isNotBlank()) pickedNames[contact.number] = contact.name
        update(writer, numbers + contact.number)
    }

    fun remove(number: String, writer: SmsWriter) = update(writer, numbers - number, query)

    fun edit(number: String, writer: SmsWriter) {
        if (query.isNotBlank() && !commit(writer)) return
        update(writer, numbers - number, number)
    }
}

@Composable
internal fun RecipientBar(writer: SmsWriter, input: RecipientInput, access: RecipientContactsAccess,
    onClose: () -> Unit, onNext: () -> Unit) {
    val item = writer.entry
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val editable = item?.status == SendStatus.DRAFT && !writer.busy
    var initialFocus by rememberSaveable { mutableStateOf(true) }
    fun startTyping() {
        focus.requestFocus()
        keyboard?.show()
    }
    LaunchedEffect(item?.id) {
        if (item != null && initialFocus) {
            initialFocus = false
            if (item.recipient.isEmpty()) startTyping()
        }
    }
    val pick = rememberContactPicker(onContact = { contact ->
        input.pick(contact, writer)
        onNext()
    }, onError = { writer.problem = it })
    Row(Modifier.fillMaxWidth().height(56.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
        Text("New message", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        IconButton(onClick = writer::toggleHistory, enabled = !writer.busy) { Icon(Icons.Filled.MoreVert, "Drafts and recent sends") }
    }
    Row(Modifier.fillMaxWidth().padding(start = 16.dp).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("To:", Modifier.clickable(enabled = editable) { startTyping() }.padding(end = 8.dp))
        val scroll = rememberScrollState()
        LaunchedEffect(input.numbers.size, scroll.maxValue) { scroll.scrollTo(scroll.maxValue) }
        FlowRow(Modifier.weight(1f).heightIn(max = 126.dp).verticalScroll(scroll)
            .clickable(enabled = editable) { startTyping() }, horizontalArrangement = Arrangement.spacedBy(6.dp),
            itemVerticalAlignment = Alignment.CenterVertically) {
            for (number in input.numbers) key(number) {
                val label = input.pickedNames[number] ?: rememberRecipientName(number, access.granted) ?: number
                Surface(shape = CircleShape, color = MaterialTheme.colorScheme.secondaryContainer,
                    modifier = Modifier.padding(vertical = 3.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(label, Modifier.weight(1f, fill = false).clickable(enabled = editable) {
                            input.edit(number, writer)
                            startTyping()
                        }.padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = 6.dp),
                            style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (editable) IconButton(onClick = { input.remove(number, writer) }, modifier = Modifier.size(34.dp)) {
                            Icon(Icons.Default.Close, "Remove $label", Modifier.size(16.dp))
                        }
                    }
                }
            }
            if (item == null || item.status == SendStatus.DRAFT) {
                BasicTextField(input.query, { input.type(it, writer) },
                    Modifier.widthIn(min = 84.dp).weight(1f).heightIn(min = 44.dp).focusRequester(focus)
                        .onFocusChanged {
                            if (input.focused && !it.isFocused) input.commit(writer)
                            input.focused = it.isFocused
                        },
                    enabled = editable, singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                    keyboardActions = KeyboardActions(onNext = { if (input.commit(writer)) onNext() }),
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    decorationBox = { field ->
                        Box(contentAlignment = Alignment.CenterStart) {
                            if (input.numbers.isEmpty() && input.query.isEmpty())
                                Text("Name or number", color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                            field()
                        }
                    })
            }
        }
        IconButton(enabled = editable, onClick = {
            if (input.query.isNotBlank() && MessagingActions.canReply(input.query)) input.commit(writer)
            pick()
        }) { Icon(Icons.Filled.Person, "Choose contact") }
    }
}
