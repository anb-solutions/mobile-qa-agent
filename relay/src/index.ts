import { pathToFileURL } from "node:url";
import { createRelay } from "./server.js";

/** Parses AGENT_KEYS, e.g. "claude=k1,grokbot=k2". */
export function parseAgentKeys(raw: string | undefined): Map<string, string> {
  const keys = new Map<string, string>();
  for (const part of (raw ?? "").split(",")) {
    const trimmed = part.trim();
    if (!trimmed) continue;
    const eq = trimmed.indexOf("=");
    if (eq <= 0 || eq === trimmed.length - 1) {
      throw new Error(`AGENT_KEYS entry '${trimmed.split("=")[0]}' must look like name=key`);
    }
    const name = trimmed.slice(0, eq).trim();
    const key = trimmed.slice(eq + 1).trim();
    if (key.length < 24) throw new Error(`The key for agent '${name}' must be at least 24 characters.`);
    keys.set(name, key);
  }
  return keys;
}

function main(): void {
  const deviceToken = process.env.DEVICE_TOKEN ?? "";
  if (deviceToken.length < 24) {
    console.error("Set DEVICE_TOKEN to a random secret of at least 24 characters (see relay/README.md).");
    process.exit(1);
  }
  const agentKeys = parseAgentKeys(process.env.AGENT_KEYS);
  if (agentKeys.size === 0) {
    console.error("Set AGENT_KEYS, e.g. AGENT_KEYS=claude=<secret>,grokbot=<secret> (see relay/README.md).");
    process.exit(1);
  }
  for (const key of agentKeys.values()) {
    if (key === deviceToken) {
      console.error("Agent keys must differ from DEVICE_TOKEN.");
      process.exit(1);
    }
  }

  const port = Number(process.env.PORT ?? 8787);
  const { server } = createRelay({
    deviceToken,
    agentKeys,
    allowKeyInUrl: process.env.ALLOW_KEY_IN_URL === "1",
  });
  server.listen(port, () => {
    console.log(`Relay listening on :${port}. Agents: ${[...agentKeys.keys()].join(", ")}`);
  });
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) main();
