# Supacode Remote

An Android app that turns your phone into a terminal for
[Supacode](https://github.com/supabitapp/supacode), the macOS app that runs coding agents in
parallel Git worktrees. You see the Mac's repositories, worktrees and tabs, open a tab's live
terminal and type into it, and get a notification when an agent is waiting for you.

The app talks only to the remote access feature of a Supacode fork, through a relay you host
yourself on Cloudflare. Nothing listens on the Mac.

The app's UI is in Bulgarian.

| Sessions | Terminal | Suggest |
|---|---|---|
| ![Sessions list](docs/screenshots/sessions.png) | ![Terminal](docs/screenshots/terminal.png) | ![Suggest](docs/screenshots/suggest.png) |

The screenshots show the local mock host (`tools/mock-host.mjs`), not a real Mac.

## How it works

```
 Android phone                 Cloudflare                       Mac
+----------------+   WSS   +---------------------+   WSS   +------------------+
| Supacode       | ------> | relay Worker        | <------ | Supacode (fork)  |
| Remote         | /client | + Durable Object    |  /host  | remote access    |
|                | <------ | forwards messages,  | ------> | terminal tabs    |
+----------------+         | reports hostOnline  |         +------------------+
                           +---------------------+
```

- Both sides open an outgoing WebSocket to the relay: the phone to `/client`, the Mac to
  `/host`, each with its own bearer key.
- The relay forwards JSON messages between them and tells the phone whether the Mac is online.
- The Mac owns the terminals. The phone asks for the list, attaches to one tab at a time, gets
  the tab's output and sends keystrokes.

The wire protocol is
[`docs/remote-access-protocol.md`](https://github.com/idachev/supacode/blob/remote-access/docs/remote-access-protocol.md)
in the fork.

## Features

- **Sessions list that mirrors the Supacode sidebar**: Active (an agent or script is running),
  Pinned, your sidebar groups (collapsible), then ungrouped repositories. Each worktree shows its
  branch, custom title and agent badges (`claude · awaiting input`, `codex · busy`, …).
- **Live terminal at the Mac's size**: xterm.js renders the tab at the Mac's columns and rows and
  picks a font size that fits them. The client changes the size only on an explicit „Размер по
  този екран“ (resize to this screen): the Mac replies with the new `size` (or a `resize_failed`
  error), wakes a tab that was hidden on the Mac, and sends Ctrl+L to the terminal so a TUI
  redraws. A new tab opened from the client starts at the client's grid.
- **Input bar and key rows** (rarer keys in a second row behind „⋯“): type a line and send it with Enter, or use the keys: the live keys toggle,
  arrows, Esc, Tab, sticky Ctrl, ^C, ^L and Enter first; then ^R, ^P, ^N (command history), ^D, ^X, ^K, ^U, ^W, „Изчисти“ (clears the phone's scrollback and sends Ctrl+L, the
  nearest thing to ⌘K on the Mac), PgUp, PgDn, Home, End, Enter, `!` and `/`. PgUp/PgDn go to the
  program (Claude Code scrolls its own history with them); separate buttons scroll the phone's
  own scrollback.
- **Images**: pick from the gallery or paste an image. It waits as a thumbnail in the input field
  and goes out with the text when you press „Прати“ (send); with live keys on it goes at once. The
  phone shrinks it and drops its metadata, the Mac pastes its path, and Claude Code and Codex show
  `[Image #N]`. Needs Android 9 and a Mac that supports `image.paste`.
- **Thumbnails in the output**: images that Claude Code draws in the terminal (kitty graphics with
  Unicode placeholders) are shown in place. Tap one to open it full screen; an image sent from this phone
  opens in full size (kept in memory only), any other as the small copy from the output. The web app
  shows the thumbnails too, without the tap.
- **Close tab**: ✕ at the far right of the key row closes the tab on the Mac (`tab.close`, like
  ⌘W), always after a confirmation. Shown only when the Mac supports it.
- **Live keys**: a mode where every key from the phone keyboard goes to the terminal at once,
  for y/n prompts, agent menus and shell line editing.
- **Suggest**: asks the Mac for a few things to type next. The Mac runs `claude -p` locally and
  sends back short suggestions. A suggestion only fills the input field; it is never sent on its
  own.
- **Agent-waiting notifications** (off by default): a foreground service keeps the connection
  open in the background and notifies you when an agent in any tab starts waiting for input.
  Tapping the notification opens that terminal.

## Requirements

- The Supacode fork with remote access:
  [idachev/supacode, branch `remote-access`](https://github.com/idachev/supacode/tree/remote-access).
- Your own relay: a Cloudflare Worker from the fork's `remote-relay/` folder. The free plan is
  enough. Setup, keys, rotation and troubleshooting:
  [`docs/remote-access.md`](https://github.com/idachev/supacode/blob/remote-access/docs/remote-access.md).
- To build: JDK 17 and the Android SDK (platform 36). Android 7.0 (API 24) or newer on the
  phone.

## Build and install

```sh
./build-project.sh
```

It runs the unit tests and builds the signed release APK. The full Gradle output goes to
`./tmp/claude-logs/build-project-<date>-<time>.log`. The APK is
`app/build/outputs/apk/release/app-release.apk`.

Install it on a phone or emulator with USB debugging on:

```sh
adb install -r app/build/outputs/apk/release/app-release.apk
```

### Signing

Every APK that goes to a phone is a release build signed with **one** key, so an update installs
over the old app and keeps the connection key. A different key needs an uninstall first.

- Keystore: `~/.android/keystores/supacode-remote-release.jks` (outside git; `*.jks` is
  gitignored), alias `supacode-remote`, RSA 4096.
- Password: macOS Keychain, account `supacode-remote`, service `supacode-remote-android-keystore`
  (store and key password the same).
- `build-project.sh` exports `SUPACODE_REMOTE_KEYSTORE` and `SUPACODE_REMOTE_KEYSTORE_PASSWORD`;
  `app/build.gradle.kts` reads them. Without them `assembleRelease` stops with a clear message;
  there is no fallback to the debug key.
- Keep a copy of the `.jks` and its password in a password manager.

On another Mac, with your own key:

```sh
security add-generic-password -a supacode-remote -s supacode-remote-android-keystore -w '<password>'
```

```sh
keytool -genkeypair -keystore ~/.android/keystores/supacode-remote-release.jks -storetype PKCS12 -alias supacode-remote -keyalg RSA -keysize 4096 -validity 36500 -dname "CN=Supacode Remote"
```

`scripts/deploy-apk.sh` copies the APK into a folder that syncs to the phone (for example a
Dropbox folder). It reads the folder from `APK_DIR`, set in the environment or in the gitignored
`scripts/deploy-apk.local`:

```sh
APK_DIR="$HOME/Dropbox/<your folder>/supacode-remote"
```

The file is named `supacode-remote-<YYYYMMDD>-<HHMM>Z-<sha>.apk`: the build time in UTC and the
commit, the same values the setup screen shows. So you can see before installing whether the
phone already has this build.

## First run

1. Set up the relay and Supacode as described in the fork's `docs/remote-access.md`. Supacode
   writes the phone's connection key to `~/.config/supacode/remote-client-key.txt` on the Mac.
2. Open the app. On the setup screen ("Настройка"), paste the whole connection key into "Ключ за
   връзка" and tap "Запази и свържи". The key is `<relay host>/<client key>`, for example
   `relay.example.com/abcde-fghij-klmno-pqrst-uvwxy-z2345`. Without a scheme the app uses
   `https://` (`wss://` for the WebSocket).
3. The sessions list appears when the Mac is online. Tap a worktree, then a tab.
4. Optional: turn on "Известия, когато агент чака" for agent-waiting notifications.

## Security model

- **No relay address or keys in the APK or in this repository.** Both come only from the
  connection key you paste on the phone.
- The client key is stored encrypted with a key from the Android Keystore.
- The relay stores only SHA-256 hashes of the host key and the client key (as Worker secrets)
  and compares them in constant time. Keys are 30 random symbols (150 bits).
- The relay limits connection attempts to 20 per IP per minute. Five wrong keys from one IP
  within 10 minutes block that IP for an hour. A relay on your own domain can add a Cloudflare
  WAF rate limiting rule in front of the Worker.
- The relay forwards messages without storing them. Traffic between the phone, the relay and
  the Mac is TLS. The app also accepts an explicit `http://` connection key, but only for the
  local mock below; never use one for a real relay.
- If the phone is lost, rotate the keys (see "Rotate the keys" in the fork's
  `docs/remote-access.md`); the old key stops working at once.

## Local testing without a Mac or Cloudflare

`tools/mock-host.mjs` plays both the relay and the Mac: the same `/client` path, the same
`401` for a wrong key, a sample sidebar, and real local shells as tabs (through `node-pty`).

```sh
cd tools && npm install && node mock-host.mjs
```

It listens on port 8787 with the key `test-key`. In the Android emulator, use the connection key
`http://10.0.2.2:8787/test-key`. A connection key with an explicit `http://` scheme is used as
is; that is why the app allows cleartext traffic.

The mock logs every input as text and hex. Lines typed in a tab trigger test cases:
`mock-resize` (the Mac changes the grid size), `mock-offline` (the Mac goes away for 5 s),
`mock-await` and `mock-busy` (the tab's agent starts or stops waiting, for notifications).

The tabs are real shells in the mock's working directory and `$HOME`, so do not share
screenshots of them without checking what they show.

## Web app for a laptop

`web/` is a local web app that does what the phone app does, for a laptop with a full keyboard
and trackpad. A small Node server on `127.0.0.1` holds the connection key and talks to the relay
and to the Mac's LAN endpoint exactly like the phone (browsers cannot send the `Authorization`
header on a WebSocket or pin a self-signed certificate). The browser page shows the sessions
list and one terminal tab and talks only to that local server.

```sh
web/run.sh               # npm install when needed, then http://localhost:8790 opens
PORT=8791 web/run.sh     # another port; --no-open skips the browser
cd web && npm test       # Node tests, including tests against tools/mock-host.mjs; files run in parallel
```

To have it as an app with its own window and icon, run it at login (`web/login-agent.sh install`), open
http://localhost:8790 and install it: in Chrome with the install icon in the address bar (or ⋮ →
Cast, save and share → Install page as app), in Safari with File → Add to Dock. The app is only the
window; the server must be running. Only one window controls the Mac at a time.

The connection key is stored in `~/.config/supacode-remote-web/config.json` (mode 0600). The
tab keeps the Mac's size and the font fits the window; a new tab starts at the size that fits
the window. Keyboard shortcuts use Ctrl+⌘ (press `?` in the top bar). Design:
[`docs/plans/2026-11-10-web-app-design.md`](docs/plans/2026-11-10-web-app-design.md).

## Project layout

```
app/src/main/kotlin/com/idachev/supacoderemote/
  protocol/    wire messages (kotlinx.serialization), connection key parsing, terminal bytes
  relay/       RelayClient: the WebSocket, reconnects, keepalive, host sessions
  sessions/    the sessions list and its sidebar sections
  terminal/    terminal view model, input bar, key row, live keys
  alerts/      agent-waiting tracker, notifications, background watch service
  settings/    connection settings, encrypted with the Android Keystore
  ui/          Compose screens: setup, sessions, worktree, terminal
app/src/main/assets/terminal/   xterm.js 5.5.0 and the page around it (no CDN at runtime)
app/src/test/                   unit tests
tools/mock-host.mjs             local mock of the relay and the Mac
scripts/deploy-apk.sh           copies the release APK to a folder that syncs to the phone
docs/CONTEXT.md                 the project's vocabulary (Bulgarian)
CLAUDE.md                       working rules for development (Bulgarian)
```

Stack: Kotlin, Jetpack Compose with Material 3, Navigation 3, OkHttp WebSockets,
kotlinx.serialization. Dependency injection is manual (`AppContainer`).

## Status

A personal project. It is built and used as debug builds only and is not published on Google
Play. Protocol version 1 is still evolving together with the fork's `remote-access` branch.

## License

MIT, see [LICENSE](LICENSE).

Supacode and its remote access relay (in the fork) are a separate project under Supacode's own
license, FSL-1.1-ALv2. This license covers only this Android app.
