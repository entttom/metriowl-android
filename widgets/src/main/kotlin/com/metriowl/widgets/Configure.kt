package com.metriowl.widgets

import android.app.KeyguardManager
import android.appwidget.AppWidgetManager
import android.content.Intent
import android.hardware.biometrics.BiometricManager.Authenticators.*
import android.hardware.biometrics.BiometricPrompt
import android.os.Bundle
import android.os.CancellationSignal
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.lifecycle.lifecycleScope
import com.metriowl.core.*
import com.metriowl.designsystem.*
import kotlinx.coroutines.launch

internal suspend fun appOptions(read: suspend (Call) -> Snapshot?): Map<String, String> {
    val result = linkedMapOf<String, String>()
    val seen = mutableSetOf<String>()
    var cursor = ""
    do {
        val page = read(Call(Op.apps_app_list, args = mapOf("enabled" to "true", "limit" to "100", "cursor" to cursor))) ?: break
        for (row in page.rows) {
            val id = row.safeId("id").ifBlank { row.safeId("appId") }
            if (id.isNotBlank()) result[id] = row.str("name").ifBlank { id }
        }
        cursor = page.cursor
    } while (cursor.isNotBlank() && seen.add(cursor))
    return result
}

internal suspend fun cachedAppName(api: Client, account: Account, app: String): String {
    val label = try { appOptions { api.cached(account, it) }[app] } catch (_: Failure) { null }
    return label ?: tr("One app", "Eine App")
}

class Configure : ComponentActivity() {
    private val prompt = CancellationSignal()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setResult(RESULT_CANCELED)
        val id = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        if (AppWidgetManager.getInstance(this).getAppWidgetInfo(id)?.provider?.packageName != packageName) {
            finish()
            return
        }
        val api = Client.get(this)
        lifecycleScope.launch {
            api.start()
            if (api.lock.value >= 0 && api.state.value != null) {
                window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                BiometricPrompt.Builder(this@Configure).setTitle(tr("Unlock MetriOwl", "MetriOwl entsperren"))
                    .setAllowedAuthenticators(BIOMETRIC_STRONG or DEVICE_CREDENTIAL).build()
                    .authenticate(prompt, mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
                        override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) { choose(api, id) }
                        override fun onAuthenticationError(errorCode: Int, errString: CharSequence) { finish() }
                    })
            } else choose(api, id)
        }
    }

    override fun onDestroy() {
        prompt.cancel()
        super.onDestroy()
    }

    private fun choose(api: Client, id: Int) {
        val owner = api.state.value?.key
        setContent {
            val a by api.state.collectAsState()
            val active = a?.takeIf { it.key == owner }
            var rows by remember(active) { mutableStateOf<Map<String, String>?>(null) }
            var failed by remember(active) { mutableStateOf(false) }
            var attempt by remember { mutableIntStateOf(0) }
            LaunchedEffect(active, attempt) {
                if (active == null) return@LaunchedEffect
                if (!active.can("apps:read")) { rows = emptyMap(); return@LaunchedEffect }
                failed = false
                try { rows = appOptions { api.read(active, it) } }
                catch (_: Failure) { failed = true }
            }
            OwlTheme(api.theme.value) {
                Page(tr("Widget scope", "Widget auswählen")) {
                    if (active == null) { Text(tr("Sign in first.", "Zuerst anmelden.")); return@Page }
                    if (failed) {
                        Text(tr("Could not load apps.", "Apps konnten nicht geladen werden."))
                        TextButton({ attempt++ }) { Text(tr("Retry", "Erneut versuchen")) }
                    } else if (rows == null) LinearProgressIndicator()
                    val choices = mapOf("" to tr("All apps", "Alle Apps")) + rows.orEmpty()
                    choices.forEach { (key, name) ->
                        TextButton({
                            lifecycleScope.launch {
                                if (api.state.value != active || getSystemService(KeyguardManager::class.java).isDeviceLocked) {
                                    finish()
                                    return@launch
                                }
                                val option = pref(active, id)
                                api.store.setOption(option, key)
                                api.store.setOption("$option:error", "")
                                api.store.setOption("$option:blocked", "")
                                // Reconfiguration is not guaranteed to send an onUpdate.
                                refreshWidgets(applicationContext, fetch = false)
                                widgetsChanged?.invoke(applicationContext)
                                setResult(RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id))
                                finish()
                            }
                        }) { Text(name) }
                    }
                }
            }
        }
    }
}
