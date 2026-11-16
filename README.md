# Block Bridge

An ad-free Android app that makes a Minecraft Bedrock server show up as a LAN world in the
**Play → Worlds** list on PlayStation, Xbox and Switch (older versions: **Friends → LAN Games**).
Consoles have no "Add Server" button, and since Bedrock 26.60 the old RakNet LAN relays no longer
work.

Tested on 15 Nov 2026: a PS5 on 26.63 (with PS Plus) and a PS4 without PS Plus both found the
world, joined it and were handed off to the Geyser server. PS Plus isn't needed.

No ads, analytics or trackers. The app talks only to the consoles on your Wi-Fi and to the
server you choose: it reads the server's public status from `/v1/join`.

## How it works

```
PS5 ──LAN discovery + signaling (UDP 7551)──▶ phone      (a tiny LAN host, about 3 s per join)
phone ──Bedrock "Transfer" to minecraft.fa-fo.co.za:19132──▶ PS5
PS5 ──HTTP signaling (TCP 19132) + WebRTC (UDP 19132), with its own Xbox identity──▶ Geyser
```

1. The phone answers the console's LAN discovery with a world card named after the preset.
2. When the console joins, the phone accepts its WebRTC connection, plays the first few seconds of
   a login (just enough for the console to accept the next step), then sends a **Transfer** packet.
3. The console reconnects to the real server **directly**, signed in as the player, exactly as if
   it had an "Add Server" button. **Gameplay never goes through the phone.**

So a locked or busy phone can't drop a game in progress. The bridge only has to be running when
someone joins or rejoins. The console loads twice in a row; that is expected.

Why this design instead of a relay or a pure signaling bridge: see
[docs/PROTOCOL_FINDINGS.md](docs/PROTOCOL_FINDINGS.md). In short, consoles send no Microsoft
identity on LAN joins and Geyser requires one.

## Using the app

1. Put the phone on the **same Wi-Fi as the console**. Guest networks and "AP/client isolation"
   block this, and so does a phone on mobile data only. The console can also join the phone's
   hotspot.
2. Open Block Bridge. The first time, tap **Add server** and enter a name, the server's address
   (for example `minecraft.fa-fo.co.za`) and port 19132. The first server you add becomes the
   home server.
3. Tap **Connect**. Allow notifications, and allow it to ignore battery optimisation when asked.
4. On the console: **Minecraft → Play → Worlds →** the name you gave the server.
   - If the tab shows **Worlds (1)** but the list is empty, the console found the world but its
     account isn't allowed to show it. Open **Social**: a "Multiplayer is disabled" banner means
     an account setting is blocking all LAN worlds, not only this one. Check the Microsoft
     account's Xbox privacy settings ("join multiplayer games" and "cross-network play") and, for
     a PlayStation child account, Family Management. PS Plus isn't needed to see or join the world.
5. The first join over plain HTTP shows a one-time "trust this server" prompt on the console;
   accept it. Setting up HTTPS removes the prompt (see below).

Other features:
- **Servers tab:** add or delete your own servers (name, host, port), connect to any of them, and
  pick which one is **home**. The app ships with no servers; nothing is built in.
- **Launcher shortcut:** long-press the app icon → **Connect home server**.
- **Status:** server online/offline, MOTD, version, players, latency of the status check, consoles
  joining now, consoles currently looking at the LAN list, how many were sent to the server, and
  readable errors such as "UDP port 7551 is in use", "Server not responding" or "Connection
  refused on TCP 19132". The same summary is shown in the notification, which has a **Stop**
  button.

## Build and install

You need Android Studio (it includes the JDK and SDK). The project uses AGP 9.5, Kotlin 2.4,
compileSdk/targetSdk 37 and minSdk 26.

- **Android Studio:** File → Open → this folder, wait for Gradle sync, then Run ▶ with the phone
  plugged in (USB debugging on).
- **Command line:** use Android Studio's Terminal tab, or point `JAVA_HOME` at
  `C:\Program Files\Android\Android Studio\jbr` first. The Gradle wrapper downloads Gradle itself.

  ```bash
  gradlew assembleDebug
  ```

  ```bash
  gradlew testDebugUnitTest
  ```

  APKs land in `app/build/outputs/apk/debug/`. Install one with `adb install -r <apk>` or by
  copying it to the phone.

**Which APK to send to friends:** `app-arm64-v8a-release.apk` (about 13 MB) works on almost every
phone from the last eight years. `app-universal-release.apk` (about 45 MB) works on everything.
Most of the size is libwebrtc; debug builds are about twice as big. To install a sideloaded APK, the phone asks to allow "Install unknown apps" for
the file manager or browser that opened it.

### Signed release APK

1. Create a key once and keep it safe. The same key is needed for every update:

   ```bash
   "C:\Program Files\Android\Android Studio\jbr\bin\keytool" -genkeypair -v -keystore blockbridge-release.jks -alias blockbridge -keyalg RSA -keysize 4096 -validity 10000
   ```

2. Copy `keystore.properties.example` to `keystore.properties` and fill in the passwords. Both
   files are git-ignored.
3. Build:

   ```bash
   gradlew assembleRelease
   ```

   The signed, minified APKs are in `app/build/outputs/apk/release/`. Without
   `keystore.properties` the build still works but the APKs are unsigned and won't install.

### Google Play bundle

Google Play needs an Android App Bundle (`.aab`), not APKs:

```bash
gradlew bundleRelease
```

The bundle lands in `app/build/outputs/bundle/release/app-release.aab`, signed with the same key
(Play uses it as the upload key). The per-CPU APK splits are switched off automatically for
`bundle*` tasks, because Play makes those APKs itself. Run `bundleRelease` and `assembleRelease`
as separate commands, or the APKs come out without the splits.

The foreground service uses the `connectedDevice` type (the phone talks to consoles on the
Wi-Fi). Play Console asks for a declaration and a short video of it: tap **Connect**, show the
notification, and show the world appearing on a console.

## Server and router setup

Under NetherNet a joining console needs two things from your public address:

| What | Protocol / port | Used for |
| --- | --- | --- |
| Signaling | **TCP 19132** | `GET /v1/join` (status) and `POST /v1/join/<id>` (the WebRTC offer/answer) |
| Gameplay | **UDP 19132** | WebRTC: ICE, DTLS and SCTP. Geyser runs every player over this one port when `webrtc-port: 0` |
| Probe ports | **TCP 443 and 80** | The console also tries `https://host` and `http://host`. They must **answer or refuse quickly**; a silent drop stalls the join for about 6 seconds and it fails |

UDP 7551 (LAN discovery) stays inside the console's Wi-Fi and never needs forwarding.

### 1. Geyser Standalone (`config.yml`)

Use a Geyser build from **1273 or newer** (needed for 26.60 clients). The relevant parts:

```yaml
bedrock:
  address: 0.0.0.0          # never 127.0.0.1: ICE binds here too
  port: 19132               # TCP for signaling, and UDP for media because webrtc-port is 0
  webrtc-port: 0
  transport: nethernet      # "both" would need a separate UDP port for RakNet
  signaling:
    mode: builtin
    # Name the public address explicitly. STUN would report OPNsense's randomised outbound
    # port, which inbound traffic can't reach. It is resolved when Geyser starts: restart Geyser
    # if your public IP changes.
    advertise-addresses:
      - minecraft.fa-fo.co.za:19132
    stun-discovery: true
    builtin:
      https:
        certificate: ""     # optional, see "HTTPS" below
        private-key: ""
        password: ""

advanced:
  bedrock:
    validate-bedrock-login: true      # keep this on; the console joins with its real identity
    nethernet-debug: true             # while testing, then back to false
    # Only if nginx sits in front of TCP 19132 with proxy_protocol (option B below):
    # haproxy-protocol-whitelisted-ips: [ "192.168.1.1" ]   # OPNsense's LAN address
    # prefer-signaling-proxy-address: true
```

Allow both protocols through Windows Firewall on the Geyser PC (PowerShell as administrator):

```powershell
New-NetFirewallRule -DisplayName "Geyser NetherNet TCP" -Direction Inbound -Protocol TCP -LocalPort 19132 -Action Allow
New-NetFirewallRule -DisplayName "Geyser NetherNet UDP" -Direction Inbound -Protocol UDP -LocalPort 19132 -Action Allow
```

The Paper server in Docker doesn't change: Geyser still connects to it on its Java port.

### 2. OPNsense: option A, port forwarding (recommended)

1. **Firewall → NAT → Port Forward → Add:** interface WAN, protocol **TCP/UDP**, destination
   *WAN address*, destination port 19132, redirect target IP = the Geyser PC's LAN address,
   target port 19132, filter rule association = *Add associated filter rule*. Save and Apply.
   A plain NAT forward keeps each player's real address and has no session timeouts.
2. **Fast refusals on 443 and 80:** if nothing on your WAN serves HTTPS/HTTP, add
   **Firewall → Rules → WAN** rules with action **Reject** (not Block), protocol TCP, destination
   *This Firewall*, ports 443 and 80. Reject answers with a TCP reset, so the console moves on at
   once. If you already serve a website on 443, that is fine too: it answers.
3. To test from inside your own network (phone and PS5 at home), enable NAT reflection:
   **Firewall → Settings → Advanced → Reflection for port forwards**.

If the nginx plugin already listens on WAN TCP 19132, make the port forward **UDP only** and
keep nginx for TCP (option B).

### 3. OPNsense: option B, nginx `stream` for TCP

nginx works well for the **TCP signaling** side. Send PROXY protocol so Geyser sees each player's
address; without it every player shares OPNsense's address and hits signaling's per-address
connection limit. Map this onto the plugin's Upstream and Stream Server pages, or the equivalent
raw config:

```nginx
stream {
    upstream geyser_signaling { server 192.168.1.50:19132; }   # the Geyser PC
    server {
        listen 19132;                   # TCP
        proxy_pass geyser_signaling;
        proxy_protocol on;              # pair with haproxy-protocol-whitelisted-ips in Geyser
        proxy_timeout 30s;
    }
}
```

For **UDP use the NAT port forward from option A**. An nginx UDP proxy can technically carry
WebRTC, but Geyser then sees every player as OPNsense, and Geyser's PROXY-protocol media mode
(`webrtc-proxy-protocol-relays`) expects relays that rewrite the advertised candidates, which nginx
doesn't do. If you must keep UDP on nginx anyway: `listen 19132 udp;`, `proxy_timeout 10m;`, leave
`proxy_responses` unset (unlimited), and set `prefer-signaling-proxy-address: true` in Geyser.

### 4. HTTPS (optional, recommended)

With a trusted certificate for `minecraft.fa-fo.co.za` (Let's Encrypt via OPNsense's ACME plugin
or win-acme on the PC), set `bedrock.signaling.builtin.https.certificate` (PEM full chain) and
`private-key`. Consoles then skip the "trust this server" prompt, and the first probe
(`https://host:19132`) succeeds immediately. With HTTPS configured, Geyser rejects plain HTTP.

### 5. Check it from outside

From a phone on mobile data, or any machine outside your network:

```bash
curl -v http://minecraft.fa-fo.co.za:19132/v1/join
```

You should get JSON such as `{"name":"…","protocol":2225,"version":"1.26.60",…}`. Block Bridge
shows the same check on its Home screen.

## Keeping it running (battery settings)

The app runs a foreground service (`connectedDevice`) with a persistent notification, holds a partial
wake lock, Wi-Fi locks (high-performance, plus low-latency on Android 10+) and a multicast lock so
LAN broadcasts keep arriving with the screen off. It restarts on the same server if Android kills
it (`START_REDELIVER_INTENT`). Some phone makers still freeze background apps, so also:

- **Samsung (One UI):** Settings → Apps → Block Bridge → Battery → **Unrestricted**. Also
  Settings → Battery → Background usage limits → make sure Block Bridge is not under "Sleeping" or
  "Deep sleeping" apps (add it to **Never sleeping apps**).
- **Xiaomi / Redmi / POCO (MIUI, HyperOS):** Settings → Apps → Manage apps → Block Bridge →
  Battery saver → **No restrictions**, and turn on **Autostart**. In the recent-apps screen,
  long-press Block Bridge and lock it.
- Others: see https://dontkillmyapp.com for your brand.

## Debug mode and sending logs

**Debug tab → Debug logging** records every discovery packet, every signaling message (full SDP),
every Bedrock packet ID/size and every WebRTC state change. **Share log** sends one text file (it
includes the phone model and Android version) through any app. Logs stay on the phone otherwise.

Two switches help if a console won't connect:
- **Answer candidates:** *Inline* (default, the setup NetherNetProxy uses on Xbox), *Trickle*
  (separate `CANDIDATEADD` messages, like vanilla hosts), or *Both*.
- **Resend the answer** if the console hasn't connected after 2 seconds.

## Test checklist

Turn on debug logging first, connect, and keep the Home tab open.

1. **The server appears in Play → Worlds on the PS5.**
   - When the PS5 opens the Play screen, Home → Consoles → "On LAN list" should show its IP within
     a couple of seconds. The log shows `Request from …` and `Response to …`.
   - If no IP appears, the PS5's broadcasts aren't reaching the phone: different network, guest
     Wi-Fi, client isolation, or a mesh/extender that filters broadcasts.
   - If the IP appears but the tab still says Worlds (0), the console rejected the world card:
     send the log and the output of `scripts/lan-probe.ps1` from a PC on the same network.
   - Worlds (1) with an empty list is the account restriction described under "Using the app".
2. **The PS5 joins and can play.**
   - Expected log sequence: `Join request: … identity=none` → `Answering with N candidate(s)` →
     `Console reached the phone (ICE connected)` → `Console speaks protocol …` → stages
     `login`, `resource packs`, `start game`, `spawn`, `transfer` → `sent to minecraft.fa-fo.co.za:19132`.
   - The PS5 then reconnects to Geyser (accept the trust prompt the first time) and the Geyser
     console shows the player joining.
   - Note which line the log stops at if it fails. Stopping before "ICE connected" points at the
     LAN or the answer; stopping after "start game" points at the recorded templates; a failure
     after "transfer" is between the PS5 and your server (ports, 443/80, Geyser).
3. **Switching apps or locking the phone for 10+ minutes doesn't drop the session.**
   - Play for at least 10 minutes with the phone locked and a different app opened before locking.
     Gameplay doesn't use the phone, so this should never drop.
   - Then the real test of the service: still with the phone locked, leave the server on the PS5,
     go back to the Worlds list and join again. The world must still be listed and the join must work.
     If it isn't listed, fix the battery settings above.

## Troubleshooting

| Symptom | Likely cause | Fix |
| --- | --- | --- |
| "UDP port 7551 is in use" | Minecraft or Bedrock Together is running on the phone | Close them; the bridge retries every 5 s |
| No console under "On LAN list" | Phone and console on different networks, or isolation | Same Wi-Fi, not guest; disable AP/client isolation |
| Join times out before "ICE connected" | Wi-Fi blocks device-to-device UDP | Try the phone's hotspot; try Trickle/Both or Resend |
| Console loads, then "Unable to connect to world" after the transfer | Server ports, 443/80 dropped, or Geyser config | Run the `curl` check from outside; see router setup |
| Hangs after "start game" | Mojang changed a login packet | Update the templates (below) |
| "Connection refused on TCP 19132" | TCP not forwarded, or Geyser not running | Port forward TCP and UDP, Windows Firewall rules |
| "Server answered, but NetherNet signaling is not enabled" | Geyser on RakNet, or an old build | `transport: nethernet`, Geyser 1273+ |

## Keeping up with Minecraft updates

The only version-dependent part is the handful of server packets replayed before the Transfer,
recorded from 26.60 (protocol 2225) in
[`protocol/Templates.kt`](app/src/main/java/za/co/fafo/blockbridge/protocol/Templates.kt). If a
future update makes joins hang after "start game", take the new recordings from
[NetherNetProxy](https://github.com/FlowLabsWorks/NetherNetProxy) (`tools/protocolwatch/templates.json`;
its protocol watch flags changes) or re-record them as its `docs/UPDATING.md` describes, then
paste the hex into `Templates.kt`.

## Project layout

```
app/src/main/java/za/co/fafo/blockbridge/
  protocol/   discovery codec, ServerData, signals, SDP, Bedrock batches and hand-off (pure Kotlin, unit-tested)
  bridge/     UDP 7551 server, WebRTC console sessions (libwebrtc), engine, log
  service/    foreground service, locks, notification
  data/       saved servers and settings
  ui/         Compose screens: Home, Servers, Debug
docs/PROTOCOL_FINDINGS.md   research notes with sources
```

Licences of the code and data this builds on: [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).
