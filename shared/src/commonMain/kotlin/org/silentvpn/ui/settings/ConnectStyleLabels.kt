package org.silentvpn.ui.settings

import org.silentvpn.domain.model.ConnectButtonStyle
import org.silentvpn.shared.resources.Res
import org.silentvpn.shared.resources.connect_style_bar
import org.silentvpn.shared.resources.connect_style_hero
import org.silentvpn.shared.resources.connect_style_icon
import org.silentvpn.shared.resources.connect_style_pill
import org.silentvpn.shared.resources.connect_style_ring
import org.silentvpn.shared.resources.connect_style_switch
import org.jetbrains.compose.resources.StringResource

fun ConnectButtonStyle.labelRes(): StringResource = when (this) {
    ConnectButtonStyle.Pill -> Res.string.connect_style_pill
    ConnectButtonStyle.Hero -> Res.string.connect_style_hero
    ConnectButtonStyle.Ring -> Res.string.connect_style_ring
    ConnectButtonStyle.Bar -> Res.string.connect_style_bar
    ConnectButtonStyle.Icon -> Res.string.connect_style_icon
    ConnectButtonStyle.Switch -> Res.string.connect_style_switch
}
