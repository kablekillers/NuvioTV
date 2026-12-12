package com.nuvio.tv.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue

/**
 * A search box's text kept right in the composable, so the keyboard sees every change at once.
 *
 * Search boxes used to show a ViewModel's query directly. That value comes back a frame or more
 * later, and voice typing on TV keyboards sends a phrase as a run of quick edits: each late
 * echo put an older text back over the newer one, so only the first word stayed.
 *
 * Changes made elsewhere (clearing, a picked suggestion, the trimmed query after a search) still
 * show up: anything that isn't an echo of what was just typed replaces the box's text.
 */
class ImeSafeText internal constructor(initial: String) {
    var value by mutableStateOf(TextFieldValue(initial, TextRange(initial.length)))
        private set
    private val sent = ArrayDeque<String>()

    /** Call from the field's onValueChange; forwards the text to [onChange] when it changed. */
    fun onEdit(edited: TextFieldValue, onChange: (String) -> Unit) {
        val changed = edited.text != value.text
        value = edited
        if (changed) {
            sent.addLast(edited.text)
            while (sent.size > 32) sent.removeFirst()
            onChange(edited.text)
        }
    }

    /** Call with the outside query every recomposition. */
    fun sync(external: String) {
        if (external == value.text) {
            sent.clear()
            return
        }
        // An echo of something typed a moment ago: keep what's in the box.
        if (external in sent) return
        value = TextFieldValue(external, TextRange(external.length))
        sent.clear()
    }
}

@Composable
fun rememberImeSafeText(external: String): ImeSafeText {
    val holder = remember { ImeSafeText(external) }
    holder.sync(external)
    return holder
}
