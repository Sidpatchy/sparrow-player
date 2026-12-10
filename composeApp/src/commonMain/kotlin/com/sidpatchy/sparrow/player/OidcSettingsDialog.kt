package com.sidpatchy.sparrow.player

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sidpatchy.sparrow.extensions.OidcSettings
import com.sidpatchy.sparrow.extensions.SparrowClient
import com.sidpatchy.sparrow.opensubsonic.OpenSubsonicClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun OidcSettingsDialog(client: OpenSubsonicClient, dismiss: () -> Unit) {
    val api = remember(client) { SparrowClient(client) }
    val scope = rememberCoroutineScope()
    var settings by remember { mutableStateOf<OidcSettings?>(null) }
    var secret by remember { mutableStateOf("") }
    var days by remember { mutableStateOf("30") }
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(client) {
        try {
            val value = api.oidcSettings()
            settings = value
            days = value.credentialLifetimeDays.toString()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message ?: "Unable to load authentication settings"
        }
    }
    SparrowAlertDialog(
        onDismissRequest = { if (!busy) dismiss() },
        title = { Text("OpenID Connect") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                settings?.let { value ->
                    PreferenceToggle("Enable OpenID Connect", value.enabled) {
                        settings = value.copy(enabled = it)
                    }
                    Text("A local administrator is required to change these settings. Sparrow validates the provider before applying changes.",
                        color = Muted, fontSize = 13.sp)
                    SparrowTextField("oidc-issuer", value.issuer, { settings = value.copy(issuer = it) },
                        "Issuer URL", kind = TextEntryKind.Url, enabled = !busy)
                    SparrowTextField("oidc-client-id", value.clientId, { settings = value.copy(clientId = it) },
                        "Client ID", kind = TextEntryKind.Literal, enabled = !busy)
                    SparrowTextField("oidc-client-secret", secret, { secret = it },
                        "Client secret", kind = TextEntryKind.Token, enabled = !busy,
                        supportingText = if (value.clientSecretConfigured) "Leave blank to retain the existing secret for this provider." else null)
                    SparrowTextField("oidc-redirect-uri", value.redirectUri, { settings = value.copy(redirectUri = it) },
                        "Redirect URI", kind = TextEntryKind.Url, enabled = !busy)
                    SparrowTextField("oidc-allowed-group", value.allowedGroup, { settings = value.copy(allowedGroup = it) },
                        "Allowed group", kind = TextEntryKind.Literal, enabled = !busy)
                    SparrowTextField("oidc-admin-group", value.adminGroup, { settings = value.copy(adminGroup = it) },
                        "Administrator group", kind = TextEntryKind.Literal, enabled = !busy)
                    SparrowTextField("oidc-credential-days", days, { days = it.filter(Char::isDigit).take(3) },
                        "Device credential lifetime (days)", kind = TextEntryKind.Number, enabled = !busy,
                        supportingText = "1–365 days")
                } ?: if (error.isEmpty()) CircularProgressIndicator() else Unit
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error, fontSize = 13.sp)
            }
        },
        confirmButton = {
            TextButton({
                val value = settings ?: return@TextButton
                busy = true
                scope.launch {
                    try {
                        val changes = mutableMapOf(
                            "enabled" to value.enabled.toString(),
                            "issuer" to value.issuer,
                            "clientId" to value.clientId,
                            "redirectUri" to value.redirectUri,
                            "allowedGroup" to value.allowedGroup,
                            "adminGroup" to value.adminGroup,
                            "credentialLifetimeDays" to days,
                        )
                        if (secret.isNotBlank()) changes["clientSecret"] = secret
                        api.setOidcSettings(changes)
                        dismiss()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        error = e.message ?: "Unable to apply authentication settings"
                    } finally {
                        busy = false
                    }
                }
            }, enabled = !busy && settings != null && (settings?.enabled == false || (days.toIntOrNull() ?: 0) in 1..365)) { Text("Save") }
        },
        dismissButton = { TextButton(dismiss, enabled = !busy) { Text("Cancel") } },
    )
}
