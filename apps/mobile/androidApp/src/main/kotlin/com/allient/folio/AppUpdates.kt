package com.allient.folio

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.withResumed
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.io.File

internal enum class UpdateStep { Checking, Current, Failed, Offer, Download, Retry, Ready, Permission, InstallFailed }

internal data class UpdateUi(
    val step: UpdateStep, val release: UpdateRelease? = null, val automatic: Boolean = false,
    val count: Long = 0, val total: Long? = null, val file: File? = null
)

internal class AppUpdates(app: Application) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("moxue_updates", Context.MODE_PRIVATE)
    private val client = AppUpdater(app)
    private var work: Job? = null
    var ui by mutableStateOf<UpdateUi?>(null)
        private set

    fun check(manual: Boolean = true) {
        val now = System.currentTimeMillis()
        if (!manual) {
            if (!UpdatePolicy.due(now, prefs.getLong("last", 0))) return
            prefs.edit().putLong("last", now).apply()
        }
        dismiss()
        if (manual) ui = UpdateUi(UpdateStep.Checking)
        work = viewModelScope.launch {
            try {
                val release = client.latest()
                val offer = UpdatePolicy.offer(release.version, BuildConfig.VERSION_NAME, prefs.getString("ignored", null), manual)
                if (offer) ui = UpdateUi(UpdateStep.Offer, release, automatic = !manual)
                else if (manual) ui = UpdateUi(UpdateStep.Current)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (manual) ui = UpdateUi(UpdateStep.Failed)
            }
        }
    }

    fun dismiss(ignore: Boolean = false) {
        if (ignore) prefs.edit().putString("ignored", ui?.release?.version).apply()
        work?.cancel()
        ui = null
    }

    fun download(release: UpdateRelease) {
        val loading = UpdateUi(UpdateStep.Download, release, total = release.bytes)
        ui = loading
        work = viewModelScope.launch {
            try {
                val file = client.download(release) { count, total ->
                    launch { ui = loading.copy(count = count, total = total) }
                }
                ui = UpdateUi(UpdateStep.Ready, release, file = file)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                ui = UpdateUi(UpdateStep.Retry, release)
            }
        }
    }

    fun install(context: Context) {
        val state = ui ?: return
        val file = state.file ?: return
        try {
            if (Build.VERSION.SDK_INT >= 26 && !context.packageManager.canRequestPackageInstalls()) {
                ui = state.copy(step = UpdateStep.Permission)
                return
            }
            check(file.isFile)
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
            context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
            ui = null
        } catch (_: Exception) {
            ui = state.copy(step = UpdateStep.InstallFailed)
        }
    }
}

@Composable
internal fun UpdateDialog(updates: AppUpdates, inLibrary: Boolean) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (updates.ui?.step == UpdateStep.Permission) updates.install(context)
    }
    val state = updates.ui ?: return
    if (state.automatic && !inLibrary) return
    val step = state.step
    val release = state.release
    if (step == UpdateStep.Ready) {
        LaunchedEffect(state) { lifecycle.withResumed { updates.install(context) } }
        return
    }
    fun open(intent: Intent, settings: Boolean = false) {
        try {
            if (settings) permission.launch(intent) else context.startActivity(intent)
        } catch (_: Exception) {
            Toast.makeText(context, R.string.update_no_handler, Toast.LENGTH_SHORT).show()
        }
    }
    AlertDialog(
        modifier = Modifier.testTag("app-update"),
        onDismissRequest = { updates.dismiss() },
        title = { Text(if (release == null) stringResource(R.string.update_check)
            else stringResource(R.string.update_title, release.version)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(stringResource(R.string.update_current, BuildConfig.VERSION_NAME), style = MaterialTheme.typography.labelLarge)
                when (step) {
                    UpdateStep.Checking -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    UpdateStep.Current -> Text(stringResource(R.string.update_latest))
                    UpdateStep.Failed -> Text(stringResource(R.string.update_failed))
                    UpdateStep.Offer -> Text(release!!.notes.ifBlank { stringResource(R.string.update_details) })
                    UpdateStep.Retry -> Text(stringResource(R.string.update_retry))
                    UpdateStep.Download -> {
                        val fraction = state.total?.takeIf { it > 0 }?.let { state.count.toFloat() / it }
                        if (fraction == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                        else LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
                        Text((fraction?.let { "${(it * 100).toInt()}%  ·  " } ?: "") +
                            "%.1f MB".format(state.count / 1048576.0))
                    }
                    UpdateStep.Permission -> Text(stringResource(R.string.update_permission))
                    UpdateStep.InstallFailed -> Text(stringResource(R.string.update_install_failed))
                    UpdateStep.Ready -> Unit
                }
                if (release != null && UpdatePolicy.isDev(BuildConfig.APPLICATION_ID))
                    Text(stringResource(R.string.update_dev), color = MaterialTheme.colorScheme.primary)
                TextButton(onClick = { open(Intent(Intent.ACTION_VIEW, Uri.parse(UpdatePolicy.LATEST))) }) {
                    Text(stringResource(R.string.update_browser))
                }
                if (step == UpdateStep.Offer) TextButton(onClick = { updates.dismiss(ignore = true) }) {
                    Text(stringResource(R.string.update_ignore))
                }
            }
        },
        confirmButton = {
            when (step) {
                UpdateStep.Offer, UpdateStep.Retry -> Button(onClick = { updates.download(release!!) }) {
                    Text(stringResource(if (UpdatePolicy.isDev(BuildConfig.APPLICATION_ID)) R.string.update_get
                        else R.string.update_now))
                }
                UpdateStep.Permission -> Button(onClick = {
                    open(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}")), true)
                }) { Text(stringResource(R.string.update_settings)) }
                UpdateStep.Failed, UpdateStep.InstallFailed -> Button(onClick = { updates.check() }) {
                    Text(stringResource(R.string.main_try_again))
                }
                else -> Unit
            }
        },
        dismissButton = {
            TextButton(onClick = { updates.dismiss() }) {
                Text(stringResource(when (step) {
                    UpdateStep.Offer -> R.string.update_later
                    UpdateStep.Download -> R.string.update_cancel
                    else -> R.string.main_close
                }))
            }
        }
    )
}
