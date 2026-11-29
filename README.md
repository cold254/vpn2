# SSH Tunnel (Android)
SSH-over-VpnService: TUN -> hev-socks5-tunnel -> local SOCKS5 (SocksServer.kt) -> sshj direct-tcpip channels.
DNS is resolved remotely (hev mapdns hands domain names to the SOCKS server).

## Setup
1. Native tun2socks:  git clone --recursive https://github.com/heiher/hev-socks5-tunnel app/src/main/jni/hev-socks5-tunnel
2. Open in Android Studio (installs NDK via SDK Manager; it generates the Gradle wrapper), Sync, Run on a device.
3. Enter an SSH server that allows TCP forwarding (AllowTcpForwarding yes), tap Connect.

## What's in 0.2
- Foreground service with a status notification (live speed, Disconnect button), so Android keeps it alive.
- One session state machine: no double starts, Cancel works while connecting, setup steps time out after 15 s.
- Dead-link detection (SSH keep-alive that expects a reply) and automatic reconnect with backoff (2, 4, 8, 15, 30 s).
  The TUN interface and hev stay up while reconnecting, so nothing leaks. Network loss/return wakes the retry loop.
- Restarts itself after process death and works with Android's always-on VPN (reconnects with the saved profile).
- IPv6 is routed into the tunnel (no IPv6 leak).
- Server host keys are pinned on first use and a changed key blocks the connection (Settings > SSH server > Server identity).
- Password and private key are encrypted with the Android Keystore; backups are disabled.
- Local SOCKS port needs per-session credentials (only hev can use it). Optional switch to expose it to other apps.
- Optional UDP relay through badvpn-udpgw on the server (Settings > Advanced). Needs udpgw on 127.0.0.1:7300 (port configurable).
- WebSocket modes accept extra headers.
- New UI: dial on Home, live stats, Log, Settings, Help.

## Sharing configurations (0.3)
- Settings > Share this configuration creates an encrypted `.sshtun` file. Settings > Import a configuration (or opening the file from a chat) imports it.
- Format: Argon2id (64 MB) derives a 256-bit key from the passphrase; AES-256-GCM encrypts and authenticates everything, including the header. Name, lock and expiry are inside the encrypted part, and the size is padded to 1 KiB steps.
- Optional lock: the importer can connect but can't see or edit server details, can't share it again, and the host is hidden in the UI, notification and log. Optional expiry date: connecting is refused after it, and a running session stops.
- Locking and expiry are enforced by the app only. Someone with root, a modified app or a packet capture can still see where traffic goes, and the clock can be changed. The encryption protects the file in transit; it doesn't hide credentials from a determined recipient.

## Notes
- Server needs `AllowTcpForwarding yes`. For UDP also run `badvpn-udpgw --listen-addr 127.0.0.1:7300`.
- Build is unchanged: clone hev-socks5-tunnel into app/src/main/jni, then build in Android Studio or the CI workflow.
  Consider pinning hev to a release tag in the workflow so builds are reproducible.
- hev's config must support `username`/`password` under `socks5` (current releases do).

## Modes (SSH always runs inside the carrier connection)
- Direct: plain TCP to host:port.  SSL/TLS switch: TLS first, with custom SNI (cert chain checked, hostname not).
- HTTP payload: sends your payload (tags: [host] [port] [host_port] [netData] [crlf] [cr] [lf] [protocol] [split]), accepts a 1xx/2xx reply, then SSH starts.
  Optional "remote proxy" = where the TCP connection actually goes (e.g. an HTTP proxy that you CONNECT through).
- WebSocket: sends an HTTP Upgrade request, expects 101, then raw bytes (no WS framing). Server side must pass raw bytes to sshd after the upgrade.

## Device-bound files (0.4)
- Settings > This device's code shows a public key made in the Android Keystore. Send it to whoever prepares a configuration for you.
- In Share this configuration, paste that code into "Device code". The .sshtun file is wrapped in an outer layer (RSA-OAEP wraps a random AES key) so it opens only on that phone, and still needs the passphrase.
- Reinstalling the app or resetting the phone creates a new code; files made for the old one stop opening.
- Not protected: a rooted phone or modified app can read a config after it is opened on the right device.
