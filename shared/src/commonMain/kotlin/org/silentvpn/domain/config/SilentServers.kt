package org.silentvpn.domain.config

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/**
 * Silent VPN's online server list.
 *
 * The app fetches this JSON from the Silent Hosting publish backend
 * ([SilentServers.URL]) on every launch, falling back to servers/servers.json
 * on GitHub and then to the bundled copy in composeResources/files/servers/
 * servers.json when offline. Entries are imported as normal profiles;
 * tapping one connects like any other server. Users publish their own
 * configs to the backend from the Custom tab (see ConfigRepository.publishServer).
 */
object SilentServers {
    /**
     * Silent Hosting publish backend (project "Silent VPN").
     * BACKEND_BASE is filled in once the backend is deployed; the app uses
     * <base>/servers for the public list and <base>/publish to publish.
     */
    const val BACKEND_BASE = "https://silent-vpn-724.silenthost.site"

    /** Primary list URL: the backend's public list. */
    const val URL = "$BACKEND_BASE/servers"

    /** Publish endpoint on the backend. */
    const val PUBLISH_URL = "$BACKEND_BASE/publish"

    /** Fallback list URL: servers.json on GitHub (used if the backend is unreachable). */
    const val GITHUB_URL = "https://raw.githubusercontent.com/real-earnn/ZedTunnel/main/servers/servers.json"

    /** subscriptionId marking profiles that came from this list. */
    const val SUBSCRIPTION_ID = "silent-servers"
}

@Serializable
data class SilentServerList(
    val version: Int = 1,
    val servers: List<SilentServerEntry> = emptyList(),
)

@Serializable
data class SilentServerEntry(
    val id: String,
    val name: String,
    /**
     * Legacy shape: "ssh" for a full SSH+payload profile, "link" for any
     * share link. v2 entries set this to the profile kind too (e.g. "http",
     * "openvpn"); old builds treat an unknown type as unimportable and skip it.
     */
    val type: String = "ssh",
    val ssh: SshProfile? = null,
    val link: String? = null,
    /**
     * v2 full-profile publish: the profile kind (ssh, vless, http, openvpn,
     * … — see backend KIND_ALLOWLIST) and the COMPLETE profile JSON.
     * The backend stores the profile as-is and the app rebuilds the exact
     * same profile on sync (payload, TLS/SNI, transport — everything intact),
     * so no share-link conversion can lose or misclassify a profile.
     */
    val kind: String? = null,
    val profile: JsonObject? = null,
)
