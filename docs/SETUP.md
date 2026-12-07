# Setup

About 15 minutes the first time. You need an Android 11+ phone and somewhere to run the relay with HTTPS.

## 1. Make three secrets

One for the phone, one per agent. Each must be at least 24 characters.

```bash
openssl rand -hex 24
```

Run it three times and keep the results: the **device token**, the **Claude key** and the **GrokBot key**.

## 2. Run the relay

The relay needs a public HTTPS address: the phone connects to it from anywhere, and GrokBot calls it
from SpaceXAI's servers. It needs three settings:

| Variable | Value |
|---|---|
| `DEVICE_TOKEN` | the device token |
| `AGENT_KEYS` | `claude=<Claude key>,grokbot=<GrokBot key>` (the names appear in the phone's log) |
| `PORT` | optional, default `8787` |

### Option A: a hosting service (stays up)

Any host that runs a Dockerfile and supports WebSockets works (Fly.io, Railway, Render, Cloud Run).
Point it at the `relay/` folder, set the variables above as secrets, and note the `https://` URL it gives
you. For example, with Fly.io:

```bash
cd relay && fly launch --no-deploy
```

```bash
fly secrets set DEVICE_TOKEN=... AGENT_KEYS="claude=...,grokbot=..."
```

```bash
fly deploy
```

### Option B: your laptop plus a tunnel (quick test)

```bash
cd relay && npm ci && DEVICE_TOKEN=... AGENT_KEYS="claude=...,grokbot=..." npm run dev
```

In a second terminal, expose it with a tunnel that gives an HTTPS URL, for example
[Cloudflare's quick tunnel](https://developers.cloudflare.com/cloudflare-one/connections/connect-networks/do-more-with-tunnels/trycloudflare/):

```bash
cloudflared tunnel --url http://localhost:8787
```

The URL changes each time and the laptop must stay on, so use option A for anything longer than a test.

Check it works: opening `https://YOUR-RELAY/healthz` should show `"ok": true`.

## 3. Install the app on your phone

1. On the phone, open this repository's [`poc-latest` release](https://github.com/anb-solutions/mobile-qa-agent/releases/tag/poc-latest) and
   download `mobile-qa-agent.apk`. CI rebuilds it on every push.
2. Open it and allow installing from your browser when Android asks.
3. Open **Mobile QA Agent** and allow notifications. Agent access stays paused while notifications are
   off, so you always see when an agent is active.

## 4. Set up the app

1. **Accessibility access:** tap *Open accessibility settings*, find Mobile QA Agent, and turn it on.
   If Android says the setting is restricted (common for apps not from the Play Store): go to
   Settings › Apps › Mobile QA Agent, tap the ⋮ menu, choose *Allow restricted settings*, and try again.
2. **Relay:** enter the relay URL (`https://...`, without `/mcp`) and the device token, then *Save*.
3. Switch on **Connect to relay**. The status should change to *Connected*, and a notification appears.
4. **App permissions:** set the apps you want to test. Start with one app on *View only* or *Navigate*.

## 5. Connect an agent

### Claude Code

```bash
claude mcp add --transport http phone https://YOUR-RELAY/mcp --header "Authorization: Bearer YOUR_CLAUDE_KEY"
```

Then ask, for example: *"Use the phone tools: list the apps I allowed, open Sevak, and walk through
sign-up with a test account. Report anything broken, with screenshots."*

### GrokBot

GrokBot can use MCP servers. Add one with the URL `https://YOUR-RELAY/mcp` and the header
`Authorization: Bearer YOUR_GROKBOT_KEY`.

If your client only accepts a URL and no headers, start the relay with `ALLOW_KEY_IN_URL=1` and use
`https://YOUR-RELAY/mcp?key=YOUR_GROKBOT_KEY`. Keys in URLs can end up in server logs, so prefer headers.

### Others

Any MCP client that supports Streamable HTTP with a custom header works the same way.

## Everyday use

- The phone must be **unlocked** for the agent to work; it never unlocks the phone itself. A spare phone
  left on a charger with the screen timeout raised works well for long runs.
- Turn on **Do Not Disturb** during runs, so notification pop-ups from other apps do not appear in
  screenshots.
- **Stop** in the notification cuts access instantly. Turn it back on with the switch in the app.
- The app's **Activity log** lists every call: which agent, what it did, in which app, and whether it was
  allowed. Typed text is never logged, only its length.

## Troubleshooting

| Symptom | Fix |
|---|---|
| Relay status *Not connected, retrying* | Check the URL starts with `https://` and the token matches `DEVICE_TOKEN` |
| Agent gets *phone is not connected* | Open the app on the phone and check the status lines |
| Agent gets *Agent access is paused* | Turn on notifications for Mobile QA Agent |
| `read_screen` returns few elements | The app draws its own UI (Flutter, games, charts); use `screenshot` |
| Screenshot fails with *marked secure* | The app blocks screenshots on that screen (common for logins and banking) |
| Accessibility switch is greyed out | Allow restricted settings, as in step 4.1 |
