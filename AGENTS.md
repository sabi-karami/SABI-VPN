# SABI-VPN: read before changing anything

Things that have already broken more than once. Each one has a fix in the
code; break it again and the user sees the same bug again.

## Exit certificates: "the certificate at <ip> does not verify"

Providers move their exits to new CAs, and older Android phones lack newer
public roots. Go does not fetch a root the phone's store lacks. This has
already happened three times: Surfshark (Sectigo R46), Firefox/Fastly (Sectigo
E46), then Firefox/Fastly again (GlobalSign Root E46).

- Do not fix it by adding one root. The Go core already embeds Mozilla's whole
  bundle, `mobile/core/roots/mozilla-bundle.pem`, on top of the phone's store
  (`roots.go`). If a provider's root is missing from it, refresh the bundle
  from https://curl.se/ca/cacert.pem.
- Add every root a provider is known to chain to (its SHA-256) to
  `TestExitRootsCarryProvidersRoots` in `mobile/core/roots_test.go`.
- Desktop: `core/ovpn-proxy.py` `FASTLY_ROOT` carries the Fastly roots. Python
  on Windows sees only roots already in the store, so a new Fastly root goes
  there too.
- See what an exit serves: `openssl s_client -connect <ip>:<port> -servername
  <name> -alpn http/1.1 -showcerts`. Prove a fix with the embedded roots alone,
  without the system store. That is an old phone's worst case.

Details and history: `note.md`, "Exit certificates".

## Firefox VPN on Android

- `api.accounts.firefox.com` (Fastly) answers Go's TLS client with an empty
  406, whatever the headers. The account calls go through Android's own HTTPS
  (`PlatformHttps.kt`, wired in by `mobile/core/fxhttps.go`). Do not move them
  back into Go, and do not disguise Go as a browser.
- In `FirefoxLogin.kt`, never run the session trade inside the
  `LaunchedEffect(phase)` that sets `phase`: changing the key cancels it, and
  the window hangs on "Signed in as".
- `vpn.mozilla.org` and the server list do answer Go.

## Proton VPN

- The port is part of the exit (`.pv.<port>.` in the config's name). In Go
  dial with `Server.ProxyPort()` or `ExitPort(provider, file)`, never
  `ProxyPortFor("proton")`. The name must be sent: no SNI, no handshake.
- The proxy login lasts ten minutes and Proton replaces both session tokens at
  every refresh. Keep the new session before using it, and never copy one
  session to a second device: for a TV the phone signs in once more, sends
  that session and keeps none of it (`protonToTv` in `SabiVpnCore.kt`).
- Sign-in goes as `Other`; only the request for the proxy login goes as the
  browser extension (`APP_VERSION` in `app/proton.py`, `protonExtension` in
  `mobile/core/proton.go`: change both together). The user agreed to that one.
- Proton has a free list (tier 0) and a paid one, and they share no server. An
  account is given only its own. Which one is on disk is in
  `proton-fleet.json`; anything that changes the account in use has to fetch
  again when it does not match (`_other_list` in `app/main.py`, `fitsFleet` in
  `SabiVpnCore.kt`).

## Windscribe and its servers' names

Whether a Windscribe server has to be named depends on the line. On one line in
Iran uploads never finished without the name; on another every handshake with
`.totallyacdn.com` in it got the filter's page back, and uploads were fine
without it (both measured 2026-12-26, `NAMED_EXITS` in `core/ovpn-proxy.py`).

- `Exit.connect` tries the name, then goes without, and remembers that for the
  line. A cut name comes in three ways and all three must fall back: hung up,
  answered in plain text (TLS says "wrong version number"), or silence.
- Anything with no second try (the phone file, `app/phoneexport.py`) must not
  send the name.

## The desktop app on Linux

One copy of the page and the engine serves both systems. `app/lin` puts Linux
versions of the Windows modules in place, and `app/build_deb.py` makes the
package.

- Reword a sentence with "Windows" in it, or a line `FRAMES` names, and
  `app/lin/wording.py` needs the same change: the build and `lin-test.py` stop
  on text that is no longer there. A new sentence that says "Windows" needs an
  entry of its own.
- A new call into Windows (ctypes, winreg, PowerShell) needs a stand-in in
  `app/lin/host.py` or `gtkwin.py`. A new function in `winwindow.py` needs one
  of the same name in `gtkwin.py`.
- Leave nothing of pywebview's `js/` out of the package. Without its
  `lib/polyfill.js` the scripts load in the order the disk lists them, and on
  some machines the window came up empty.
- pywebview gives WebKit a script's length in letters where bytes are meant.
  `gtkwin.whole()` makes up for it. A script sent any other way does not run
  once it holds more than a few letters past ASCII, such as a Persian name.
- GTK is touched from its own thread only: `gtkwin.on_main()`.
- A page with a transparent root gets the body's background over all of it,
  corners included (`lin/ui/card.css`).
- WebKit drops a click when the words under the pointer change between press
  and release, which a running test does several times a second (STOP? then
  took several presses). `lin/ui/clicks.js` sends those clicks itself.
- Proton's captcha is a second view in the same window there, not a process.
  It must stay inside the window: the user turned down a window of its own.
- Only `root_helper.py` runs as root. Give it no command, path or address it
  does not check itself.
- Try it in a container before saying it works: install the .deb on Ubuntu
  24.04, then `relay --demo` under Xvfb. The adapter needs
  `--cap-add NET_ADMIN --device /dev/net/tun`, and has the container's own
  network to break rather than this PC's.

## Sharing the connection

- There is no password, and the user does not want one back: Android's Wi-Fi
  settings have nowhere to put it. A new device's connections are held until
  the person allows it (`Guests` in `core/ovpn-proxy.py`, `mobile/core/guests.go`:
  change both together).
- Nothing may listen beyond the loopback without that question. The worker
  refuses without `--guests`, and `LANProxy.Start` without its `Guests`.
- Desktop remembers a device by hardware address and IP together; behind a
  repeater many devices show one hardware address. Android cannot read them,
  so there an answer lasts until sharing is turned off.
- A television shows no notification over what is playing, so `ShareGuests`
  says it in a toast there, and SABI-VPN asks once it is open (`TvGuest`). Its
  question starts on Don't allow and takes no press for the first 0.7 s: it
  comes up under a remote somebody is using.
- What a device says it is (its User-Agent) is shown only as one of our own
  words, never as the device wrote it.

## Pinning on a filtered line (Android)

Surfshark, NordVPN, Proton and every DoH resolver are blocked in Iran, so
`core.Fetch` tries in this order: the live tunnel, the plain line, then an exit
of an account that already works (`helper.go`).

- Firefox's pass never goes by the helper, or it would wait for itself.
  Proton's exits are never the helper: its login needs Proton's own API.
- The helper opens few connections (`throughFew`, `sparing` in `pin.go`). More
  than about five at once and the exit answers 407 to all of them.
- `fleet.json` is the public list used when a provider does not answer. The
  app carries one and renews it from the branch `fleet` of this repo, written
  by `.github/workflows/fleet.yml`. Installed apps have that address built in:
  do not rename the branch or the file.
- A new class Go calls into for this needs its `-keep` line too, as below.

## The tunnel on Android

- sing-tun never tells its reader to stop, so the VPN stayed up after
  Disconnect until the next packet. `tunnel_leave.go` does it. Its test runs
  only with `-tags with_gvisor`. Drop the file once sing-tun does this itself.
- A killed process takes the VpnService with it for good, sticky or not (seen
  on Android 9 and 15). `ComebackReceiver.kt` brings a TV's connection back by
  an alarm. A phone's is not brought back.

## The log (Android)

`mobile/core/journal.go` keeps it, `flow.go` writes a line for each connection,
`diagnose.go` is Test sites, and the screen is `LogText` in `ui/Log.kt`.

- A line that names a site or an app is written with `sites` true. It stays in
  memory and never reaches the disk.
- Kotlin's lines go through `com.sabi.vpn.Log`, not `android.util.Log`, and
  are written to disk, so they must not name a site.
- The case it is for has no error: a connection that opened, sent and got
  nothing back (NO ANSWER AT ALL in `flow.go`). Keep that a warning.
- Test sites opens one connection at a time: more, and the exit answers 407.
- The file somebody shares names sites on purpose. The GitHub report
  (`Report.kt`) is public and must not: do not put the log in it.

## Android TV

- Google's home screen shows one icon for an app, whatever the manifest says.
  Quick connect is therefore a row of cards there (`HomeRow.kt`, pictures from
  `CardArt.kt`); `QuickActivity`'s own icon is for other home screens.
- Take the focus ring from `onFocusChanged`, never from an interaction source:
  a button focused as its screen opens had it before anything was listening.
- After a `Z` in an icon's path use an absolute `M`. Android takes a relative
  one from the wrong point, and draws a spike.
- A country is shown as its own land (`LandArt.kt`, `ui/tv/TvLand.kt`): the
  user chose it, and turned down a globe, an orb and a flag in a disc. The
  pictures in `assets/land` are made, not drawn: `android/land/ground.py`, then
  `render.py` in Blender, then `pack.py`. A new country with a flag needs all
  three, and a provider's town that is not found goes in `TOWNS` in
  `ground.py`; `LandTest` fails for either.
- `assets/land/CREDITS.txt` and the lines on the About page are what the makers
  of the height data ask for. They stay as long as the pictures do.
- What the remote is on is filled with `LIT` and its words turn dark. A row or
  a field has a ring instead.
- Calling `read_factory_settings` in Blender forgets the graphics card, and it
  goes on without a word on the processor, five times slower.

## Releasing

One tag, `v0.5.0`, is one release with every app in it: the Windows zip, the
APK and the Ubuntu .deb (`.github/workflows/release.yml`). The tag must match
`versionName` in `android/app/build.gradle.kts`, `versionCode` goes up by one,
and `whatsnew.json` needs an entry for each app: 12 lines of 300 letters at
most, the apps cut the rest.

- Installed apps find an update by the tag and the file names
  (`app/updates.py`, `app/lin/host.py`, `Updates.kt`). Rename a file and they
  stop hearing of new versions.
- Copies from before 0.5.0 know only `desktop-v*` and `android-v*`. The two
  releases `desktop-v0.5.0` and `android-v0.5.0` are there for them: never
  delete them.
- The apps ask for the repository by its number.

A new class that Go calls into needs a
`-keep class * implements relay.<Interface>` line in
`android/app/proguard-rules.pro`, or R8 strips it from the release build.
