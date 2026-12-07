package org.silentvpn.domain.config

import kotlinx.serialization.Serializable

/**
 * Silent VPN's online server list.
 *
 * The app fetches this JSON from [SilentServers.URL] on every launch (see
 * servers/servers.json in the repo) and falls back to the bundled copy in
 * composeResources/files/servers/servers.json when offline. Entries are
 * imported as normal profiles; tapping one connects like any other server.
 */
object SilentServers {
    /** Raw GitHub URL of servers/servers.json on the main branch. */
    const val URL = "https://raw.githubusercontent.com/real-earnn/ZedTunnel/main/servers/servers.json"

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
    /** "ssh" for a full SSH+payload profile, "link" for any share link. */
    val type: String = "ssh",
    val ssh: SshProfile? = null,
    val link: String? = null,
)
