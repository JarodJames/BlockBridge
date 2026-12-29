# Google Play release details

Draft answers for Play Console, in the order Play Console asks for them. Replace every
`[FILL IN: …]`, then paste. Character limits are Play's; the drafts fit inside them.

Default language: **English (South Africa) – en-ZA**.

---

## 1. Create app

| Field | Value |
| --- | --- |
| App name | Block Bridge |
| Package name | `za.co.dumbdumbdatacenter.blockbridge` (can never be changed) |
| Default language | English – en-ZA |
| App or game | App |
| Free or paid | Free |

---

## 2. Release (Testing → Closed testing, then Production)

**Upload:** `app/build/outputs/bundle/release/app-release.aab` (build it with `gradlew bundleRelease`).

**Release name** (only you see this):

```
1.3.1 (12)
```

**Release notes** (max 500 characters):

```
<en-ZA>
• Connects by itself when you open the app, and stops when you leave it.
• Nothing runs in the background any more: no notification and no battery settings to change.
• Tells you when a console has been sent to the server, so you know you can close the app.
• Adds a link to the privacy policy on the Home screen.
No ads, no accounts, no tracking.
</en-ZA>
```

**Closed test (new personal developer accounts only):** at least 12 testers must stay opted in
for 14 days in a row before you can apply for production. Tester list:
`[FILL IN: Google account emails of 12+ friends, or a Google Group]`.

**App signing:** see the end of this file.

---

## 3. Store listing (Grow users → Store presence → Main store listing)

**App name** (max 30): `Block Bridge`

**Short description** (max 80):

```
Join your own Bedrock server from PlayStation, Xbox or Switch over Wi-Fi
```

**Full description** (max 4000):

```
Play on your own Minecraft Bedrock server from a console. Consoles have no "Add Server" button, so Block Bridge makes your server show up as a LAN world in Play → Worlds on PlayStation, Xbox and Nintendo Switch. All you need is your phone and console on the same Wi-Fi.

HOW IT WORKS
1. Add your server's address and port in the app.
2. Tap Connect. After the first time, the app connects by itself when you open it.
3. On the console, open Minecraft, go to Play → Worlds and pick your server.
4. Keep the app open until it says the console was sent to the server. Then you can close it.

The console loads twice: once to reach your phone, then again as it moves to your real server, signed in with its own account. Gameplay never goes through your phone, so locking it or using other apps won't interrupt a game. Open Block Bridge again whenever someone else wants to join.

WHAT YOU NEED
• A Bedrock server that accepts NetherNet (WebRTC) connections, for example Geyser with "transport: nethernet". Older RakNet-only servers will not work.
<<<<<<< Updated upstream
• For consoles on Minecraft 1.26.70 or newer, the server must use HTTPS with a trusted certificate.
• The phone and the console on the same Wi-Fi network (guest networks and "client isolation" block it). The console can also join the phone's hotspot.
=======
• Your phone and console on the same Wi-Fi network. Guest networks and "client isolation" block the connection. The console can also join your phone's hotspot.
• A console account that is allowed to play multiplayer.
>>>>>>> Stashed changes

FEATURES
• Save several servers and choose a home server
• See whether a server is online, plus its version, player count and latency
• See which consoles are looking for games and which have joined
• Connect to your home server from a launcher shortcut
• Share a debug log if a console won't connect
• Nothing runs in the background

PRIVACY
No ads, no accounts, no analytics and no trackers. Block Bridge talks only to consoles on your Wi-Fi and to the servers you add.

Block Bridge does not include or host a server. You need the address of one you run or are allowed to join.

NOT AN OFFICIAL MINECRAFT PRODUCT. NOT APPROVED BY OR ASSOCIATED WITH MOJANG OR MICROSOFT. PlayStation is a trademark of Sony Interactive Entertainment Inc. Xbox is a trademark of Microsoft Corporation. Nintendo Switch is a trademark of Nintendo.
```

**Graphics** (the icon and feature graphic are in `play-store/`; regenerate them with
`scripts/make-store-graphics.ps1`):

| Asset | Size | File |
| --- | --- | --- |
| App icon | 512 × 512 PNG, 32-bit, max 1 MB | `play-store/icon-512.png` |
| Feature graphic | 1024 × 500, JPEG or 24-bit PNG | `play-store/feature-graphic.png` |
| Phone screenshots | 2–8, 16:9 or 9:16, 320–3840 px on each side, JPEG or 24-bit PNG | `play-store/screenshots/1-home.png` … `5-dark.png` (1080 × 1920), in that order |

Don't use Minecraft gameplay, console logos or controller-button symbols as the main artwork.

---

## 4. Store settings (Grow users → Store presence → Store settings)

| Field | Value |
| --- | --- |
| App category | Tools |
| Tags (up to 5) | `[FILL IN: pick from Play's list, e.g. "Tools", "Network"]` |
| Email address (public) | `block_bridge_support@fa-fo.co.za` |
| Phone number | Leave empty |
| Website | `[FILL IN: optional, e.g. https://fa-fo.co.za]` |

---

## 5. App content (Policy and programs → App content)

### Privacy policy

URL: `https://blockbridgeprivacy.fa-fo.co.za/`

The page is [block-bridge-privacy-policy.html](../play-store/block-bridge-privacy-policy.html). It is
published on your own website, so upload it again after every change. It must open for anyone, without a login or
regional blocking. Put the same URL in `privacy_policy_url` in `app/src/main/res/values/strings.xml`,
which the **Privacy policy** link on the Home screen opens.

### Ads

**No, my app does not contain ads.**

### App access

**All functionality in my app is available without any access restrictions.** (No login.)

### Content ratings (IARC questionnaire)

| Question | Answer |
| --- | --- |
| Email for the rating certificate | `[FILL IN]` |
| Category | All other app types |
| Violence, fear, sexuality, language, controlled substances, crude humour | No |
| Does the app allow users to interact or exchange content? | No. The app has no chat or user content; consoles connect to a game server, not to the app |
| Does the app share the user's current physical location with other users? | No |
| Does the app allow purchases of digital goods? | No |
| Gambling or simulated gambling | No |
| Is the app a web browser or search engine? | No |

Expected result: rated for everyone (e.g. IARC 3+ / PEGI 3).

### Target audience and content

| Field | Value |
| --- | --- |
| Target age groups | 13–15, 16–17, 18 and over |
| Could the app unintentionally appeal to children? | No. Plain utility design, no cartoon characters or child-oriented artwork |

Choosing 13+ keeps the app out of the Families programme. If you want under-13s, the app would
have to meet Google's Families policy, which Play reviews under stricter rules. The privacy policy says
the app is for people aged 13 and over, so update its Children section if you ever change these ages.

### Data safety

| Question | Answer |
| --- | --- |
| Does your app collect or share any of the required user data types? | **No** |
| Account deletion | Not applicable: the app has no accounts |

Why "No" is accurate: the app sends no user data to you, and has no analytics, ads or crash-reporting
libraries. Server addresses and settings stay on the phone (backups are off). The status check goes only
to servers the user adds themselves; like any connection, it shows them the phone's IP address. The debug log only leaves the phone when the user shares it
through Android's share sheet, which Play doesn't count as collection.

### Government apps, financial features, health, news

All **No / not applicable**.

### Foreground service permissions and battery optimisation

**Not applicable** from 1.3.0: the app has no foreground service and doesn't ask to ignore battery
optimisation, so it needs no declaration or video. If Play Console still asks for the foreground
service declaration, an older version is still active on one of the tracks.

---

## 6. App signing (first upload)

Play asks how to sign the app:

- **Let Google create and manage the app signing key** (default). Friends who installed an APK you
  shared must uninstall it before installing from Play.
- **Use your own key**: upload `blockbridge-release.jks` with Play's PEPK tool. Shared APKs and
  Play installs then update each other.

Either way, `blockbridge-release.jks` is the upload key. Back it up, with its password, somewhere
outside this PC.

---

## Before you press "Send for review"

- [ ] Installed this exact version on a phone and a console joined
- [ ] Latest privacy policy uploaded, and its URL pasted into Play Console
- [ ] GitHub repo made public with a licence (the privacy policy links to it as open source)
- [ ] `privacy_policy_url` in `strings.xml` matches that URL, and the link
      on the Home screen opens it
- [ ] Icon, feature graphic and at least 2 screenshots uploaded
- [ ] Every section on the App content page shows a green tick
- [ ] Closed test running with 12+ testers for 14 days (personal accounts)
