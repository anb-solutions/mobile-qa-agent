# Security model

The goal: an agent can use the apps you chose, in the way you chose, and nothing else on the phone.
This page describes what the proof of concept enforces today, what it does not, and what to do meanwhile.

## Who can do what

| Party | Can | Cannot |
|---|---|---|
| **Phone owner** | Grant and revoke apps and modes; stop access; read the log | — |
| **Agent** (with an agent key) | Call the tools; act within the granted apps and modes | Change grants; see or touch other apps; learn which other apps are open |
| **Relay** | Forward calls; see their contents (see "Not yet") | Change grants; act on its own beyond forwarding calls |
| **Someone with the device token** | Pose as your phone to the relay | Read or control your phone |

## Enforced today

**Permissions live on the phone.** Grants are stored only in the app. The relay and the agents never
hold them, so a compromised relay or a leaked agent key cannot widen access.

**Deny by default.** Every app starts Off. An Off app cannot be opened, read, screenshotted or touched.

**Checked against reality, on every call.** The gate (`android/core/.../ScopeGate.kt`) runs before
anything is read or touched and judges the app actually in front, not the app the agent says it is using.
`read_screen` re-checks the window it actually read; `screenshot` re-checks the app in front after
capturing and discards the image if it changed.

**No leaking what else is on the phone.** Refusals about the app in front never name it, and
`list_apps` returns only granted apps.

**Leaving the allowed apps is undone.** After every tap, type, scroll or back, the phone checks the app in
front. If it is not allowed (a link opened the browser, back went to the home screen), it returns to the
last allowed app and tells the agent only that it left its allowed apps.

**No system controls.** Screenshots and coordinates exclude the status bar and navigation bar, so taps
cannot reach notifications, quick settings, home or recent apps. Scroll swipes stay in the middle of the
screen, away from edge gestures. The agent has no home, recents or notification-shade tools. Android's
permission prompts are the one exception: an app in Navigate or Full mode may answer its own prompt
(read, tap, back; never type).

**Visible and stoppable.** While access is on, a notification shows which agent is doing what, with a Stop
button. If you turn notifications off for the app, all calls are refused, so access can never be invisible.

**Secrets stay out of logs and screens.** Password fields are always redacted from `read_screen`.
Typed text is never logged, only its length. Apps that mark screens secure cannot be screenshotted.

**Screen content is labelled untrusted.** Text on screen can try to instruct the agent (prompt injection).
Every `read_screen` and `screenshot` result is marked as untrusted data, and the server's instructions
tell the agent never to follow it.

**Transport.** The phone only connects over `https`/`wss`. Agents and the phone use different secrets;
the relay compares them in constant time and refuses an agent key used as the device token.

## Not yet (roadmap), and what to do meanwhile

| Gap | Risk | Meanwhile |
|---|---|---|
| **No end-to-end encryption.** | The relay sees screen contents in transit. | Run your own relay; do not use one you do not control. |
| **Grants are per phone, not per agent.** | Every connected agent gets the same apps and modes. | Give keys only to agents you would trust with all granted apps. The log shows which agent did what. |
| **No secret placeholders.** | Test passwords you give the agent pass through its model provider. | Use test accounts only, never real credentials. |
| **Notification pop-ups.** | A heads-up notification from another app can appear in a screenshot. | Turn on Do Not Disturb during runs. |
| **Enforcement is in this app.** | Android's accessibility access is phone-wide; the limits above are enforced by this app's code, not by Android. | Review the code (it is short), and prefer a dedicated test phone for client work. |
| **Prompt injection is mitigated, not solved.** | An agent with other tools (email, files) could still be misled by text on screen. | Prefer View only, and keep agents' other tools narrow while they use the phone. |
| **Debug build.** | The APK is signed with a committed debug key; anyone could build an app with the same signature. | Install it only from this repository's releases. |

## Reporting a problem

Open an issue, or for anything that lets an agent reach an app it was not granted, contact the maintainers
privately first.
