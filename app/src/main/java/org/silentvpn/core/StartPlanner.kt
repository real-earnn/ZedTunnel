package org.silentvpn.core

import android.content.Context
import org.silentvpn.R
import org.silentvpn.SilentVpnApp
import org.silentvpn.data.assets.GeoAssetsRepository
import org.silentvpn.data.assets.GeoCodeReader
import org.silentvpn.domain.config.ConfigParser
import org.silentvpn.domain.config.Ikev2Profile
import org.silentvpn.domain.config.LocalPorts
import org.silentvpn.domain.config.LocalProxy
import org.silentvpn.domain.config.ProfileSource
import org.silentvpn.domain.config.RoutingMigration
import org.silentvpn.domain.config.ServerConfig
import org.silentvpn.domain.config.SlowDnsConfig
import org.silentvpn.domain.config.UnsupportedTransportException
import org.silentvpn.domain.config.VpnProfile
import org.silentvpn.domain.config.XrayJsonBuilder
import org.silentvpn.domain.config.autoSelectTuning
import org.silentvpn.domain.config.effectiveLocalProxyPort
import org.silentvpn.domain.config.engineRemoteDns
import org.silentvpn.domain.config.singBoxDeviceOptions
import org.silentvpn.domain.config.toBuildOptions
import org.silentvpn.domain.model.AppSettings
import org.silentvpn.domain.model.OutboundDomainResolve
import org.silentvpn.domain.model.RunMode
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class StartPlanner(context: Context) {
    private val appContext = context.applicationContext
    private val container get() = (appContext as SilentVpnApp).container
    private val configRepository get() = container.configRepository
    private val settingsRepository get() = container.settingsRepository

    sealed interface Plan {
        data class Start(
            val configJson: String,
            val remark: String,
            val kind: String,
            val socksPort: Int,
            val proxyOnly: Boolean,
            val engine: String,
            /** Payload shim the service must start before the engine (null = no payload). */
            val payloadShim: HttpPayloadShim.Spec? = null,
            /** SlowDNS tunnel the service must start before the engine (null = no SlowDNS). */
            val slowDns: SlowDnsConfig? = null,
        ) : Plan

        data class Ikev2(val remark: String, val profile: Ikev2Profile) : Plan

        data class Failure(val message: String) : Plan
    }

    fun planActive(allowProxyOnly: Boolean): Plan = plan(configRepository.activeProfile(), allowProxyOnly)

    fun plan(chosen: VpnProfile?, allowProxyOnly: Boolean = true): Plan {
        AutoSelect.clearPrepared()
        if (chosen == null) return Plan.Failure(appContext.getString(R.string.select_config_first))
        val profile = chosen.unsealed()
        profile.ikev2Settings()?.let { return Plan.Ikev2(profile.name, it) }
        val kind = engineKindOf(profile)
        // The entry server is the one whose TCP connection reaches the network: the profile's
        // own server, the first member of a proxy chain, or the outer (carrier) member of a
        // cross chain. Its payload / SlowDNS settings decide the loopback dialers below.
        // Auto-select has no single entry server, so payload/SlowDNS are not applied there.
        val entryServer = entryServerOf(profile)
        val slowDns = entryServer?.transport?.slowDns?.takeIf { it.isUsable }
        val payloadSpec = payloadSpecOf(entryServer, viaSlowDns = slowDns != null)
        val payloadShimPort = payloadSpec?.listenPort
        val dialerSocksPort = if (payloadSpec == null && slowDns != null) LocalPorts.SLOW_DNS else null
        val configJson = try {
            if (kind == VpnManager.KIND_CROSS_CHAIN) buildCrossChainWrapper(profile, payloadShimPort, dialerSocksPort)
            else engineConfigOf(profile, resolveServers = kind == VpnManager.KIND_XRAY, payloadShimPort = payloadShimPort, dialerSocksPort = dialerSocksPort)
        } catch (e: Exception) {
            return Plan.Failure(messageFor(e))
        }
        val settings = settingsRepository.settings.value

        val proxyOnly = allowProxyOnly && settings.runMode == RunMode.ProxyOnly &&
            (kind == VpnManager.KIND_XRAY || kind in PROXY_ENGINES)
        return Plan.Start(
            configJson = configJson,
            remark = if (profile.isAutoSelect) autoSelectRemark(profile) else profile.name,
            kind = kind,
            socksPort = settings.effectiveLocalProxyPort,
            proxyOnly = proxyOnly,
            engine = profile.engineLabel,
            payloadShim = payloadSpec,
            slowDns = slowDns,
        )
    }

    /**
     * The server whose transport carries the dial settings (payload / SlowDNS) for this
     * profile: the profile's own server, the first member of a proxy chain, or the outer
     * member of a cross chain (the inner dials through the outer's SOCKS, so the outer is
     * the one that reaches the network). Returns null for tunnel kinds and auto-select.
     */
    private fun entryServerOf(profile: VpnProfile, depth: Int = 0): ServerConfig? {
        if (depth > 2) return null
        if (profile.isCrossChain) {
            val outer = runCatching { configRepository.crossChainMembers(profile).second }.getOrNull()
                ?: return null
            return entryServerOf(outer.unsealed(), depth + 1)
        }
        if (profile.isProxyChain) {
            val firstId = profile.proxyChainSettings()?.firstOrNull() ?: return null
            return configRepository.profile(firstId)?.unsealed()?.linkServer
        }
        profile.sniSpoofSettings()?.let { spoof ->
            return runCatching { ConfigParser.parse(spoof.link) }.getOrNull()
        }
        return profile.linkServer
    }

    /**
     * Builds the payload shim spec for an entry server, or null when no payload applies.
     * UDP-based protocols and KCP transports cannot go through the TCP-only shim, so a
     * payload on one of those is ignored (the server dials directly, as before).
     */
    private fun payloadSpecOf(server: ServerConfig?, viaSlowDns: Boolean): HttpPayloadShim.Spec? {
        val s = server ?: return null
        val template = s.transport.payload?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (s.protocol.isUdpBased) return null
        if (s.transport.network.lowercase() in UDP_TRANSPORTS) return null
        val proxyHost = s.transport.payloadProxyHost?.trim().orEmpty()
        val proxyPort = if (proxyHost.isEmpty()) s.port
        else s.transport.payloadProxyPort?.takeIf { it in 1..65535 } ?: DEFAULT_PROXY_PORT
        return HttpPayloadShim.Spec(
            listenPort = LocalPorts.PAYLOAD_SHIM,
            proxyHost = proxyHost,
            proxyPort = proxyPort,
            payload = template,
            delayMs = s.transport.payloadDelayMs?.coerceIn(0, 60_000) ?: DEFAULT_PAYLOAD_DELAY_MS,
            upstreamSocksPort = if (viaSlowDns) LocalPorts.SLOW_DNS else null,
        )
    }

    private fun autoSelectRemark(profile: VpnProfile): String {
        val group = when (profile.autoSelectSettings()?.subscriptionId) {
            null -> appContext.getString(R.string.auto_group_all_short)
            "" -> appContext.getString(R.string.auto_group_manual_short)
            else -> profile.name
        }
        return appContext.getString(R.string.auto_notif_remark, group)
    }

    private fun messageFor(e: Exception): String = when (e) {
        is UnsupportedTransportException -> appContext.getString(R.string.transport_unsupported, e.transport)

        is org.silentvpn.crypto.ZsxLegacyException -> appContext.getString(R.string.zsx_legacy)
        is org.silentvpn.crypto.ZsxExpiredException -> appContext.getString(R.string.zsx_expired)

        is org.silentvpn.data.config.ProxyChainMemberMissingException ->
            appContext.getString(R.string.chain_member_missing, e.missing.joinToString(", "))

        is org.silentvpn.data.config.CrossChainUnsupportedException ->
            if (e.reason == org.silentvpn.data.config.CrossChainUnsupportedException.CARRIER) {
                appContext.getString(R.string.crosschain_bad_carrier, e.engine)
            } else {
                appContext.getString(R.string.crosschain_bad_dialer, e.engine)
            }

        is org.silentvpn.data.config.CrossChainUdpUnsupportedException ->
            appContext.getString(R.string.crosschain_udp_unsupported, e.protocol, e.carrier)
        is org.silentvpn.domain.config.UdpHopUnsupportedException ->
            appContext.getString(R.string.chain_udp_hop_unsupported, e.member, e.previous)
        is org.silentvpn.domain.config.ServerlessHopException -> appContext.getString(
            when (e.reason) {
                org.silentvpn.domain.config.ServerlessHopException.Reason.NotFirst -> R.string.chain_serverless_not_first
                org.silentvpn.domain.config.ServerlessHopException.Reason.NoServer -> R.string.chain_serverless_no_server
                org.silentvpn.domain.config.ServerlessHopException.Reason.NoDirectOutbound -> R.string.chain_serverless_no_direct
            },
        )
        is org.silentvpn.domain.config.AutoSelectNoMembersException ->
            appContext.getString(if (e.excluded > 0) R.string.auto_all_excluded else R.string.auto_no_members)
        else -> appContext.getString(R.string.config_invalid)
    }

    fun engineKindOf(profile: VpnProfile): String = when {
        profile.isCrossChain -> VpnManager.KIND_CROSS_CHAIN
        profile.psiphonSettings() != null -> VpnManager.KIND_PSIPHON
        profile.dnsTunnelSettings() != null -> VpnManager.KIND_DNS_TUNNEL
        profile.masterDnsSettings() != null -> VpnManager.KIND_MASTERDNS
        profile.openConnectSettings() != null -> VpnManager.KIND_OPENCONNECT
        profile.ikev2Settings() != null -> VpnManager.KIND_IKEV2
        profile.isTor -> VpnManager.KIND_TOR
        profile.sshSettings() != null -> VpnManager.KIND_SSH
        profile.sniSpoofSettings() != null -> VpnManager.KIND_SNISPOOF
        profile.isSingBoxConfig -> VpnManager.KIND_SINGBOX
        else -> VpnManager.KIND_XRAY
    }

    private fun engineConfigOf(
        profile: VpnProfile,
        carrier: Boolean = false,
        resolveServers: Boolean = false,
        payloadShimPort: Int? = null,
        dialerSocksPort: Int? = null,
    ): String {
        profile.sniSpoofSettings()?.let { sniSpoof ->
            val geoReady = GeoAssetsRepository(appContext).allPresent()
            val xray = profile.toXrayConfigJson(
                settingsRepository.settings.value.buildOptions(geoReady, carrier, payloadShimPort = payloadShimPort, dialerSocksPort = dialerSocksPort),
            )
            return org.json.JSONObject().apply {
                put("xray", org.json.JSONObject(xray))
                put("sni", org.json.JSONObject().apply {
                    put("fakeSni", sniSpoof.fakeSni)
                    put("cleanIp", sniSpoof.cleanIp)
                })
            }.toString()
        }
        if (profile.isTor) return "tor"
        (profile.source as? org.silentvpn.domain.config.ProfileSource.SingBoxConfig)?.let { src ->

            val s = settingsRepository.settings.value
            return org.silentvpn.domain.config.SingBoxConfigs.prepareForDevice(
                src.json,
                ipv6 = s.enableIpv6,
                device = s.singBoxDeviceOptions(),
            ).json
        }
        profile.sshSettings()?.let {
            return kotlinx.serialization.json.Json.encodeToString(
                org.silentvpn.domain.config.SshProfile.serializer(), it,
            )
        }
        profile.psiphonSettings()?.let { psiphon ->
            val dataDir = java.io.File(appContext.filesDir, "psiphon").apply { mkdirs() }
            return org.silentvpn.domain.config.PsiphonConfigBuilder.build(
                profile = psiphon,
                dataDirPath = dataDir.absolutePath,
                socksPort = freePort(LocalPorts.PSIPHON_SOCKS),
                httpPort = freePort(LocalPorts.PSIPHON_HTTP),
            )
        }
        profile.masterDnsSettings()?.let {
            return kotlinx.serialization.json.Json.encodeToString(
                org.silentvpn.domain.config.MasterDnsProfile.serializer(), it,
            )
        }
        profile.openConnectSettings()?.let {
            return kotlinx.serialization.json.Json.encodeToString(
                org.silentvpn.domain.config.OpenConnectProfile.serializer(), it,
            )
        }
        profile.ikev2Settings()?.let {
            return kotlinx.serialization.json.Json.encodeToString(
                org.silentvpn.domain.config.Ikev2Profile.serializer(), it,
            )
        }
        profile.dnsTunnelSettings()?.let { dnsTunnel ->
            val s = settingsRepository.settings.value
            var effective = dnsTunnel

            if (s.dnsGlobalResolverEnabled && s.dnsGlobalResolvers.isNotBlank()) {
                effective = effective.copy(resolvers = s.dnsGlobalResolvers)
            }

            val workers = when (s.dnsWorkerMode) {
                "two" -> 2; "three" -> 3; "five" -> 5; else -> 0
            }
            if (workers > 0) {
                effective = effective.copy(
                    resolverMode = org.silentvpn.domain.config.DnsTunnelProfile.MODE_ROUND_ROBIN,
                    rrSpreadCount = workers,
                )
            }
            return kotlinx.serialization.json.Json.encodeToString(
                org.silentvpn.domain.config.DnsTunnelProfile.serializer(), effective,
            )
        }
        val geoReady = GeoAssetsRepository(appContext).allPresent()
        val settings = settingsRepository.settings.value
        if (profile.isAutoSelect) {
            val build = configRepository.buildAutoSelectConfig(
                profile,
                settings.buildOptions(geoReady, carrier),
                settings.autoSelectTuning(),
            )
            AutoSelect.prepare(profile.id, build.memberProfiles)
            return build.json
        }
        val options = settings.buildOptions(geoReady, carrier, if (resolveServers) profile else null, payloadShimPort = payloadShimPort, dialerSocksPort = dialerSocksPort)

        return if (profile.proxyChainSettings() != null) {
            configRepository.buildChainConfig(profile, options)
        } else {
            profile.toXrayConfigJson(options)
        }
    }

    private val reserved = mutableSetOf<Int>()

    private fun freePort(preferred: Int): Int = LocalPortPicker.pick(preferred, reserved).also { reserved += it }

    private fun buildCrossChainWrapper(
        profile: VpnProfile,
        payloadShimPort: Int? = null,
        dialerSocksPort: Int? = null,
    ): String {
        val (inner, outer) = configRepository.crossChainMembers(profile)

        if (inner.isTor &&
            !org.silentvpn.core.tor.TorConfigBuilder.supportsUpstreamProxy(
                settingsRepository.settings.value,
            )
        ) {
            throw org.silentvpn.data.config.CrossChainUnsupportedException(
                org.silentvpn.data.config.CrossChainUnsupportedException.DIALER, inner.name,
            )
        }
        return org.json.JSONObject().apply {
            put("innerKind", engineKindOf(inner))
            put("inner", engineConfigOf(inner))
            put("outerKind", engineKindOf(outer))

            // The outer (carrier) member is the one that reaches the network, so the
            // payload / SlowDNS dialers belong on its config; the inner dials through the
            // carrier SOCKS, which the service attaches with withCarrierProxy.
            put("outer", engineConfigOf(outer, carrier = true, payloadShimPort = payloadShimPort, dialerSocksPort = dialerSocksPort))
        }.toString()
    }

    fun engineFront(enginePort: Int, onion: Boolean = false): String {
        val settings = settingsRepository.settings.value
        return XrayJsonBuilder.buildEngineFront(
            XrayJsonBuilder.EngineFront(enginePort, onion),
            LocalProxy.SOCKS_PORT,
            settings.buildOptions(GeoAssetsRepository(appContext).allPresent()),
            settings.engineRemoteDns(),
        )
    }

    private fun AppSettings.buildOptions(
        geoReady: Boolean,
        carrier: Boolean = false,
        resolveFor: VpnProfile? = null,
        payloadShimPort: Int? = null,
        dialerSocksPort: Int? = null,
    ): XrayJsonBuilder.BuildOptions {
        val rulesets = RoutingMigration.effectiveRulesets(this)
        val ruleOutbounds = configRepository.resolveRuleOutbounds(rulesets)
        val ruleGroups = if (carrier) emptyMap() else configRepository.resolveRuleGroups(rulesets, autoSelectExcludedCountries.toSet())
        val hosts = if (resolveFor != null && outboundDomainResolve != OutboundDomainResolve.DoNotResolve) {
            resolveServerHosts(physicalServersOf(resolveFor) + ruleOutbounds.values, preferIpv6)
        } else emptyMap()
        return toBuildOptions(
            geoAssetsAvailable = geoReady,
            geoCodes = if (geoReady) GeoCodeReader.readFor(GeoAssetsRepository(appContext).assetDir, rulesets) else null,
            carrier = carrier,
            ruleOutbounds = ruleOutbounds,
            ruleGroups = ruleGroups,
            resolvedServerHosts = hosts,
            networkType = NetworkKind.current(appContext),
            payloadShimPort = payloadShimPort,
            dialerSocksPort = dialerSocksPort,
        ).let { if (carrier) it.copy(lan = null, appendHttpProxy = false) else it }
    }

    private fun physicalServersOf(profile: VpnProfile): List<ServerConfig> {
        val server = when (profile.source) {
            is ProfileSource.ProxyChain -> profile.proxyChainSettings()?.firstOrNull()
                ?.let { configRepository.profile(it) }
                ?.linkServer
            else -> profile.linkServer
        }
        return listOfNotNull(server)
    }

    private fun resolveServerHosts(servers: Collection<ServerConfig>, preferIpv6: Boolean): Map<String, List<String>> {
        val hosts = servers.map { it.address.trim() }
            .filter { it.isNotEmpty() && !XrayJsonBuilder.isIpLiteral(it) }
            .distinct()
        if (hosts.isEmpty()) return emptyMap()
        val pool = Executors.newFixedThreadPool(hosts.size.coerceAtMost(4))
        return try {
            val pending = hosts.associateWith { host ->
                pool.submit(Callable { guardedLookup(host) })
            }
            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(RESOLVE_BUDGET_MS)
            pending.mapNotNull { (host, future) ->
                val left = (deadline - System.nanoTime()).coerceAtLeast(0)
                val addresses = runCatching { future.get(left, TimeUnit.NANOSECONDS) }.getOrNull()
                    ?: return@mapNotNull null
                orderAddresses(addresses, preferIpv6).takeIf { it.isNotEmpty() }?.let { host to it }
            }.toMap()
        } finally {
            pool.shutdownNow()
        }
    }

    private fun guardedLookup(host: String): List<InetAddress> {
        val found = InetAddress.getAllByName(host).toList()
        val clean = found.filterNot { org.silentvpn.domain.config.DnsGuard.isPoisoned(it.hostAddress.orEmpty()) }
        if (clean.isNotEmpty() || found.isEmpty()) return clean
        org.silentvpn.core.LogBus.append(
            "W/DNS: $host resolved to ${found.joinToString { it.hostAddress.orEmpty() }}, a filtering block page; asking DNS over HTTPS instead",
        )
        val real = kotlinx.coroutines.runBlocking { org.silentvpn.domain.config.DnsGuard.lookup(host) }
        if (real == null) {
            org.silentvpn.core.LogBus.append("W/DNS: no clean address for $host; the core resolves it on its own")
            return emptyList()
        }
        org.silentvpn.core.LogBus.append("I/DNS: $host is $real by DNS over HTTPS")
        return listOf(InetAddress.getByName(real))
    }

    private fun orderAddresses(addresses: List<InetAddress>, preferIpv6: Boolean): List<String> {
        val v4 = addresses.filterIsInstance<Inet4Address>().mapNotNull { it.hostAddress }
        if (!preferIpv6) return v4.distinct()
        val v6 = addresses.filterIsInstance<Inet6Address>().mapNotNull { it.hostAddress?.substringBefore('%') }
        return (v6 + v4).distinct()
    }

    companion object {
        private const val RESOLVE_BUDGET_MS = 2_500L

        private const val DEFAULT_PROXY_PORT = 8080
        private const val DEFAULT_PAYLOAD_DELAY_MS = 200
        private val UDP_TRANSPORTS = setOf("kcp", "mkcp")

        val PROXY_ENGINES = setOf(
            VpnManager.KIND_PSIPHON,
            VpnManager.KIND_DNS_TUNNEL,
            VpnManager.KIND_MASTERDNS,
            VpnManager.KIND_TOR,
            VpnManager.KIND_SSH,
        )
    }
}
