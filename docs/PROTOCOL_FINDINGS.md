# Block Bridge: protocol findings (Step 1)

Researched 14 Nov 2026 for Bedrock 26.60 (protocol 2225). Sources are linked inline; "verified"
means read in the current source code, not just in a write-up.

**Bottom line:** neither option A (signaling bridge) nor option B (full relay) works against Geyser.
The working design is a third one, **C: a tiny LAN host that hands each console off with a Transfer
packet**. The phone advertises the server, accepts the console's LAN join, plays a few seconds of a
fake world, then sends a Transfer to `minecraft.fa-fo.co.za:19132`. The console then joins Geyser
directly, as a remote server, with its own Microsoft identity. After that the phone is no longer
involved.

---

## 1. LAN discovery (UDP 7551). Your understanding is correct, with layout updates

Verified in [go-nethernet `discovery/`](https://github.com/df-mc/go-nethernet/tree/main/discovery)
(commits up to 4 Nov 2026) and CloudburstMC's
[`NetherNetDiscovery.java`](https://github.com/CloudburstMC/Network/blob/nethernet/transport-nethernet/src/main/java/org/cloudburstmc/netty/channel/nethernet/signaling/NetherNetDiscovery.java),
the library Geyser uses.
The [df-mc/nethernet-spec](https://github.com/df-mc/nethernet-spec) README was written against
v1.20.50 and its ServerData layout is **out of date**.

**Wire format**

```
datagram  = HMAC-SHA256(key, payload) [32 bytes] || AES-256-ECB-PKCS7(key, payload)
key       = SHA-256( uint64 0xdeadbeef, little-endian → ef be ad de 00 00 00 00 )
payload   = u16le length | u16le packetId | u64le senderId | 8 zero bytes | body
```

- The checksum is computed over the **plaintext** payload, and the same key is used for HMAC and AES.
- `length` counts the whole payload, including its own 2 bytes. Older senders exclude it, and
  receivers accept both. Payloads shorter than the declared length are dropped.
- Clients broadcast a Request every 2 s. A world stays listed for 5 s after its last Response, and
  peers' addresses are kept for about 1 min.

| id | packet   | body |
|----|----------|------|
| 0  | Request  | empty |
| 1  | Response | `u32le len` + **hex text** of ServerData. Receivers ignore `len` and read to the end |
| 2  | Message  | `u64le recipientId` + `u32le len` + signal text. Vanilla caps the declared `len` at **1140** but sends all the data |

**ServerData, version 7** (varints are zig-zag `varint32`, strings are `varuint32` length + UTF-8):

```
u8 version=7 | string serverName | varint protocol | string version | string levelName
| varint players | varint maxPlayers | varint gameType | bool editorWorld | bool hardcore
| bool acceptsOnlineAuth | bool acceptsSelfSignedAuth | string nonce | varint connectionType(=4 LAN)
```

Known-good byte vector (from go-nethernet's
[`server_data_test.go`](https://github.com/df-mc/go-nethernet/blob/main/discovery/server_data_test.go)):
`07 06"server" 8A22 07"1.26.50" 05"world" 02 10 04 00 01 01 01 05"nonce" 08`, which encodes
protocol 2181, 1/8 players, Adventure mode, hardcore, online auth, self-signed auth, nonce "nonce"
and type 4. No published *encrypted* packet vectors exist, so the unit tests will use this vector,
an independently computed key, and packets captured in debug mode.

## 2. LAN signaling

Signals travel inside Message packets as `TYPE connectionId data`
([`signal.go`](https://github.com/df-mc/go-nethernet/blob/main/signal.go)):

| type | data |
|------|------|
| `CONNECTREQUEST`  | console's SDP offer (it is the ICE-controlling agent) |
| `CONNECTRESPONSE` | host's SDP answer |
| `CANDIDATEADD`    | one `candidate:…` line (trickle ICE) |
| `CONNECTERROR`    | numeric error code (e.g. 37 = `IdentityNotAllowed`) |

Two facts decide the architecture. Both were observed on Xbox 26.60 by
[FlowLabsWorks/NetherNetProxy](https://github.com/FlowLabsWorks/NetherNetProxy/blob/main/docs/HOW-IT-WORKS.md)
(MIT, tested):

1. **A console joining a LAN world sends its offer without `a=identity`**, so it carries no
   Microsoft identity.
2. **The console silently drops LAN answers larger than about 1140 bytes.** A vanilla answer with a
   host identity is too big, so a LAN host has to answer without one (about 700 bytes).

After ICE, DTLS and SCTP, the console opens `ReliableDataChannel` and `UnreliableDataChannel`.
Each message is `u8 remainingSegments` + a Bedrock batch with no `0xFE` prefix and no Bedrock-level
encryption.

## 3. Direct join by address (HTTP signaling, what Geyser implements)

Verified in Geyser's
[`NetherNetServer.java`](https://github.com/GeyserMC/Geyser/blob/master/core/src/main/java/org/geysermc/geyser/network/bedrock/nethernet/NetherNetServer.java),
Cloudburst's
[`NetherNetHTTPServerSignaling.java`](https://github.com/CloudburstMC/Network/blob/nethernet/transport-nethernet/src/main/java/org/cloudburstmc/netty/channel/nethernet/signaling/NetherNetHTTPServerSignaling.java)
and go-nethernet's [`endpoint/`](https://github.com/df-mc/go-nethernet/tree/main/endpoint), which
agree with each other.

- `GET /v1/join?version=…&protocol=…&platform=…&id=…` returns `200 application/json`
  `{"name","protocol","version","level","players","maxPlayers","gameType"}`. This is the status
  ping, and it is how the app will show MOTD, version, players and latency.
- `POST /v1/join/{networkId}`, `Content-Type: application/sdp`, has the offer as its body. It returns
  `200 application/sdp` with a **signed answer that has every candidate inline**: no trickle, one
  round trip. Refusals are bare status codes (400, 404, 413, 502, 503 and so on).
- **The offer must carry a valid `a=identity`.** Geyser refuses offers that have none ("the offer
  carries no identity assertion"). With `validate-bedrock-login: true` the token must be signed by
  Minecraft's auth service, and the login chain must then match that key.
- The client tries URLs in this order. For port 19132 it requests `https://host:19132` and
  `https://host` (443) together, then `http://host:19132` and `http://host` (80). The first 2xx
  wins. **If nothing answers in about 6 s the join fails**, because 26.60 has no RakNet fallback.
  A port that silently drops packets stalls the whole sequence.
- Plain HTTP causes a one-time "trust on first use" prompt. HTTPS with a trusted certificate does not.
  **Update, Dec 2026:** from 1.26.70, consoles refuse plain HTTP, so HTTPS is required
  ([Geyser #6973](https://github.com/GeyserMC/Geyser/issues/6973)).

## 4. Bedrock Together

I found no evidence of a NetherNet-capable release. The newest listed builds are 1.26.40.x from
August 2026 ([apkmirror](https://www.apkmirror.com/?p=15169400)). Its approach answers RakNet pings
on UDP 19132 and relays UDP, and a 26.60 client no longer speaks RakNet. The
[bedrockproxy PR #3](https://github.com/paddedhelmets/bedrockproxy/pull/3) confirms that RakNet-style
LAN proxies are not found on 26.60. [Space-Node](https://space-node.net/blog/minecraft-console-join-server-switch-2-xbox-ps5-bedrock-26-60)
(27 Oct 2026) lists LAN relay apps as "unconfirmed". Tools that do support 26.60 consoles:
NetherNetProxy (LAN plus Transfer, Xbox tested), MC LAN Proxy 6.1 (also a hand-off, not
console-confirmed), BedrockConnect 1.72.0 (DNS), and MCXboxBroadcast build 160 (Friends tab).
**PlayStation is untested in every one of them.**

## 5. Architecture

**A, signaling bridge: not feasible with Geyser.**
1. The console's LAN offer has no identity, and Geyser's HTTP signaling rejects identity-less offers.
   The phone cannot add a valid one: it would need a Minecraft-signed token for the *console's*
   key. Forging a self-signed one only passes with `validate-bedrock-login: false`, which lets anyone
   join under any name and breaks Floodgate.
2. Geyser's answer carries its identity plus inline candidates, so it is over the roughly 1140-byte
   LAN limit and the console would drop it. Stripping the identity changes nothing about point 1.

**B, full relay: not feasible either.** The phone would end the console's DTLS session, so Geyser
would see the phone as the client. Geyser then needs the phone's own Microsoft identity, which
means every friend appears as one account, or validation turned off. It also puts all gameplay
through the phone, which is the fragility you are trying to get rid of.

**C, LAN host plus Transfer (recommended).**

```
PS5 ──UDP 7551 discovery + LAN signaling──▶ phone (tiny LAN host, ~3 s per join)
phone ──Bedrock Transfer(minecraft.fa-fo.co.za:19132)──▶ PS5
PS5 ──HTTP signaling TCP 19132 + WebRTC UDP 19132, own identity──▶ Geyser (direct)
```

- The phone handles discovery and LAN signaling, answers as an ICE agent, runs DTLS and SCTP, and
  plays the minimal handshake: NetworkSettings, PlayStatus, ResourcePacks, StartGame, ChunkRadius,
  Spawn and then Transfer. NetherNetProxy's recorded protocol-2225 templates can be ported under
  its MIT licence.
- Gameplay never touches the phone. A locked or backgrounded phone cannot drop a session in
  progress. The bridge only matters for new joins and rejoins.
- Costs: the console loads twice per join. Templates are tied to the protocol version and will need
  re-recording when Mojang changes those packets. The phone cannot see disconnects after the
  hand-off, so "consoles using this phone" becomes hand-offs in progress and completed, plus the
  server's player count.

**WebRTC stack on Android for C.** I recommend **libwebrtc**
(`io.getstream:stream-webrtc-android`, Apache-2.0, Maven Central). It is one Gradle dependency, a
full ICE/DTLS/SCTP stack, and builds in Android Studio with nothing else to install. Its answer gets
trimmed to stay under 1140 bytes. It adds roughly 10 MB per ABI, and ABI splits keep each APK
smaller. The alternatives are pion through gomobile, which is NetherNetProxy's proven stack but
needs Go and gomobile to build, and a hand-written SCTP stack in Kotlin, which is the smallest but
risky without a console to test against.

### Unknowns only testing can settle

1. The PS5 lists the phone's world under Friends → LAN Games. This depends on Android broadcast
   reception with the multicast lock, Wi-Fi client isolation or guest networks, and Doze.
2. The PS5 accepts libwebrtc's trimmed answer: DTLS role `active`, size under 1140 bytes.
3. The PS5 honours a Transfer from a LAN world after the replayed StartGame sequence. This is
   proven only on Xbox.
4. The protocol-2225 templates match your friends' exact build (26.60 and 26.61 tested by
   NetherNetProxy).
5. The PS5 completes the direct join: the TOFU prompt on plain HTTP, port 443/80 behaviour on your
   WAN, and Geyser accepting its identity (Geyser build 1273+ needed for 26.60).
6. Media through nginx `stream` UDP versus a plain NAT port forward, and NAT reflection when you
   test from inside your own network.

## 6. Server side (Step 3 preview)

- **Open / forward to the Geyser PC:** TCP 19132 (signaling) and UDP 19132 (WebRTC; Geyser pins ICE
  to one UDP port when `webrtc-port: 0`). Allow both for Geyser's `java.exe` in Windows Firewall.
- **Ports 443 and 80 on the WAN must answer or refuse quickly.** OPNsense silently drops by default,
  which stalls the client's probe sequence. Either add WAN *Reject* rules (TCP RST) for 443 and 80, or
  better, serve Geyser's signaling over HTTPS (`bedrock.signaling.builtin.https`, e.g. a Let's Encrypt
  cert for `minecraft.fa-fo.co.za`). HTTPS also removes the trust prompt.
- **Geyser `config.yml`:**
  ```yaml
  bedrock:
    address: 0.0.0.0
    port: 19132
    webrtc-port: 0            # UDP media on 19132 too
    transport: nethernet
    signaling:
      mode: builtin
      advertise-addresses: [ "minecraft.fa-fo.co.za:19132" ]  # resolved at startup; restart if your IP changes
      stun-discovery: true
      builtin:
        https: { certificate: "", private-key: "", password: "" }   # fill in to enable HTTPS
  advanced:
    bedrock:
      validate-bedrock-login: true
      haproxy-protocol-whitelisted-ips: [ "<OPNsense LAN IP>" ]  # only if nginx sends proxy_protocol on TCP
      nethernet-debug: true     # while testing
  ```
  Set `advertise-addresses` explicitly. STUN would report OPNsense's randomized outbound port, which
  inbound traffic cannot reach.
- **nginx `stream`:** the TCP side works well with `proxy_protocol on;` plus the whitelist above.
  Without it, every player shares the router's IP and runs into signaling's per-address connection
  limit. For **UDP, a NAT port forward is preferable** to nginx: it keeps players' real addresses and
  avoids proxy session timeouts. Full configs will go in the README.
