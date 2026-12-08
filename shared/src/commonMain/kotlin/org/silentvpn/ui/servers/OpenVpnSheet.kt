@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package org.silentvpn.ui.servers

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import org.silentvpn.domain.config.ConfigParser
import org.silentvpn.domain.config.DnsTunnelProfile
import org.silentvpn.domain.config.ProfileSource
import org.silentvpn.domain.config.Protocol
import org.silentvpn.domain.config.ServerConfig
import org.silentvpn.domain.config.ShareLink
import org.silentvpn.domain.config.SingBoxJson
import org.silentvpn.domain.config.SlowDnsConfig
import org.silentvpn.domain.config.TransportConfig
import org.silentvpn.domain.config.VpnProfile
import org.silentvpn.shared.resources.Res
import org.silentvpn.shared.resources.*
import org.silentvpn.ui.components.PickerField
import org.silentvpn.ui.components.SectionTitle
import org.silentvpn.ui.platform.appVerticalScroll

data class OpenVpnRemote(val host: String, val port: String, val network: String)

/**
 * Values the OpenVPN form edits. [preservedText] is the part of an imported .ovpn
 * the form does not model (embedded CA / client cert / key blocks, data-ciphers,
 * auth, remote-random): it is carried through untouched so editing never silently
 * drops a profile's TLS material. Profiles whose fragment holds anything else the
 * form cannot represent are not editable here — [openVpnInitialOf] returns null
 * for them and the caller falls back to the raw JSON editor.
 */
data class OpenVpnInitial(
    val name: String,
    val remotes: List<OpenVpnRemote>,
    val username: String,
    val password: String,
    val sni: String,
    val preservedText: String,
    val payload: String,
    val payloadProxyHost: String,
    val payloadProxyPort: String,
    val payloadDelay: String,
    val sdnsType: String,
    val sdnsDns: String,
    val sdnsNs: String,
    val sdnsKey: String,
)

private val OVPN_NETWORKS = listOf("udp" to "UDP", "tcp" to "TCP")

/** Endpoint keys the form can represent (directly, or via [OpenVpnInitial.preservedText]). */
private val EDITABLE_ENDPOINT_KEYS = setOf(
    "type", "tag", "server", "server_port", "servers", "network", "remote_random",
    "username", "password", "tls", "data_ciphers", "data_ciphers_fallback", "auth",
)

/** TLS keys the form can represent (directly, or via [OpenVpnInitial.preservedText]). */
private val EDITABLE_TLS_KEYS = setOf(
    "certificate", "client_certificate", "client_key", "server_name", "server_name_type",
)

fun openVpnInitialOf(profile: VpnProfile): OpenVpnInitial? {
    val source = profile.source as? ProfileSource.SingBox ?: return null
    val root = runCatching { Json.parseToJsonElement(source.json) as? JsonObject }.getOrNull()
        ?: return null
    val endpoints = (root["endpoints"] as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
    val endpoint = endpoints.firstOrNull() ?: return null
    if (endpoint["type"]?.jsonPrimitive?.contentOrNull != SingBoxJson.OPENVPN_TYPE) return null
    if (!endpoint.keys.all { it in EDITABLE_ENDPOINT_KEYS }) return null
    if ((endpoint["mode"]?.jsonPrimitive?.contentOrNull ?: "tls") != "tls") return null
    val tls = (endpoint["tls"] as? JsonObject) ?: JsonObject(emptyMap())
    if (!tls.keys.all { it in EDITABLE_TLS_KEYS }) return null

    val remotes = mutableListOf<OpenVpnRemote>()
    val servers = endpoint["servers"] as? JsonArray
    if (servers != null) {
        servers.forEach { element ->
            val obj = element as? JsonObject ?: return null
            val host = obj["server"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: return null
            val port = (obj["server_port"] as? JsonPrimitive)?.contentOrNull ?: return null
            val net = obj["network"]?.jsonPrimitive?.contentOrNull
                ?: endpoint["network"]?.jsonPrimitive?.contentOrNull ?: "udp"
            remotes += OpenVpnRemote(host, port, net)
        }
    } else {
        val host = endpoint["server"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: return null
        val port = (endpoint["server_port"] as? JsonPrimitive)?.contentOrNull ?: return null
        val net = endpoint["network"]?.jsonPrimitive?.contentOrNull ?: "udp"
        remotes += OpenVpnRemote(host, port, net)
    }
    if (remotes.isEmpty() || remotes.any { it.network !in setOf("udp", "tcp") }) return null
    // One proto picker for all remotes: mixed-network profiles stay in the JSON editor.
    if (remotes.map { it.network }.distinct().size != 1) return null

    val preserved = StringBuilder()
    fun block(name: String, lines: List<String>) {
        preserved.append("<$name>\n")
        lines.forEach { preserved.append(it).append('\n') }
        preserved.append("</$name>\n")
    }
    (tls["certificate"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
        ?.takeIf { it.isNotEmpty() }?.let { block("ca", it) }
    (tls["client_certificate"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
        ?.takeIf { it.isNotEmpty() }?.let { block("cert", it) }
    (tls["client_key"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
        ?.takeIf { it.isNotEmpty() }?.let { block("key", it) }
    (endpoint["data_ciphers"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
        ?.takeIf { it.isNotEmpty() }?.let { preserved.append("data-ciphers ").append(it.joinToString(":")).append('\n') }
    endpoint["data_ciphers_fallback"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }?.let {
        preserved.append("cipher ").append(it).append('\n')
    }
    endpoint["auth"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }?.let {
        preserved.append("auth ").append(it).append('\n')
    }
    if ((endpoint["remote_random"] as? JsonPrimitive)?.contentOrNull == "true") {
        preserved.append("remote-random\n")
    }

    val dial = profile.standardLink?.let { runCatching { ConfigParser.parse(it) }.getOrNull() }
    val transport = dial?.transport
    return OpenVpnInitial(
        name = profile.name,
        remotes = remotes,
        username = endpoint["username"]?.jsonPrimitive?.contentOrNull.orEmpty(),
        password = endpoint["password"]?.jsonPrimitive?.contentOrNull.orEmpty(),
        sni = tls["server_name"]?.jsonPrimitive?.contentOrNull.orEmpty(),
        preservedText = preserved.toString().trimEnd(),
        payload = transport?.payload.orEmpty(),
        payloadProxyHost = transport?.payloadProxyHost.orEmpty(),
        payloadProxyPort = transport?.payloadProxyPort?.toString().orEmpty(),
        payloadDelay = transport?.payloadDelayMs?.toString() ?: "200",
        sdnsType = transport?.slowDns?.engine ?: DnsTunnelProfile.ENGINE_DNSTT,
        sdnsDns = transport?.slowDns?.dns.orEmpty(),
        sdnsNs = transport?.slowDns?.ns.orEmpty(),
        sdnsKey = transport?.slowDns?.publicKey.orEmpty(),
    )
}

/**
 * Builds the .ovpn text the form saves, plus the dial link that carries the Method
 * settings to the engine. The dial link is a minimal VLESS link mirroring the first
 * remote: [VpnProfile.linkServer] parses it back into a [ServerConfig] whose
 * transport carries the payload / SlowDNS fields, which [StartPlanner] reads to
 * start the shim / DNS tunnel. It is internal storage only — sharing still uses
 * the fragment JSON (see [VpnProfile.rawPayload]) and the stored fragment is never
 * rebuilt from it (the link has no `core=singbox` marker, so `freshSingBoxFragment`
 * keeps the stored fragment).
 */
fun buildOvpnText(
    remotes: List<OpenVpnRemote>,
    username: String,
    password: String,
    sni: String,
    preservedText: String,
): String = buildString {
    append("client\n")
    append("dev tun\n")
    append("proto ").append(remotes.firstOrNull()?.network ?: "udp").append('\n')
    remotes.forEach { append("remote ").append(it.host.removeSurrounding("[", "]")).append(' ').append(it.port).append('\n') }
    if (username.isNotBlank() || password.isNotBlank()) append("auth-user-pass\n")
    if (sni.isNotBlank()) append("verify-x509-name ").append(sni).append('\n')
    if (preservedText.isNotBlank()) append(preservedText.trim()).append('\n')
}.trimEnd()

/** The dial link, or null when no Method is on (the profile then stores no link, as before). */
fun buildOvpnDialLink(
    name: String,
    remotes: List<OpenVpnRemote>,
    transport: TransportConfig,
): String? {
    if (transport.payload.isNullOrBlank() && transport.slowDns?.isUsable != true) return null
    val first = remotes.firstOrNull() ?: return null
    val port = first.port.toIntOrNull() ?: return null
    // The UUID is a dummy: the link is never dialed as VLESS, it only carries the
    // transport's payload / SlowDNS fields for the planner to read.
    val server = ServerConfig(
        protocol = Protocol.VLESS,
        remark = name,
        address = first.host,
        port = port,
        userId = "00000000-0000-0000-0000-000000000000",
        encryption = "none",
        transport = transport.copy(network = "tcp"),
    )
    return ShareLink.build(server)
}

@Composable
fun OpenVpnSheet(
    initial: OpenVpnInitial? = null,
    onDismiss: () -> Unit,
    onSave: (name: String, text: String, username: String, password: String, dialLink: String?) -> Unit,
) {
    var name by remember { mutableStateOf(initial?.name ?: "") }
    val remotes = remember {
        mutableStateListOf<OpenVpnRemote>().apply {
            if (initial != null) addAll(initial.remotes)
            else add(OpenVpnRemote("", "1194", "udp"))
        }
    }
    var proto by remember {
        mutableStateOf(initial?.remotes?.firstOrNull()?.network?.takeIf { it == "tcp" } ?: "udp")
    }
    var username by remember { mutableStateOf(initial?.username ?: "") }
    var password by remember { mutableStateOf(initial?.password ?: "") }
    var sni by remember { mutableStateOf(initial?.sni ?: "") }

    // Method chips, derived from the stored values so existing profiles keep working.
    // Payload and SlowDNS ride the sing-box detour, which only exists for TCP
    // endpoints (the shim has no UDP ASSOCIATE), so those chips only appear for
    // TCP. TLS is native SNI (verify-x509-name) and applies to both.
    var payloadOn by remember { mutableStateOf(initial?.payload?.isNotBlank() == true) }
    var tlsOn by remember { mutableStateOf(initial?.sni?.isNotBlank() == true) }
    var slowDnsOn by remember { mutableStateOf(initial?.let { it.sdnsNs.isNotBlank() && it.sdnsKey.isNotBlank() } == true) }
    var payload by remember { mutableStateOf(initial?.payload ?: "") }
    var payloadProxyHost by remember { mutableStateOf(initial?.payloadProxyHost ?: "") }
    var payloadProxyPort by remember { mutableStateOf(initial?.payloadProxyPort ?: "") }
    var payloadDelay by remember { mutableStateOf(initial?.payloadDelay ?: "200") }
    var sdnsType by remember { mutableStateOf(initial?.sdnsType ?: DnsTunnelProfile.ENGINE_DNSTT) }
    var sdnsDns by remember { mutableStateOf(initial?.sdnsDns ?: "") }
    var sdnsNs by remember { mutableStateOf(initial?.sdnsNs ?: "") }
    var sdnsKey by remember { mutableStateOf(initial?.sdnsKey ?: "") }
    val preservedText = initial?.preservedText ?: ""

    val tcp = proto == "tcp"
    val effPayload = if (payloadOn && tcp) payload.trim().takeIf { it.isNotEmpty() } else null
    val effPayloadProxyHost =
        if (effPayload != null) payloadProxyHost.trim().takeIf { it.isNotEmpty() } else null
    val effPayloadProxyPort =
        if (effPayload != null && effPayloadProxyHost != null) {
            payloadProxyPort.toIntOrNull()?.takeIf { it in 1..65535 }
        } else {
            null
        }
    val effPayloadDelay =
        if (effPayload != null) payloadDelay.toIntOrNull()?.coerceIn(0, 60_000) else null
    val effSlowDns = if (slowDnsOn && tcp) {
        SlowDnsConfig(type = sdnsType, dns = sdnsDns.trim(), ns = sdnsNs.trim(), publicKey = sdnsKey.trim())
    } else {
        null
    }
    val effSni = if (tlsOn) sni.trim() else ""
    val effRemotes = remotes.map { it.copy(network = proto) }
    val remotesValid = effRemotes.isNotEmpty() && effRemotes.all {
        it.host.isNotBlank() && (it.port.toIntOrNull() ?: -1) in 1..65535
    }
    val payloadOk = !payloadOn || !tcp || payload.isNotBlank()
    val slowDnsOk = !slowDnsOn || !tcp || (sdnsNs.isNotBlank() && sdnsKey.isNotBlank())

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded)),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .appVerticalScroll(rememberScrollState())
                .imePadding()
                .padding(start = 20.dp, end = 20.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                stringResource(if (initial != null) Res.string.ovpn_edit_title else Res.string.ovpn_add_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
            )

            // Method chips (multi-select): each selected method's section appears below.
            SectionTitle(stringResource(Res.string.v2ray_method))
            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (tcp) {
                    FilterChip(
                        selected = payloadOn,
                        onClick = { payloadOn = !payloadOn },
                        label = { Text(stringResource(Res.string.ssh_method_payload)) },
                    )
                }
                FilterChip(
                    selected = tlsOn,
                    onClick = { tlsOn = !tlsOn },
                    label = { Text(stringResource(Res.string.ssh_method_tls)) },
                )
                if (tcp) {
                    FilterChip(
                        selected = slowDnsOn,
                        onClick = { slowDnsOn = !slowDnsOn },
                        label = { Text(stringResource(Res.string.v2ray_method_slowdns)) },
                    )
                }
            }

            if (payloadOn && tcp) {
                SectionTitle(stringResource(Res.string.v2ray_section_payload))
                OutlinedTextField(
                    value = payload,
                    onValueChange = { payload = it },
                    label = { Text(stringResource(Res.string.v2ray_payload)) },
                    minLines = 3,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    stringResource(Res.string.v2ray_payload_tags),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                F(payloadProxyHost, Res.string.v2ray_payload_proxy) { payloadProxyHost = it }
                Text(
                    stringResource(Res.string.v2ray_payload_proxy_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                F(payloadProxyPort, Res.string.ssh_proxy_port, numeric = true) { payloadProxyPort = it }
                F(payloadDelay, Res.string.ssh_payload_delay, numeric = true) { payloadDelay = it }
                if (payload.isBlank()) {
                    Text(
                        stringResource(Res.string.v2ray_payload_required),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }

            if (tlsOn) {
                SectionTitle(stringResource(Res.string.ssh_section_tls))
                F(sni, Res.string.ovpn_sni) { sni = it }
                Text(
                    stringResource(Res.string.ovpn_sni_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (slowDnsOn && tcp) {
                SectionTitle(stringResource(Res.string.v2ray_section_slowdns))
                PickerField(
                    label = stringResource(Res.string.dns_tunnel_engine),
                    options = listOf(
                        DnsTunnelProfile.ENGINE_DNSTT to "DNSTT",
                        DnsTunnelProfile.ENGINE_VAYDNS to "VayDNS",
                    ),
                    selected = sdnsType,
                    onSelect = { sdnsType = it },
                )
                F(sdnsDns, Res.string.dns_tunnel_resolver) { sdnsDns = it }
                F(sdnsNs, Res.string.dns_tunnel_domain) { sdnsNs = it }
                F(sdnsKey, Res.string.dns_tunnel_pubkey) { sdnsKey = it }
                Text(
                    stringResource(Res.string.v2ray_slowdns_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (sdnsNs.isBlank() || sdnsKey.isBlank()) {
                    Text(
                        stringResource(Res.string.v2ray_slowdns_required),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }

            // Connection section: remotes (add more with +) and the transport proto.
            SectionTitle(stringResource(Res.string.ovpn_section_connection))
            PickerField(
                label = stringResource(Res.string.ovpn_proto),
                options = OVPN_NETWORKS,
                selected = proto,
                onSelect = { proto = it },
            )
            remotes.forEachIndexed { index, remote ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = if (remote.host.isBlank() && remote.port == "1194") "" else "${remote.host}:${remote.port}",
                        onValueChange = { text ->
                            val (host, port) = parseHostPort(text)
                            remotes[index] = remote.copy(host = host, port = port)
                        },
                        label = { Text(stringResource(Res.string.ovpn_remote)) },
                        placeholder = { Text("vpn.example.com:1194") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text),
                        modifier = Modifier.weight(1f),
                    )
                    if (remotes.size > 1) {
                        IconButton(onClick = { remotes.removeAt(index) }) {
                            Icon(
                                painterResource(Res.drawable.ic_delete),
                                contentDescription = stringResource(Res.string.action_delete),
                            )
                        }
                    }
                }
            }
            Text(
                stringResource(Res.string.ovpn_remote_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row {
                androidx.compose.material3.TextButton(
                    onClick = { remotes.add(OpenVpnRemote("", "1194", proto)) },
                ) {
                    Icon(
                        painterResource(Res.drawable.ic_add),
                        contentDescription = null,
                    )
                    Text(stringResource(Res.string.ovpn_add_remote))
                }
            }
            if (!remotesValid) {
                Text(
                    stringResource(Res.string.ovpn_no_remote),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }

            // Account section — always visible.
            SectionTitle(stringResource(Res.string.ssh_section_account))
            F(name, Res.string.manual_remark) { name = it }
            F(username, Res.string.manual_username) { username = it }
            F(password, Res.string.manual_password) { password = it }

            Button(
                onClick = {
                    val transport = TransportConfig(
                        network = "tcp",
                        payload = effPayload,
                        payloadProxyHost = effPayloadProxyHost,
                        payloadProxyPort = effPayloadProxyPort,
                        payloadDelayMs = effPayloadDelay,
                        slowDns = effSlowDns,
                    )
                    val text = buildOvpnText(
                        remotes = effRemotes,
                        username = username.trim(),
                        password = password,
                        sni = effSni,
                        preservedText = preservedText,
                    )
                    onSave(
                        name.trim(),
                        text,
                        username.trim(),
                        password,
                        buildOvpnDialLink(name.trim(), effRemotes, transport),
                    )
                },
                enabled = remotesValid && payloadOk && slowDnsOk,
                shape = RoundedCornerShape(18.dp),
                modifier = Modifier.fillMaxWidth().height(54.dp),
            ) { Text(stringResource(Res.string.action_save), fontWeight = FontWeight.SemiBold) }
        }
    }
}

/** Splits a host:port field, understanding [IPv6]:port as well as bare hostnames. */
private fun parseHostPort(text: String): Pair<String, String> {
    val t = text.trim()
    if (t.startsWith("[")) {
        val close = t.indexOf(']')
        if (close < 0) return t to "1194"
        val host = t.substring(0, close + 1)
        val port = t.substring(close + 1).removePrefix(":").filter(Char::isDigit).take(5)
        return host to port.ifBlank { "1194" }
    }
    val lastColon = t.lastIndexOf(':')
    if (lastColon < 0) return t to "1194"
    val after = t.substring(lastColon + 1)
    return if (after.isNotEmpty() && after.all(Char::isDigit)) {
        t.substring(0, lastColon) to after
    } else {
        t to "1194"
    }
}

@Composable
private fun F(
    value: String,
    labelRes: StringResource,
    numeric: Boolean = false,
    onChange: (String) -> Unit,
) {
    OutlinedTextField(
        value = value,
        onValueChange = { onChange(if (numeric) it.filter(Char::isDigit) else it) },
        label = { Text(stringResource(labelRes)) },
        singleLine = true,
        keyboardOptions = if (numeric) KeyboardOptions(keyboardType = KeyboardType.Number)
        else KeyboardOptions.Default,
        modifier = Modifier.fillMaxWidth(),
    )
}
