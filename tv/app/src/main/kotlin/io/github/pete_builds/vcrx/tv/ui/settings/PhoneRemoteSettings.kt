package io.github.pete_builds.vcrx.tv.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import io.github.pete_builds.vcrx.net.ApiException
import io.github.pete_builds.vcrx.net.tvCode
import io.github.pete_builds.vcrx.net.tvDropCode
import io.github.pete_builds.vcrx.net.tvRemovePhone
import io.github.pete_builds.vcrx.remote.RemotePhone
import io.github.pete_builds.vcrx.remote.TvCode
import io.github.pete_builds.vcrx.tv.AppGraph
import io.github.pete_builds.vcrx.tv.ui.components.BrandDialog
import io.github.pete_builds.vcrx.tv.ui.components.BrandRow
import io.github.pete_builds.vcrx.tv.ui.components.Label
import io.github.pete_builds.vcrx.tv.ui.components.LoadingCursor
import io.github.pete_builds.vcrx.tv.ui.components.QrCode
import io.github.pete_builds.vcrx.tv.ui.graphViewModel
import io.github.pete_builds.vcrx.tv.ui.theme.Gray
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Shows a pairing code for as long as the page is open and the server can reach this TV. */
class PhoneRemoteViewModel(private val graph: AppGraph) : ViewModel() {
    val remote = graph.phoneRemote
    var code by mutableStateOf<TvCode?>(null)
        private set

    /** What just happened: a phone was paired, or a call was refused. */
    var said by mutableStateOf<String?>(null)
        private set

    /** The phone that [said] names as paired. */
    private var newest: Long? = null

    init {
        viewModelScope.launch {
            remote.phones.collect { list ->
                if (newest != null && list.none { it.id == newest }) {
                    newest = null
                    said = null
                }
            }
        }
        // A restarted server has forgotten the code, so a connection made again asks for a new one.
        viewModelScope.launch {
            remote.live.collectLatest { up ->
                code = null
                if (up) keepCode()
            }
        }
    }

    private suspend fun keepCode() {
        while (true) {
            try {
                val fresh = graph.api.tvCode()
                code = fresh
                val before = remote.phones.value
                val paired = withTimeoutOrNull((fresh.expiresIn - RENEW_S).coerceAtLeast(RENEW_S) * 1_000L) {
                    remote.phones.mapNotNull { newlyPaired(before, it) }.first()
                }
                if (paired != null) {
                    newest = paired.id
                    said = "${paired.name} can now control this TV."
                }
            } catch (e: ApiException) {
                code = null
                said = e.message
                delay(RETRY_MS)
            }
        }
    }

    fun remove(phone: RemotePhone) {
        newest = null
        viewModelScope.launch {
            said = try {
                graph.api.tvRemovePhone(phone.id)
                "${phone.name} was removed."
            } catch (e: ApiException) {
                e.message
            }
        }
    }

    override fun onCleared() {
        if (code == null) return
        graph.appScope.launch { try { graph.api.tvDropCode() } catch (_: ApiException) { } }
    }

    private companion object {
        const val RENEW_S = 15
        const val RETRY_MS = 30_000L
    }
}

/** The phone paired between two lists. One that pairs again keeps its id, and has spent the code too. */
internal fun newlyPaired(before: List<RemotePhone>, now: List<RemotePhone>): RemotePhone? =
    now.firstOrNull { phone -> before.none { it.id == phone.id && it.pairedAt == phone.pairedAt } }

@Composable
internal fun PhoneRemoteSettings() {
    val vm = graphViewModel { PhoneRemoteViewModel(it) }
    val on by vm.remote.on.collectAsState()
    val phones by vm.remote.phones.collectAsState()
    var removing by remember { mutableStateOf<RemotePhone?>(null) }
    Row(Modifier.fillMaxSize()) {
        SettingsPageFrame(SettingsPage.PhoneRemote.title, width = 540.dp) { first ->
            item(key = "on") {
                ToggleRow("Phone remote", on, "Lets paired phones and browsers control this TV while VCRX is open.", vm.remote::turn, first)
            }
            if (on) {
                item(key = "paired") { SectionLabel(if (phones.isEmpty()) "No phone is paired" else "Paired") }
                items(phones, key = { it.id }) { phone ->
                    SettingRow(phone.name, phone.user, "Press to remove it. It then needs a new code.", onClick = { removing = phone })
                }
            }
            vm.said?.let { item(key = "said") { Text(it, Modifier.padding(start = 16.dp, top = 16.dp), style = MaterialTheme.typography.bodyMedium) } }
        }
        if (on) Code(vm.code)
    }
    removing?.let { phone ->
        BrandDialog("Remove ${phone.name}?", onDismiss = { removing = null }) {
            BrandRow(onClick = { removing = null }) { Label("Keep it") }
            BrandRow(onClick = {
                vm.remove(phone)
                removing = null
            }) { Label("Remove") }
        }
    }
}

@Composable
private fun Code(code: TvCode?) {
    Column(Modifier.padding(top = 40.dp).width(340.dp), verticalArrangement = Arrangement.spacedBy(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        if (code == null) {
            LoadingCursor(Modifier.padding(top = 120.dp), "Waiting for the server")
            Text("Waiting for the server", style = MaterialTheme.typography.bodySmall, color = Gray)
            return@Column
        }
        QrCode(code.qrPng, "QR code to pair a phone")
        Text(code.code, style = MaterialTheme.typography.displaySmall)
        Text(
            "Scan this with a phone's camera, or open Phone remote in VCRX on the phone and type the code. Whoever does can then control this TV.",
            style = MaterialTheme.typography.bodySmall,
            color = Gray,
            textAlign = TextAlign.Center,
        )
    }
}
