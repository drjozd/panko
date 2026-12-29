package panko.app.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.TimePickerDefaults
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import panko.app.ui.theme.Panko

@Composable
private fun DialogButton(text: String, enabled: Boolean = true, onClick: () -> Unit) =
    TextButton(onClick, enabled = enabled) { Text(text, style = Panko.type.bodyStrong, color = if (enabled) Panko.colors.text else Panko.colors.textFaint) }

/** Asks for a whole number in [range]; the Save button stays off until the value is valid. */
@Composable
fun NumberDialog(title: String, current: Int, range: IntRange, unit: String, onSave: (Int) -> Unit, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf(current.toString()) }
    val value = text.toIntOrNull()
    val ok = value != null && value in range
    AlertDialog(
        onDismissRequest = onDismiss, containerColor = Panko.colors.surface,
        title = { Text(title, style = Panko.type.title) },
        text = {
            OutlinedTextField(text, { text = it.filter(Char::isDigit).take(6) }, Modifier.fillMaxWidth(), singleLine = true,
                suffix = { Text(unit) }, isError = !ok,
                supportingText = { Text("${range.first}–${range.last} $unit".trim()) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { if (ok) onSave(value!!) }),
                colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = Panko.colors.primary, cursorColor = Panko.colors.primary))
        },
        confirmButton = { DialogButton("Save", ok) { onSave(value!!) } },
        dismissButton = { DialogButton("Cancel", onClick = onDismiss) },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TimeDialog(title: String, minuteOfDay: Int, onSave: (Int) -> Unit, onDismiss: () -> Unit) {
    val state = rememberTimePickerState(minuteOfDay / 60, minuteOfDay % 60, is24Hour = true)
    val c = Panko.colors
    AlertDialog(
        onDismissRequest = onDismiss, containerColor = c.surface,
        title = { Text(title, style = Panko.type.title) },
        text = {
            TimePicker(state, colors = TimePickerDefaults.colors(
                clockDialColor = c.surfaceRaised, selectorColor = c.primary, timeSelectorSelectedContainerColor = c.surfaceRaised,
                timeSelectorSelectedContentColor = c.primary, timeSelectorUnselectedContainerColor = c.surfaceRaised))
        },
        confirmButton = { DialogButton("Save") { onSave(state.hour * 60 + state.minute) } },
        dismissButton = { DialogButton("Cancel", onClick = onDismiss) },
    )
}

@Composable
fun ChoiceDialog(title: String, options: List<String>, selected: Int, onPick: (Int) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss, containerColor = Panko.colors.surface,
        title = { Text(title, style = Panko.type.title) },
        text = {
            Column {
                options.forEachIndexed { i, o ->
                    Row(Modifier.fillMaxWidth().selectable(i == selected, role = Role.RadioButton) { onPick(i) }.padding(vertical = Space.s),
                        verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(i == selected, null, colors = RadioButtonDefaults.colors(selectedColor = Panko.colors.primary))
                        Text(o, style = Panko.type.body, color = Panko.colors.text, modifier = Modifier.padding(start = Space.s))
                    }
                }
            }
        },
        confirmButton = { DialogButton("Close", onClick = onDismiss) },
    )
}

@Composable
fun TextDialog(title: String, hint: String, onSave: (String) -> Unit, onDismiss: () -> Unit, initial: String = "", confirm: String = "Add",
               maxLength: Int = 40) {
    var text by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss, containerColor = Panko.colors.surface,
        title = { Text(title, style = Panko.type.title) },
        text = {
            OutlinedTextField(text, { text = it.take(maxLength) }, Modifier.fillMaxWidth(), singleLine = true, placeholder = { Text(hint) },
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { if (text.isNotBlank()) onSave(text) }),
                colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = Panko.colors.primary, cursorColor = Panko.colors.primary))
        },
        confirmButton = { DialogButton(confirm, text.isNotBlank() || initial.isNotBlank()) { onSave(text) } },
        dismissButton = { DialogButton("Cancel", onClick = onDismiss) },
    )
}

@Composable
fun ConfirmDialog(title: String, message: String, confirm: String, destructive: Boolean = false, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss, containerColor = Panko.colors.surface,
        title = { Text(title, style = Panko.type.title) },
        text = { Text(message, style = Panko.type.body, color = Panko.colors.textMuted) },
        confirmButton = {
            TextButton(onConfirm) { Text(confirm, style = Panko.type.bodyStrong, color = if (destructive) Panko.colors.bad else Panko.colors.primary) }
        },
        dismissButton = { DialogButton("Cancel", onClick = onDismiss) },
    )
}

/** Age, sex, height and weight in one go: the first-run "about you" step. Fields start empty when not set. */
@Composable
fun ProfileDialog(age: Int?, male: Boolean, heightCm: Int?, weightKg: Int?, onSave: (Int, Boolean, Int, Int) -> Unit, onDismiss: () -> Unit) {
    var a by remember { mutableStateOf(age?.toString() ?: "") }
    var h by remember { mutableStateOf(heightCm?.toString() ?: "") }
    var w by remember { mutableStateOf(weightKg?.toString() ?: "") }
    var m by remember { mutableStateOf(male) }
    val av = a.toIntOrNull()?.takeIf { it in 5..110 }
    val hv = h.toIntOrNull()?.takeIf { it in 100..230 }
    val wv = w.toIntOrNull()?.takeIf { it in 30..250 }
    @Composable fun field(label: String, value: String, unit: String, ok: Boolean, set: (String) -> Unit) =
        OutlinedTextField(value, { set(it.filter(Char::isDigit).take(3)) }, Modifier.fillMaxWidth().padding(bottom = Space.s), singleLine = true,
            label = { Text(label) }, suffix = { Text(unit) }, isError = value.isNotEmpty() && !ok,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Next),
            colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = Panko.colors.primary, cursorColor = Panko.colors.primary))
    AlertDialog(
        onDismissRequest = onDismiss, containerColor = Panko.colors.surface,
        title = { Text("About you", style = Panko.type.title) },
        text = {
            Column {
                Text("Used for distance, calories and heart-rate zones. Stays on this phone.", style = Panko.type.label, color = Panko.colors.textMuted,
                    modifier = Modifier.padding(bottom = Space.m))
                field("Age", a, "years", av != null) { a = it }
                Row(Modifier.padding(bottom = Space.s), horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(Space.s)) {
                    Pill("Male", color = if (m) Panko.colors.onPrimary else Panko.colors.text, background = if (m) Panko.colors.primary else Panko.colors.surfaceRaised) { m = true }
                    Pill("Female", color = if (!m) Panko.colors.onPrimary else Panko.colors.text, background = if (!m) Panko.colors.primary else Panko.colors.surfaceRaised) { m = false }
                }
                field("Height", h, "cm", hv != null) { h = it }
                field("Weight", w, "kg", wv != null) { w = it }
            }
        },
        confirmButton = { DialogButton("Save", av != null && hv != null && wv != null) { onSave(av!!, m, hv!!, wv!!) } },
        dismissButton = { DialogButton("Later", onClick = onDismiss) },
    )
}

/** A short explanation with one button. */
@Composable
fun InfoDialog(title: String, body: String, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss, containerColor = Panko.colors.surface,
        title = { Text(title, style = Panko.type.title) },
        text = { Text(body, style = Panko.type.body, color = Panko.colors.textMuted) },
        confirmButton = { DialogButton("OK", onClick = onDismiss) },
    )
}
