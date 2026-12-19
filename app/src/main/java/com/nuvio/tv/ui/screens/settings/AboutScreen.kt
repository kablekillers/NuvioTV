@file:OptIn(ExperimentalTvMaterial3Api::class, ExperimentalFoundationApi::class)

package com.nuvio.tv.ui.screens.settings

import com.nuvio.tv.ui.theme.NuvioTheme

import android.content.Intent
import android.net.Uri
import com.nuvio.tv.ui.util.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.nuvio.tv.BuildConfig
import com.nuvio.tv.R
import com.nuvio.tv.core.build.AppFeaturePolicy
import com.nuvio.tv.ui.components.MemberBrandWordmark

@Composable
fun AboutScreen(
    onNavigateToSupportersContributors: () -> Unit = {},
    onNavigateToLicensesAttributions: () -> Unit = {},
    onBackPress: () -> Unit = {}
) {
    BackHandler { onBackPress() }

    SettingsStandaloneScaffold(
        title = stringResource(R.string.about_title),
        subtitle = stringResource(R.string.about_subtitle)
    ) {
        AboutSettingsContent(
            onNavigateToSupportersContributors = onNavigateToSupportersContributors,
            onNavigateToLicensesAttributions = onNavigateToLicensesAttributions
        )
    }
}

@Composable
fun AboutSettingsContent(
    onNavigateToSupportersContributors: () -> Unit = {},
    onNavigateToLicensesAttributions: () -> Unit = {},
    initialFocusRequester: FocusRequester? = null
) {
    val context = LocalContext.current
    val aboutScrollState = rememberScrollState()
    var firstRowFocused by remember { mutableStateOf(false) }
    val firstRowModifier = Modifier.onFocusChanged { firstRowFocused = it.isFocused }
    val defaultBringIntoViewSpec = LocalBringIntoViewSpec.current
    val aboutBringIntoViewSpec = remember(aboutScrollState, defaultBringIntoViewSpec) {
        @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
        object : BringIntoViewSpec {
            override val scrollAnimationSpec = defaultBringIntoViewSpec.scrollAnimationSpec

            override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
                return if (firstRowFocused && offset + aboutScrollState.value + size <= containerSize) {
                    -aboutScrollState.value.toFloat()
                } else {
                    defaultBringIntoViewSpec.calculateScrollDistance(offset, size, containerSize)
                }
            }
        }
    }

    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        SettingsDetailHeader(
            title = stringResource(R.string.about_title),
            subtitle = stringResource(R.string.about_subtitle)
        )

        SettingsGroupCard(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            title = null
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                CompositionLocalProvider(LocalBringIntoViewSpec provides aboutBringIntoViewSpec) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(aboutScrollState),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        CompositionLocalProvider(LocalBringIntoViewSpec provides defaultBringIntoViewSpec) {
                            Spacer(modifier = Modifier.height(NuvioTheme.spacing.xs))

                            MemberBrandWordmark(
                                height = 40.dp,
                                contentDescription = stringResource(R.string.cd_nuvio_logo)
                            )

                            Text(
                                text = stringResource(R.string.about_made_with_love),
                                style = MaterialTheme.typography.labelSmall,
                                color = NuvioTheme.colors.TextSecondary,
                                textAlign = TextAlign.Center
                            )

                            Text(
                                text = stringResource(R.string.about_version, BuildConfig.VERSION_NAME) +
                                    BuildConfig.TEST_BUILD_ID.takeIf { it.isNotBlank() }?.let { " · test $it" }.orEmpty(),
                                style = MaterialTheme.typography.labelSmall,
                                color = NuvioTheme.colors.TextSecondary,
                                textAlign = TextAlign.Center
                            )

                            Spacer(modifier = Modifier.height(NuvioTheme.spacing.xxs))

                            if (AppFeaturePolicy.inAppUpdatesEnabled) {
                                UpdateChannelSettings(initialFocusRequester, modifier = firstRowModifier)
                            }

                            SettingsActionRow(
                                title = stringResource(R.string.about_privacy_policy),
                                subtitle = stringResource(R.string.about_privacy_policy_subtitle),
                                trailingIcon = Icons.Default.OpenInNew,
                                modifier = if (!AppFeaturePolicy.inAppUpdatesEnabled) {
                                    firstRowModifier.then(
                                        if (initialFocusRequester != null) Modifier.focusRequester(initialFocusRequester)
                                        else Modifier
                                    )
                                } else {
                                    Modifier
                                },
                                onClick = {
                                    val intent = Intent(
                                        Intent.ACTION_VIEW,
                                        Uri.parse("https://nuvio.tv/privacy-policy")
                                    )
                                    context.startActivity(intent)
                                }
                            )

                            if (AppFeaturePolicy.supportNuvioEnabled) {
                                SettingsActionRow(
                                    title = stringResource(R.string.support_nuvio_name),
                                    subtitle = stringResource(R.string.about_supporters_contributors_subtitle),
                                    trailingIcon = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                    onClick = onNavigateToSupportersContributors
                                )
                            }

                            SettingsActionRow(
                                title = "Crash report",
                                subtitle = "What happened the last time the app crashed, froze or was closed. Send a photo of it to support.",
                                trailingIcon = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                onClick = { com.nuvio.tv.livetv.crash.CrashCatcher.openLastReport(context) }
                            )

                            KkSendReportRow()

                            // Which build this is (test builds carry the commit), to tell test APKs apart.
                            SettingsActionRow(
                                title = "Build",
                                subtitle = "${com.nuvio.tv.BuildConfig.VERSION_NAME} (${com.nuvio.tv.BuildConfig.VERSION_CODE}) · ${com.nuvio.tv.BuildConfig.BUILD_TYPE} · KE features ${KK_KE_BUILD_TAG} · TMDB key: ${if (com.nuvio.tv.BuildConfig.TMDB_API_KEY.isNotBlank()) "yes" else "MISSING"}",
                                onClick = {}
                            )
                            SettingsActionRow(
                                title = "Test: trailer preview (${if (com.nuvio.tv.ui.components.trailerpreview.TrailerPreviewSettings.enabled.value) "on" else "off"})",
                                subtitle = com.nuvio.tv.ui.components.trailerpreview.TrailerPreviewSettings.lastEvent,
                                onClick = {}
                            )
                            SettingsActionRow(
                                title = "Test: Kable Killers picks",
                                subtitle = "${com.nuvio.tv.core.scout.ScoutPicksRepository.lastStatus} · row has ${com.nuvio.tv.core.scout.ScoutHomeRow.instance?.picks?.value?.size ?: -1} to show",
                                onClick = {}
                            )

                            PhoneBackupRows()

                            SettingsActionRow(
                                title = stringResource(R.string.about_licenses_attributions),
                                subtitle = stringResource(R.string.about_licenses_attributions_subtitle),
                                trailingIcon = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                onClick = onNavigateToLicensesAttributions
                            )
                        }
                    }
                }
                SettingsVerticalScrollIndicators(state = aboutScrollState)
            }
        }
    }
}

/** Nuvio KE port (report codes): send a report to Kable Killers and show the code to read out. */
@Composable
private fun KkSendReportRow(viewModel: com.nuvio.tv.core.report.KkReportViewModel = androidx.hilt.navigation.compose.hiltViewModel()) {
    val state by viewModel.state.collectAsState()
    var open by remember { mutableStateOf(false) }
    SettingsActionRow(
        title = "Send a report to Kable Killers",
        subtitle = "Sends what support needs (device, app, last crash, recent log, with passwords and links' keys removed) and gives you a code to read out.",
        trailingIcon = Icons.AutoMirrored.Filled.KeyboardArrowRight,
        onClick = {
            open = true
            viewModel.send()
        }
    )
    if (open) {
        com.nuvio.tv.ui.components.NuvioDialog(
            onDismiss = {
                open = false
                viewModel.reset()
            },
            title = "Report",
            subtitle = null
        ) {
            when (val current = state) {
                com.nuvio.tv.core.report.KkReportViewModel.State.Idle,
                com.nuvio.tv.core.report.KkReportViewModel.State.Sending ->
                    androidx.tv.material3.Text("Sending…", color = androidx.compose.ui.graphics.Color.White)
                is com.nuvio.tv.core.report.KkReportViewModel.State.Sent -> {
                    androidx.tv.material3.Text(
                        "Sent. Give Kable Killers this code:",
                        color = androidx.compose.ui.graphics.Color.White.copy(alpha = 0.85f)
                    )
                    androidx.tv.material3.Text(
                        current.code,
                        color = androidx.compose.ui.graphics.Color(0xFFD4AF37),
                        fontSize = androidx.compose.ui.unit.TextUnit(44f, androidx.compose.ui.unit.TextUnitType.Sp),
                        fontWeight = androidx.compose.ui.text.font.FontWeight.Bold
                    )
                }
                is com.nuvio.tv.core.report.KkReportViewModel.State.Failed -> {
                    androidx.tv.material3.Text(current.message, color = androidx.compose.ui.graphics.Color.White)
                    SettingsActionRow(title = "Try again", subtitle = null, onClick = { viewModel.send() })
                }
            }
        }
    }
}

/** Bumped with each KE-features test build. */
private const val KK_KE_BUILD_TAG = "test 6"
