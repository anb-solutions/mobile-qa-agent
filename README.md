# Mobile QA Agent

**Let AI agents use your phone, but only the apps you allow.**

Install an app on your Android phone, choose which apps an agent may touch and what it may do in each,
then connect Claude Code, GrokBot or any MCP-capable agent from anywhere. The phone dials out to a relay,
so it works on any Wi-Fi or cellular network, with no USB cable or computer next to it.

```
Claude Code / GrokBot / any MCP agent
        │  MCP over HTTPS, with an agent key
        ▼
Relay (relay/)                 forwards tool calls; holds no permissions
        ▲  WebSocket the phone opens outward, with a device token
        │
Mobile QA Agent app (android/) checks every call against your grants, then reads or acts
        │
Only the apps you allowed
```

> **Status: proof of concept.** Android only. Read [docs/SECURITY.md](docs/SECURITY.md) for what it
> protects against today and what it does not yet.

## Why

Browser agents are easy to scope: they get their own browser. Phones have no equivalent. The tools that
let agents drive a phone (ADB, WebDriverAgent, accessibility) get the whole device. This project puts a
permission layer in front of the agent, on the phone:

| Mode | The agent may |
|---|---|
| **Off** (default for every app) | nothing; the app is invisible to it |
| **View only** | read the screen, take screenshots, scroll, go back |
| **Navigate** | also tap |
| **Full** | also type |

Every call is checked against the app actually in front, not the one the agent claims. If an action
leaves your allowed apps (a link opens a browser), the phone returns to the app it was in. A notification
shows whenever access is on, with a **Stop** button.

## Uses

- **Test your own apps on a real phone:** "Sign up with a test account, add three items to the cart,
  check out, and report anything broken, with screenshots."
- **Automate setup steps** in apps you are building or configuring.
- **Read data from apps without a full export**, in view-only mode. Check the app's terms first.

## Get started

See **[docs/SETUP.md](docs/SETUP.md)**. In short:

1. Deploy the relay (any HTTPS host; a Dockerfile is included) with a device token and agent keys.
2. Download the APK from the [`poc-latest` release](https://github.com/anb-solutions/mobile-qa-agent/releases/tag/poc-latest), which CI rebuilds on
   every push, and install it on your phone.
3. In the app: turn on accessibility access, enter the relay URL and device token, switch on
   **Connect to relay**, and set the apps you want to allow.
4. Connect an agent, for example:

   ```bash
   claude mcp add --transport http phone https://YOUR-RELAY/mcp --header "Authorization: Bearer YOUR_CLAUDE_KEY"
   ```

## Tools agents get

`list_apps`, `open_app`, `read_screen`, `screenshot`, `tap`, `type_text`, `scroll`, `back`, `wait`,
`phone_status`. `read_screen` returns the screen's elements (text, buttons, fields) with ids to act on;
`screenshot` covers what the element tree misses, such as charts.

## Repository layout

| Path | What |
|---|---|
| `android/app` | The phone app (Kotlin, no AndroidX) |
| `android/core` | The permission logic, as a pure Kotlin build with unit tests |
| `relay` | The MCP relay (TypeScript), with end-to-end tests |
| `docs` | Setup and security |
| `.github/workflows` | CI: tests, APK build, `poc-latest` release |

## Development

```bash
cd relay && npm ci && npm test
```

```bash
cd android && ./gradlew -p core test
```

Building the APK needs the Android SDK; CI does it on every push to `android/`.

## Roadmap

- End-to-end encryption between agent and phone, so the relay cannot read screens
- Grants per agent (today all connected agents share the phone's grants)
- OAuth for one-click connection from the Claude app and others
- Secret placeholders, so agents type test passwords they never see
- Record-and-replay of passing test runs
- An in-app SDK for iOS and Android, scoped by the OS sandbox to your own app

## License

Planned: Apache-2.0. Until a LICENSE file is added, no license is granted.
