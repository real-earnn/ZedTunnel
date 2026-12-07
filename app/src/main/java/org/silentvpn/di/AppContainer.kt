package org.silentvpn.di

import android.content.Context
import org.silentvpn.BuildConfig
import org.silentvpn.core.CoreProbe
import org.silentvpn.core.LogcatTail
import org.silentvpn.core.VpnManager
import org.silentvpn.core.XrayController
import org.silentvpn.data.assets.GeoAssetsRepository
import org.silentvpn.data.config.ConfigRepository
import org.silentvpn.data.settings.SettingsRepository
import org.silentvpn.domain.model.ConnectionState
import org.silentvpn.platform.AndroidKeyValueStore
import org.silentvpn.platform.AppInfo
import org.silentvpn.platform.DeviceIdentity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.launch
import libv2ray.Libv2ray

class AppContainer(context: Context) {
    val settingsRepository: SettingsRepository = SettingsRepository(context)
    val configRepository: ConfigRepository = ConfigRepository(AndroidKeyValueStore(context, "zed_configs"))

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    init {
        AppInfo.versionName = BuildConfig.VERSION_NAME

        DeviceIdentity.id = runCatching {
            android.provider.Settings.Secure.getString(
                context.contentResolver,
                android.provider.Settings.Secure.ANDROID_ID,
            )
        }.getOrNull().orEmpty()

        org.silentvpn.data.net.AndroidMtuProbe.install(context)

        val connectivity = context.getSystemService(android.net.ConnectivityManager::class.java)
        VpnManager.deviceVpnProbe = { connectivity != null && anyVpnNetwork(connectivity) }
        CoreProbe.measureDelay = { url -> XrayController.measureDelay(url) }
        CoreProbe.measureDelayDetailed = { url -> XrayController.measureDelayDetailed(url) }
        CoreProbe.measureOutboundDelay = { cfg, url ->
            runCatching { Libv2ray.measureOutboundDelay(cfg, url) }.getOrDefault(-1L)
        }
        org.silentvpn.data.net.PingService.probeOptions = {
            org.silentvpn.domain.config.XrayJsonBuilder.BuildOptions(useSystemCa = settingsRepository.settings.value.useSystemCa)
        }

        org.silentvpn.core.AutoSelect.readStatus = {
            runCatching { Libv2ray.autoSelectStatus() }.getOrNull()
        }
        org.silentvpn.core.AutoSelect.pinMember = { group, member ->
            runCatching { Libv2ray.autoSelectPin(group, member) }.getOrDefault(false)
        }
        org.silentvpn.core.AutoSelect.networkChanged = {
            runCatching { Libv2ray.autoSelectNetworkChanged() }
        }
        org.silentvpn.core.AutoSelect.supportsPinning = true
        val usageFile = java.io.File(context.filesDir, "usage_history.txt")
        org.silentvpn.domain.usage.UsageClock.nowMillis = { System.currentTimeMillis() }
        org.silentvpn.domain.usage.UsageClock.offsetMillis = {
            java.util.TimeZone.getDefault().getOffset(System.currentTimeMillis()).toLong()
        }
        org.silentvpn.domain.usage.UsageLedger.load(runCatching { usageFile.readText() }.getOrNull())
        org.silentvpn.domain.usage.UsageLedger.persist = { saveUsageToFile(usageFile) }
        TrafficAccountant(configRepository, scope, usageFile)

        LogcatTail.register(scope)

        scope.launch {
            runCatching { GeoAssetsRepository(context).seedBundled(BuildConfig.VERSION_CODE.toLong()) }
            org.silentvpn.data.assets.GeoAutoFetch.start(scope, GeoAssetsRepository(context)) { settingsRepository.settings.value }
        }

        runCatching {
            val region = runCatching {
                val telephony = context.getSystemService(Context.TELEPHONY_SERVICE) as? android.telephony.TelephonyManager
                listOfNotNull(
                    telephony?.simCountryIso,
                    telephony?.networkCountryIso,
                    android.content.res.Resources.getSystem().configuration.locales[0]?.country,
                ).map { it.trim().uppercase() }.firstOrNull { it.length == 2 }
            }.getOrNull()
            org.silentvpn.domain.config.RoutingMigration
                .seedIfFresh(settingsRepository.settings.value, region)
                ?.let { seeded -> settingsRepository.update { seeded } }
        }

        scope.launch {
            combine(settingsRepository.settings, configRepository.subscriptions) { s, subs -> s to subs }
                .distinctUntilChangedBy { (s, subs) ->
                    Triple(
                        s.autoUpdateSubscriptions,
                        org.silentvpn.domain.config.SubscriptionSchedule
                            .periodHours(subs, s.subscriptionUpdateIntervalHours),
                        subs.any { it.enabled },
                    )
                }
                .collect { (s, subs) ->
                    runCatching {
                        org.silentvpn.core.SubscriptionUpdateScheduler.sync(context, s, subs)
                    }
                }
        }

        scope.launch {
            var counted = -1
            VpnManager.status.collect { s ->
                if (s.state == ConnectionState.Connected && s.sessionId != counted) {
                    counted = s.sessionId
                    settingsRepository.update { it.copy(successfulConnections = it.successfulConnections + 1) }
                }
            }
        }
    }
}

@Suppress("DEPRECATION")
private fun anyVpnNetwork(connectivity: android.net.ConnectivityManager): Boolean =
    connectivity.allNetworks.any { network ->
        connectivity.getNetworkCapabilities(network)
            ?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN) == true
    }

private fun saveUsageToFile(usageFile: java.io.File) {
    runCatching {
        val tmp = java.io.File(usageFile.parentFile, usageFile.name + ".tmp")
        tmp.writeText(org.silentvpn.domain.usage.UsageLedger.encode())
        if (!tmp.renameTo(usageFile)) {
            usageFile.writeText(tmp.readText())
            tmp.delete()
        }
    }
}

private class TrafficAccountant(
    private val repository: ConfigRepository,
    scope: CoroutineScope,
    private val usageFile: java.io.File,
) {
    private fun saveUsage() = saveUsageToFile(usageFile)

    init {
        scope.launch {
            var session = -1
            var lastDown = 0L
            var lastUp = 0L
            var activeId: String? = null
            var ledgerDown = 0L
            var ledgerUp = 0L
            var lastSave = 0L

            VpnManager.status.collect { s ->
                when (s.state) {
                    ConnectionState.Connected -> {
                        if (s.sessionId != session) {
                            session = s.sessionId
                            lastDown = 0
                            lastUp = 0
                            ledgerDown = 0
                            ledgerUp = 0
                            activeId = repository.activeId.value
                        }

                        val gDown = (s.totalDownload - ledgerDown).coerceAtLeast(0)
                        val gUp = (s.totalUpload - ledgerUp).coerceAtLeast(0)
                        if (gDown > 0 || gUp > 0) {
                            ledgerDown = s.totalDownload
                            ledgerUp = s.totalUpload
                            val now = System.currentTimeMillis()
                            org.silentvpn.domain.usage.UsageLedger.record(
                                gDown, gUp, now, java.util.TimeZone.getDefault().getOffset(now).toLong(),
                            )
                            if (now - lastSave > 30_000) {
                                lastSave = now
                                saveUsage()
                            }
                        }

                        val autoMember = org.silentvpn.core.AutoSelect.session.value
                            ?.takeIf { it.profileId == activeId }?.selectedProfileId
                        val id = autoMember ?: activeId ?: return@collect
                        val dDown = (s.totalDownload - lastDown).coerceAtLeast(0)
                        val dUp = (s.totalUpload - lastUp).coerceAtLeast(0)
                        if (dDown > 0 || dUp > 0) {
                            repository.addUsage(id, dDown, dUp, persist = false)
                            lastDown = s.totalDownload
                            lastUp = s.totalUpload
                        }
                    }
                    ConnectionState.Idle, ConnectionState.Error -> {
                        saveUsage()
                        ledgerDown = 0
                        ledgerUp = 0
                        activeId?.let { repository.addUsage(it, 0, 0, persist = true) }
                        activeId = null
                        session = -1
                        lastDown = 0
                        lastUp = 0
                    }
                    else -> Unit
                }
            }
        }
    }
}
