package org.silentvpn.domain.config

import org.silentvpn.domain.model.AppSettings
import org.silentvpn.domain.model.RoutingMode
import org.silentvpn.domain.model.VpnBypassLan

fun AppSettings.toBuildOptions(
    geoAssetsAvailable: Boolean = false,

    geoCodes: GeoCodes? = null,

    ruleOutbounds: Map<String, ServerConfig> = emptyMap(),

    ruleGroups: Map<String, RuleGroup> = emptyMap(),

    carrier: Boolean = false,

    resolvedServerHosts: Map<String, List<String>> = emptyMap(),

    networkType: String? = null,

    /** Loopback SOCKS port of the HTTP payload shim (see XrayJsonBuilder.BuildOptions). */
    payloadShimPort: Int? = null,

    /** Loopback SOCKS port the entry outbound dials through (SlowDNS tunnel). */
    dialerSocksPort: Int? = null,
): XrayJsonBuilder.BuildOptions = XrayJsonBuilder.BuildOptions(
    singBox = singBoxTuning(),
    logLevel = logLevel.value,
    domainStrategy = domainStrategy.value,
    sniffing = sniffingEnabled,
    carrier = carrier,
    routeOnly = routeOnly,
    bypassLan = routingMode == RoutingMode.BypassLan || routingMode == RoutingMode.BypassLanAndIran,
    bypassIran = routingMode == RoutingMode.BypassIran || routingMode == RoutingMode.BypassLanAndIran,
    blockAds = blockAds,
    geoAssetsAvailable = geoAssetsAvailable,
    geoCodes = geoCodes,
    customProxyRules = customProxyRules.toRuleList(),
    customDirectRules = customDirectRules.toRuleList(),
    customBlockRules = customBlockRules.toRuleList(),

    rulesets = RoutingMigration.effectiveRulesets(this),
    networkType = networkType,
    ruleOutbounds = ruleOutbounds,
    ruleGroups = ruleGroups,
    ruleGroupTuning = autoSelectTuning(),
    remoteDns = remoteDns,
    directDns = directDns,
    muxEnabled = muxEnabled,
    muxConcurrency = muxConcurrency,
    fragmentEnabled = fragmentEnabled,
    fragmentPackets = fragmentPackets.value,
    fragmentLength = fragmentLength,
    fragmentInterval = fragmentInterval,
    fragmentMaxSplit = fragmentMaxSplit,
    lan = lanShare(),
    appendHttpProxy = appendHttpProxy,
    dnsHosts = dnsHosts,
    preferIpv6 = preferIpv6,
    muxXudpConcurrency = muxXudpConcurrency,
    muxXudpQuic = muxXudpQuic.value,
    localDns = localDnsEnabled,
    fakeDns = localDnsEnabled && fakeDnsEnabled,
    outboundDomainResolve = outboundDomainResolve.value,
    resolvedServerHosts = resolvedServerHosts,
    useSystemCa = useSystemCa,
    payloadShimPort = payloadShimPort,
    dialerSocksPort = dialerSocksPort,
)

val AppSettings.effectiveLanSocksPort: Int get() = LocalPorts.lanSocksPort(socksPort)

val AppSettings.effectiveLocalProxyPort: Int
    get() = LocalPorts.localProxyPort(localProxyPort).takeIf { it != effectiveLanSocksPort && it + 1 != effectiveLanSocksPort }
        ?: LocalPorts.XRAY_SOCKS

fun AppSettings.engineRemoteDns(): String =
    remoteDnsPrimary.trim().takeIf { remoteDnsMode == "custom" && it.isNotEmpty() } ?: XrayJsonBuilder.ENGINE_REMOTE_DNS

private fun AppSettings.lanShare(): XrayJsonBuilder.LanShare? =
    if (!proxySharing) null
    else XrayJsonBuilder.LanShare(
        port = effectiveLanSocksPort,
        username = socksUsername.trim(),
        password = socksPassword,
        udp = socksEnableUdp,
        auth = lanShareAuth,
    )

private fun String.toRuleList(): List<String> =
    split('\n', ',')
        .map { it.trim() }
        .filter { it.isNotEmpty() && !it.startsWith("#") }

fun AppSettings.autoSelectTuning(): AutoSelectTuning = AutoSelectTuning(
    probeUrl = delayTestUrl,
    activeIntervalSec = autoSelectCheckSeconds,
    sweepIntervalMin = autoSelectSweepMinutes,
    switchMarginPercent = autoSelectSwitchMargin,
    retry = autoSelectRetry,
    excludedCountries = autoSelectExcludedCountries.toSet(),
)

fun AppSettings.singBoxTuning(): SingBoxTuning = SingBoxTuning(
    muxEnabled = singBoxMuxEnabled,
    muxProtocol = singBoxMuxProtocol.value,
    muxMaxConnections = singBoxMuxMaxConnections,
    muxPadding = singBoxMuxPadding,
    brutalEnabled = singBoxBrutalEnabled,
    brutalUpMbps = singBoxBrutalUpMbps,
    brutalDownMbps = singBoxBrutalDownMbps,
    tlsFragment = singBoxTlsFragment,
    tlsRecordFragment = singBoxTlsRecordFragment,
    utlsFingerprint = singBoxUtlsFingerprint,
    udpOverTcp = singBoxUdpOverTcp,
)

fun AppSettings.singBoxDeviceOptions(): SingBoxConfigs.DeviceOptions = SingBoxConfigs.DeviceOptions(
    stack = singBoxTunStack.value,
    strictRoute = singBoxStrictRoute,
    endpointIndependentNat = singBoxEndpointIndependentNat,
    mtu = vpnMtu,
    storeCache = singBoxStoreCache,
    ntpServer = singBoxNtpServer.trim().takeIf { singBoxNtpEnabled } ?: "",
)
