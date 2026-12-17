/*
 * Dandelya (version modifiée de Metrolist, 2026)
 * Licensed under GPL-3.0 | See git history for contributors
 *
 * La mise à jour obligatoire : la nouvelle version est téléchargée puis proposée à
 * l'installateur sans attendre de choix. La demande d'autorisation et l'installation reprennent
 * UpdatesScreen.kt.
 */

package com.metrolist.android.update

import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.dandelya_update_allow
import com.metrolist.shared.generated.resources.dandelya_update_downloading
import com.metrolist.shared.generated.resources.dandelya_update_failed
import com.metrolist.shared.generated.resources.dandelya_update_install
import com.metrolist.shared.generated.resources.dandelya_update_later
import com.metrolist.shared.generated.resources.dandelya_update_retry
import com.metrolist.shared.generated.resources.dandelya_update_title
import com.metrolist.shared.ui.components.AlertDialog
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

@Composable
fun MandatoryUpdate() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by AppUpdateManager.state.collectAsState()
    var postponed by remember { mutableStateOf(false) }
    var offeredInstall by remember { mutableStateOf<String?>(null) }

    val current = state
    val release = current.pendingRelease ?: return

    fun install(downloaded: AppUpdateState.Downloaded) {
        scope.launch { AppUpdateManager.install(context, downloaded) }
    }

    val permission =
        rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            val downloaded = AppUpdateManager.state.value as? AppUpdateState.Downloaded
            if (downloaded != null && AppUpdateManager.canInstallPackages(context)) install(downloaded)
        }

    LaunchedEffect(current) {
        when (current) {
            is AppUpdateState.Available -> AppUpdateManager.download(context, release)
            is AppUpdateState.Downloaded ->
                if (offeredInstall != release.updateKey && AppUpdateManager.canInstallPackages(context)) {
                    offeredInstall = release.updateKey
                    install(current)
                }
            else -> Unit
        }
    }

    // Sans réseau, l'application reste utilisable : seul un échec peut être remis à plus tard.
    if (postponed && current is AppUpdateState.Error) return

    AlertDialog(
        onDismissRequest = {},
        title = { Text(stringResource(Res.string.dandelya_update_title, release.version)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                when (current) {
                    is AppUpdateState.Error -> Text(stringResource(Res.string.dandelya_update_failed))
                    is AppUpdateState.Downloading -> {
                        Text(stringResource(Res.string.dandelya_update_downloading))
                        LinearProgressIndicator(
                            progress = { current.progress / 100f },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    else -> {
                        Text(stringResource(Res.string.dandelya_update_downloading))
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                }
            }
        },
        confirmButton = {
            when (current) {
                is AppUpdateState.Downloaded ->
                    TextButton(
                        enabled = !current.installing,
                        onClick = {
                            if (AppUpdateManager.canInstallPackages(context)) {
                                install(current)
                            } else {
                                permission.launch(
                                    Intent(
                                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                        "package:${context.packageName}".toUri(),
                                    ),
                                )
                            }
                        },
                    ) {
                        Text(
                            stringResource(
                                if (AppUpdateManager.canInstallPackages(context)) {
                                    Res.string.dandelya_update_install
                                } else {
                                    Res.string.dandelya_update_allow
                                },
                            ),
                        )
                    }
                is AppUpdateState.Error ->
                    TextButton(onClick = { scope.launch { AppUpdateManager.download(context, release) } }) {
                        Text(stringResource(Res.string.dandelya_update_retry))
                    }
                else -> Unit
            }
        },
        dismissButton =
            if (current is AppUpdateState.Error) {
                {
                    TextButton(onClick = { postponed = true }) {
                        Text(stringResource(Res.string.dandelya_update_later))
                    }
                }
            } else {
                null
            },
    )
}

/** La version que porte cet état, comme dans UpdatesScreen.kt. */
private val AppUpdateState.pendingRelease: GitHubRelease?
    get() =
        when (this) {
            is AppUpdateState.Available -> release
            is AppUpdateState.Downloading -> release
            is AppUpdateState.Downloaded -> release
            is AppUpdateState.Error -> release
            else -> null
        }