# Silent VPN — online server list

The app loads its server list from the Silent Hosting publish backend
(project "Silent VPN", id 724) at launch, so servers can be added, changed
or removed without rebuilding the app:

**URL:** `https://silent-vpn-724.silenthost.site/servers`

**Publish:** users publish their own configs from the app's Custom tab
(three-dot menu → Publish), which POSTs the entry to
`https://silent-vpn-724.silenthost.site/publish`. Published entries appear
in every user's All list on the next sync (or via the reload icon).

If the backend is unreachable the app falls back to this file in the repo:

**Fallback URL:** `https://raw.githubusercontent.com/real-earnn/ZedTunnel/main/servers/servers.json`

If the phone is offline (or both fetches fail), the app falls back to the
bundled copy at `shared/src/commonMain/composeResources/files/servers/servers.json`.
Keep all copies identical when you edit the list.

Testing phase: publishing takes no auth — anyone who knows the endpoint
can publish. Abuse protection / moderation is a later upgrade.

## Format

```json
{
  "version": 1,
  "servers": [
    {
      "id": "my-ssh-server",
      "name": "My SSH Server",
      "type": "ssh",
      "ssh": { ... }
    },
    {
      "id": "my-vless",
      "name": "My VLESS",
      "type": "link",
      "link": "vless://..."
    }
  ]
}
```

The list ships empty — add real servers here (see the fields below) and
they appear in the app on the next launch.

- `id` — stable id for the entry (letters, digits, dashes). Never reuse an
  id for a different server.
- `name` — the name shown in the app's server list.
- `type` — `"ssh"` or `"link"`.

### type "ssh" — SSH + custom payload (bug-host / free-net servers)

`ssh` is a full SSH profile:

| field | meaning |
| --- | --- |
| `host`, `port` | SSH server host and port (default 22) |
| `username`, `password` | login (or `privateKey` for key auth, `authType: "key"`) |
| `payloadMode` | `"none"`, `"direct"` or `"proxy"` |
| `payload` | custom HTTP payload, with placeholders `[host]`, `[port]`, `[host_port]`, `[crlf]`, `[cr]`, `[lf]`, `[split]`, `[split=ms]` — e.g. `CONNECT [host_port] HTTP/1.1[crlf]Host: [host][crlf][crlf]` |
| `payloadDelayMs` | delay before sending the payload (default 200) |
| `proxyHost`, `proxyPort` | HTTP proxy used when `payloadMode` is `"proxy"` |
| `sni` | TLS SNI / bug host, e.g. the free host the payload pretends to be |
| `responseMode` | `"auto"`, `"none"` or `"strict"` (how the HTTP response is checked) |
| `hostKeyPin` | optional SSH host-key pin |

### type "link" — any share link the app understands

`link` is a `vmess://`, `vless://`, `trojan://`, `ss://`, `ssh://` or
`silentvpn://` link. The app imports it exactly like a pasted link.

For V2Ray (Xray) servers the TLS **SNI** goes in the link itself — that is
where the bug host goes, e.g.:

```
vless://<uuid>@<host>:443?encryption=none&security=tls&sni=<bug-host>&type=tcp#Name
```

The same SNI field is also in the in-app "Add manually" form (VLESS / VMess /
Trojan / Shadowsocks) — open a server, tap the add button, choose "Add
manually", pick the protocol, and put the bug host in the SNI field.

## Behaviour

- On every app launch the list is fetched in the background (silent, no
  popups). Entries are added to the normal server list; tapping one
  connects, like any other server.
- Entries removed from this file disappear from the app on the next sync.
- The list ships empty on purpose: no fake or placeholder servers. Only
  put real configs here — `host`, `username`, `password`, `payload` and
  `sni` (SSH) or a real `vless://` / `vmess://` link — and they will show
  up in the app.
