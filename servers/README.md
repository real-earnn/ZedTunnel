# Silent VPN — online server list

The app loads its server list from this file at launch, so servers can be
added, changed or removed without rebuilding the app:

**URL:** `https://raw.githubusercontent.com/real-earnn/ZedTunnel/main/servers/servers.json`

If the phone is offline (or the fetch fails), the app falls back to the
bundled copy at `shared/src/commonMain/composeResources/files/servers/servers.json`.
Keep both copies identical when you edit the list.

## Format

```json
{
  "version": 1,
  "servers": [
    {
      "id": "pk-free-internet",
      "name": "Pakistan Free Internet",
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
- The entry in this file is only a **template** until real values are put
  in: `pk-free.example.invalid` is not a real server — replace `host`,
  `username`, `password`, `payload` and `sni` with the real free-net
  config before sharing the app.
