# Silent VPN — Privacy Policy

Last updated: 2026-12-08

## No account. No backend of ours. No analytics.

Silent VPN is a **client, not a VPN service**. It connects to servers,
subscriptions and networks that **you** add. We operate none of them, and
your traffic never reaches us.

## Stays on your device

Configurations, credentials, settings, statistics and logs live in the app's
private storage and are removed when you uninstall. Vault configurations are
encrypted with AES-256-GCM.

## Not collected

The app contains no analytics, telemetry, crash reporting, advertising or
tracking libraries, and there is no account to identify you by.

## Optional features reach third parties

The location lookup, the speed test (Cloudflare), routing-rule downloads
(GitHub), the update check (GitHub releases) and your chosen DNS or Tor
infrastructure each connect out — and each necessarily sees your IP address.

The online server list (`servers/servers.json` in this repository) is fetched
over HTTPS from GitHub; GitHub sees the requesting IP address, as with any
web request. No account or identifier is sent with it.

## Installed-app list

The per-app proxy reads your installed apps only to show you the list. It is
read on the device and never transmitted; only your selection is saved.

## Device ID

The identifier shown in Settings is Android's ANDROID_ID. The app never sends
it anywhere — it exists so someone can bind a locked Vault config to your
device if you choose to give it to them.

## Honest limits

A rooted or compromised device offers no guarantees. Your privacy also
depends on the provider you chose, and a VPN changes where your traffic
appears from — it does not make you anonymous.

## Contact

Issues and questions: https://github.com/real-earnn/ZedTunnel/issues

Silent VPN is open source under the AGPL-3.0 (see LICENSE).
