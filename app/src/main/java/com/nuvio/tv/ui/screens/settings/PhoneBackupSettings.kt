package com.nuvio.tv.ui.screens.settings

import android.os.Build
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import com.nuvio.tv.core.backup.KkBackupDownloadServer
import com.nuvio.tv.core.backup.KkPhoneBackup
import com.nuvio.tv.livetv.crash.RestoreFromPhoneServer
import com.nuvio.tv.ui.components.NuvioDialog

/** Settings › About: back this TV up to a phone, or restore it from one (Nuvio KE idea). */
@Composable
internal fun PhoneBackupRows() {
    var mode by remember { mutableStateOf<String?>(null) }
    SettingsActionRow(
        title = "Back up this TV to your phone",
        subtitle = "Saves this TV's profiles (including ones only on this TV), settings, filters and Continue Watching as a file on your phone. Sign-ins and the VPN aren't included.",
        trailingIcon = Icons.AutoMirrored.Filled.KeyboardArrowRight,
        onClick = { mode = "backup" }
    )
    SettingsActionRow(
        title = "Restore this TV from your phone",
        subtitle = "Puts a backup file back, for example after clearing the app's data. Sign in first; the TV restarts after.",
        trailingIcon = Icons.AutoMirrored.Filled.KeyboardArrowRight,
        onClick = { mode = "restore" }
    )
    when (mode) {
        "backup" -> BackupToPhoneDialog(onDismiss = { mode = null })
        "restore" -> RestoreFromPhoneDialog(onDismiss = { mode = null })
    }
}

@Composable
private fun BackupToPhoneDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    var handle by remember { mutableStateOf<KkBackupDownloadServer.Handle?>(null) }
    DisposableEffect(Unit) {
        handle = KkBackupDownloadServer.start(KkPhoneBackup.fileName()) { KkPhoneBackup.export(context.applicationContext) }
        onDispose { handle?.stop() }
    }
    PhoneQrDialog(
        title = "Back up to your phone",
        url = handle?.url,
        note = "Open it on your phone and press Download backup.",
        status = null,
        onDismiss = onDismiss
    )
}

@Composable
private fun RestoreFromPhoneDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    var handle by remember { mutableStateOf<RestoreFromPhoneServer.Handle?>(null) }
    var status by remember { mutableStateOf<String?>(null) }
    DisposableEffect(Unit) {
        val tv = Build.MODEL ?: "TV"
        val texts = RestoreFromPhoneServer.Texts(
            languageTag = "en",
            isRtl = false,
            title = "Restore Kable Killers TV",
            connectedTo = "Connected to $tv",
            heading = "Restore this TV",
            instructions = "Choose the Kable Killers TV backup file you saved (Google Drive, Downloads, Files) and send it.",
            choose = "Choose backup file",
            selected = "Selected:",
            send = "Send to TV",
            replace = "Choose a different file",
            sending = "Sending…",
            received = "Sent. Check your TV.",
            tooLarge = "That file is too big to be a backup.",
            unreachable = "The TV couldn't use that file.",
            nothing = "Nothing was sent.",
            networkNote = "Your phone and TV need to be on the same Wi-Fi."
        )
        handle = RestoreFromPhoneServer.start(texts, accent = "#d4af37") { text ->
            val message = runCatching { KkPhoneBackup.stageRestore(context.applicationContext, text) }
                .getOrElse { throw it }
            status = message
            KkPhoneBackup.restartApp(context.applicationContext)
            message
        }
        onDispose { handle?.stop() }
    }
    PhoneQrDialog(
        title = "Restore from your phone",
        url = handle?.url,
        note = "Open it on your phone, choose your backup file and send it.",
        status = status,
        onDismiss = onDismiss
    )
}

@Composable
private fun PhoneQrDialog(title: String, url: String?, note: String, status: String?, onDismiss: () -> Unit) {
    val qr = remember(url) { url?.let { qrBitmap(it) } }
    NuvioDialog(onDismiss = onDismiss, title = title) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (url == null) {
                Text("This TV isn't on a home network right now.", color = Color.White, fontSize = 16.sp)
            } else {
                qr?.let {
                    Box(Modifier.clip(RoundedCornerShape(12.dp)).background(Color.White).padding(10.dp)) {
                        Image(it.asImageBitmap(), contentDescription = null, modifier = Modifier.size(220.dp))
                    }
                }
                Text("Scan with your phone (same Wi-Fi), or open:", color = Color.White.copy(alpha = 0.8f), fontSize = 14.sp)
                Text(url, color = Color.White, fontSize = 16.sp)
                Text(note, color = Color.White.copy(alpha = 0.8f), fontSize = 14.sp)
            }
            status?.let { Text(it, color = Color(0xFFD4AF37), fontSize = 15.sp) }
        }
    }
}
