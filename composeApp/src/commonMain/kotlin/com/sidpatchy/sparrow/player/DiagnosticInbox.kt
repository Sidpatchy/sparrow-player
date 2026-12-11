package com.sidpatchy.sparrow.player

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sidpatchy.sparrow.extensions.DiagnosticReport
import com.sidpatchy.sparrow.extensions.DiagnosticsClient
import com.sidpatchy.sparrow.opensubsonic.OpenSubsonicClient
import com.sidpatchy.sparrow.sparrow_player.generated.resources.*
import kotlin.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private fun reasonLabel(reason: String) = when (reason) {
    "buffering" -> "Playback buffering"
    "request" -> "Request failure"
    "cache" -> "Cache transfer failure"
    "playback" -> "Playback error"
    "exception" -> "Player exception"
    "manual" -> "Manual report"
    else -> "Diagnostic report"
}

@Composable
internal fun DiagnosticInbox(client: OpenSubsonicClient) {
    val api = remember(client) { DiagnosticsClient(client) }
    val scope = rememberCoroutineScope()
    var reports by remember(client) { mutableStateOf<List<DiagnosticReport>>(emptyList()) }
    var selected by remember(client) { mutableStateOf<DiagnosticReport?>(null) }
    var busy by remember(client) { mutableStateOf(true) }
    var more by remember(client) { mutableStateOf(false) }
    var issue by remember(client) { mutableStateOf("") }
    var revision by remember(client) { mutableIntStateOf(0) }
    LaunchedEffect(client, revision) {
        busy = true
        issue = ""
        try {
            reports = api.reports(50)
            more = reports.size == 50
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            issue = "Couldn't load diagnostic reports."
        } finally {
            busy = false
        }
    }
    val detail = selected
    if (detail != null) {
        FlatButton("Back to reports", { selected = null; issue = "" })
        SettingsHeading(reasonLabel(detail.reason), "${detail.platform} · ${detail.build} · ${detail.route}")
        SettingsGroup("REPORT DETAILS") {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Account: ${detail.listener}", fontWeight = FontWeight.Medium)
                Text("Device: ${detail.device}", color = Muted, fontSize = 13.sp)
                Text("Occurred: ${Instant.fromEpochMilliseconds(detail.occurredAt)} UTC", color = Muted, fontSize = 13.sp)
                Text("Received: ${Instant.fromEpochMilliseconds(detail.receivedAt)} UTC", color = Muted, fontSize = 13.sp)
                Text("Report ID: ${detail.id}", color = Muted, fontSize = 13.sp)
            }
        }
        val clipboard = LocalClipboardManager.current
        val webCopy = LocalDebugLogCopy.current
        var copied by remember(detail.id) { mutableStateOf(false) }
        FlatButton(if (copied) "Copied to clipboard" else "Copy report", {
            val text = detail.lines.joinToString("\n")
            scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                copied = if (webCopy != null) webCopy(text) else runCatching {
                    clipboard.setText(AnnotatedString(text))
                }.isSuccess
            }
        }, Modifier.fillMaxWidth(), primary = true)
        SettingsGroup("TIMELINE") {
            SelectionContainer {
                Text(detail.lines.joinToString("\n\n"), Modifier.padding(14.dp),
                    fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 17.sp)
            }
        }
    } else {
        SettingsHeading("Player reports", "Reports from devices that opted in. Up to 256 recent reports are retained for 14 days.")
        FlatButton("Refresh reports", { revision++ }, Modifier.fillMaxWidth(), enabled = !busy)
        if (issue.isNotBlank()) SettingsDescription(issue)
        if (busy && reports.isEmpty()) SettingsDescription("Loading reports…")
        else if (reports.isEmpty()) SettingsDescription("No diagnostic reports have been received.")
        else SettingsGroup("RECENT REPORTS") {
            reports.forEachIndexed { index, report ->
                if (index > 0) SettingsDivider()
                SettingsRow(reasonLabel(report.reason), "${report.platform} · ${report.build} · ${report.route}",
                    Res.drawable.ic_tune, {
                        if (!busy) {
                            busy = true
                            scope.launch {
                                try {
                                    selected = api.report(report.id)
                                    issue = ""
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (_: Exception) {
                                    issue = "Couldn't open this report."
                                } finally {
                                    busy = false
                                }
                            }
                        }
                    }, detail = "${report.listener} · ${Instant.fromEpochMilliseconds(report.occurredAt)} UTC")
            }
            if (more) FlatButton("Load more", {
                busy = true
                scope.launch {
                    try {
                        val page = api.reports(50, reports.size)
                        reports = (reports + page).distinctBy { it.id }
                        more = page.size == 50 && reports.size < 256
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        issue = "Couldn't load more reports."
                    } finally {
                        busy = false
                    }
                }
            }, Modifier.fillMaxWidth().padding(12.dp), enabled = !busy)
        }
    }
}
