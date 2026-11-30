package com.nuvio.tv.ui.screens.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChildCare
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.Text
import com.nuvio.tv.core.contentfilter.ContentFilterManager
import com.nuvio.tv.core.contentfilter.ContentFilterPackNames
import com.nuvio.tv.core.contentfilter.RatingLimit
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.ui.components.NuvioDialog
import com.nuvio.tv.ui.screens.account.InputField
import com.nuvio.tv.ui.theme.NuvioTheme
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

@HiltViewModel
class ContentFilterSettingsViewModel @Inject constructor(
    val manager: ContentFilterManager,
    val profileManager: ProfileManager,
) : ViewModel() {
    /** The parental PIN was entered on this visit (or none is set). */
    var unlocked by mutableStateOf(!manager.hasParentalPin())
}

/**
 * Settings > Content filters (ported from Nuvio KE's rating limits and content filter packs).
 * Applies to the profile that's open now; saved on this TV only.
 */
@Composable
internal fun ContentFilterSettingsContent(
    initialFocusRequester: FocusRequester? = null,
    viewModel: ContentFilterSettingsViewModel = hiltViewModel()
) {
    val manager = viewModel.manager
    val profileId by viewModel.profileManager.activeProfileId.collectAsStateWithLifecycle()
    val profiles by viewModel.profileManager.profiles.collectAsStateWithLifecycle()
    val all by manager.filters.collectAsStateWithLifecycle()
    val settings = all[profileId] ?: com.nuvio.tv.core.contentfilter.ProfileContentFilter()
    val profileName = profiles.firstOrNull { it.id == profileId }?.name ?: "this profile"
    val unlocked = viewModel.unlocked

    var askPin by remember { mutableStateOf(false) }
    var setPin by remember { mutableStateOf(false) }
    var editWords by remember { mutableStateOf(false) }
    val firstModifier = if (initialFocusRequester != null) Modifier.focusRequester(initialFocusRequester) else Modifier

    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        SettingsDetailHeader(
            title = "Content filters",
            subtitle = "For $profileName, on this TV. Hidden titles leave Home, Search and Continue Watching, and won't open. " +
                "Live TV, sports and music aren't filtered."
        )
        Column(
            Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            SettingsGroupCard(title = "Parental PIN") {
                if (!unlocked) {
                    SettingsActionRow(
                        title = "Unlock to make changes",
                        subtitle = "Enter the parental PIN to change this profile's filters.",
                        leadingIcon = Icons.Default.Lock,
                        onClick = { askPin = true },
                        modifier = firstModifier
                    )
                } else {
                    SettingsActionRow(
                        title = if (manager.hasParentalPin()) "Change parental PIN" else "Set a parental PIN",
                        subtitle = if (manager.hasParentalPin()) {
                            "Needed to change any profile's filters on this TV."
                        } else {
                            "Without one, anyone can turn these filters off. Set one before handing the remote to the kids."
                        },
                        leadingIcon = Icons.Default.LockOpen,
                        onClick = { setPin = true },
                        modifier = firstModifier
                    )
                    if (manager.hasParentalPin()) {
                        SettingsActionRow(
                            title = "Remove parental PIN",
                            subtitle = null,
                            onClick = {
                                manager.setParentalPin(null)
                                viewModel.unlocked = true
                            }
                        )
                    }
                }
            }

            SettingsGroupCard(title = "Rating limit") {
                val limit = settings.ratingLimit
                SettingsActionRow(
                    title = "Highest rating allowed",
                    subtitle = (limit?.detail ?: "Every rating") +
                        ". Unrated titles are hidden while a limit is on. Press to change.",
                    value = limit?.label ?: "No limit",
                    leadingIcon = Icons.Default.ChildCare,
                    enabled = unlocked,
                    onClick = {
                        val order = listOf<RatingLimit?>(null) + RatingLimit.entries
                        val next = order[(order.indexOf(limit) + 1) % order.size]
                        manager.update(profileId) { it.copy(ratingLimitKey = next?.key) }
                    }
                )
            }

            SettingsGroupCard(title = "Hide topics") {
                ContentFilterPackNames.forEach { (id, names) ->
                    val on = id in settings.enabledPacks
                    SettingsToggleRow(
                        title = names.first,
                        subtitle = names.second,
                        checked = on,
                        enabled = unlocked,
                        onToggle = {
                            manager.update(profileId) {
                                it.copy(enabledPacks = if (on) it.enabledPacks - id else it.enabledPacks + id)
                            }
                        }
                    )
                }
            }

            SettingsGroupCard(title = "My words") {
                SettingsActionRow(
                    title = "Hide titles with these words",
                    subtitle = settings.myWords.takeIf { it.isNotEmpty() }?.joinToString(", ")
                        ?: "Whole words or phrases in a title's name or description.",
                    leadingIcon = Icons.Default.TextFields,
                    enabled = unlocked,
                    onClick = { editWords = true }
                )
            }
        }
    }

    if (askPin) {
        PinDialog(
            title = "Parental PIN",
            subtitle = "Enter the parental PIN.",
            onSubmit = { pin ->
                if (manager.checkParentalPin(pin)) {
                    viewModel.unlocked = true
                    askPin = false
                    null
                } else {
                    "That PIN isn't right."
                }
            },
            onDismiss = { askPin = false }
        )
    }
    if (setPin) {
        PinDialog(
            title = "New parental PIN",
            subtitle = "4 to 8 digits. Keep it from the kids.",
            onSubmit = { pin ->
                if (pin.length < 4) {
                    "Use at least 4 digits."
                } else {
                    manager.setParentalPin(pin)
                    setPin = false
                    null
                }
            },
            onDismiss = { setPin = false }
        )
    }
    if (editWords) {
        WordsDialog(
            initial = settings.myWords.joinToString(", "),
            onSave = { text ->
                val words = text.split(',', '\n').map { it.trim() }.filter { it.isNotEmpty() }.distinct()
                manager.update(profileId) { it.copy(myWords = words) }
                editWords = false
            },
            onDismiss = { editWords = false }
        )
    }
}

/** [onSubmit] returns an error to show, or null when done. */
@Composable
private fun PinDialog(title: String, subtitle: String, onSubmit: (String) -> String?, onDismiss: () -> Unit) {
    var pin by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    NuvioDialog(onDismiss = onDismiss, title = title, subtitle = subtitle, suppressFirstKeyUp = false) {
        Column(verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.sm)) {
            InputField(
                value = pin,
                onValueChange = { value -> pin = value.filter(Char::isDigit).take(8); error = null },
                placeholder = "PIN",
                keyboardType = KeyboardType.NumberPassword,
                isPassword = true,
                imeAction = ImeAction.Done,
                onImeAction = { error = onSubmit(pin) },
                modifier = Modifier.fillMaxWidth().focusRequester(focus)
            )
            error?.let { Text(it, color = Color(0xFFFF8A80), fontSize = 15.sp) }
            DialogButtons(confirm = "OK", onConfirm = { error = onSubmit(pin) }, onDismiss = onDismiss)
        }
    }
}

@Composable
private fun WordsDialog(initial: String, onSave: (String) -> Unit, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf(initial) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    NuvioDialog(
        onDismiss = onDismiss,
        title = "My words",
        subtitle = "Separate words or phrases with commas. Leave empty to turn off.",
        suppressFirstKeyUp = false
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.sm)) {
            InputField(
                value = text,
                onValueChange = { text = it.take(500) },
                placeholder = "e.g. zombie, haunted house",
                imeAction = ImeAction.Done,
                onImeAction = { onSave(text) },
                modifier = Modifier.fillMaxWidth().focusRequester(focus)
            )
            DialogButtons(confirm = "Save", onConfirm = { onSave(text) }, onDismiss = onDismiss)
        }
    }
}

@Composable
private fun DialogButtons(confirm: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.md)) {
        Button(
            onClick = onDismiss,
            modifier = Modifier.weight(1f),
            colors = ButtonDefaults.colors(
                containerColor = NuvioTheme.colors.BackgroundCard,
                contentColor = NuvioTheme.colors.TextPrimary
            )
        ) { Text("Cancel") }
        Button(onClick = onConfirm, modifier = Modifier.weight(1f)) { Text(confirm) }
    }
}
