package com.metriowl.app

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import com.metriowl.core.*
import com.metriowl.designsystem.*
import kotlinx.coroutines.*
import org.json.JSONObject

import android.app.Application
import androidx.compose.ui.platform.LocalUriHandler

object Vendor {
    const val available = false
    fun start(application: Application) = Unit
    fun opened() = Unit

    @Composable fun Feedback() {
        val browser = LocalUriHandler.current
        Page(tr("Help & feedback", "Hilfe und Feedback")) {
            Text(tr("This build has no manufacturer chat. Visit MetriOwl for help.",
                "Dieser Build hat keinen Hersteller-Chat. Hilfe findest du bei MetriOwl."))
            OutlinedButton({ browser.openUri("https://metriowl.com") }) { Text("MetriOwl") }
        }
    }
}
