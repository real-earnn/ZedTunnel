package org.silentvpn.ui.navigation

import org.silentvpn.domain.model.NavTab
import org.silentvpn.shared.resources.Res
import org.silentvpn.shared.resources.ic_bar_chart
import org.silentvpn.shared.resources.ic_description
import org.silentvpn.shared.resources.ic_dns
import org.silentvpn.shared.resources.ic_encrypted
import org.silentvpn.shared.resources.ic_fill_alt_route
import org.silentvpn.shared.resources.ic_fill_apps
import org.silentvpn.shared.resources.ic_home
import org.silentvpn.shared.resources.ic_map
import org.silentvpn.shared.resources.ic_settings
import org.silentvpn.shared.resources.ic_speed
import org.silentvpn.shared.resources.ic_sync
import org.silentvpn.shared.resources.nav_apps
import org.silentvpn.shared.resources.nav_home
import org.silentvpn.shared.resources.nav_locked
import org.silentvpn.shared.resources.nav_logs
import org.silentvpn.shared.resources.nav_map
import org.silentvpn.shared.resources.nav_routing
import org.silentvpn.shared.resources.nav_servers
import org.silentvpn.shared.resources.nav_settings
import org.silentvpn.shared.resources.nav_speed
import org.silentvpn.shared.resources.nav_subs
import org.silentvpn.shared.resources.nav_usage
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.StringResource

enum class TopDestination(
    val labelRes: StringResource,
    val icon: DrawableResource,
    val tab: NavTab,
) {
    Home(Res.string.nav_home, Res.drawable.ic_home, NavTab.Home),
    Servers(Res.string.nav_servers, Res.drawable.ic_dns, NavTab.Servers),
    Subscriptions(Res.string.nav_subs, Res.drawable.ic_sync, NavTab.Subscriptions),
    Vault(Res.string.nav_locked, Res.drawable.ic_encrypted, NavTab.Vault),
    SpeedTest(Res.string.nav_speed, Res.drawable.ic_speed, NavTab.SpeedTest),
    Map(Res.string.nav_map, Res.drawable.ic_map, NavTab.Map),
    Logs(Res.string.nav_logs, Res.drawable.ic_description, NavTab.Logs),
    Routing(Res.string.nav_routing, Res.drawable.ic_fill_alt_route, NavTab.Routing),
    Apps(Res.string.nav_apps, Res.drawable.ic_fill_apps, NavTab.Apps),
    Usage(Res.string.nav_usage, Res.drawable.ic_bar_chart, NavTab.Usage),
    Settings(Res.string.nav_settings, Res.drawable.ic_settings, NavTab.Settings);

    companion object {
        fun of(tab: NavTab): TopDestination = entries.first { it.tab == tab }
    }
}
