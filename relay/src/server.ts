import { createHash, timingSafeEqual } from "node:crypto";
import http from "node:http";
import express, { type Request, type Response } from "express";
import { WebSocketServer } from "ws";
import { StreamableHTTPServerTransport } from "@modelcontextprotocol/sdk/server/streamableHttp.js";
import { PhoneLink } from "./phoneLink.js";
import { buildMcpServer } from "./tools.js";

export interface RelayConfig {
  /** Secret the phone app uses to connect. */
  deviceToken: string;
  /** Agent name -> secret key. The name is shown on the phone and written to its log. */
  agentKeys: Map<string, string>;
  /** Allow the agent key in the URL (?key=...) for clients that cannot send headers. */
  allowKeyInUrl: boolean;
  callTimeoutMs?: number;
}

function sameSecret(a: string, b: string): boolean {
  // Hash first so the comparison is constant-time regardless of length.
  const ha = createHash("sha256").update(a).digest();
  const hb = createHash("sha256").update(b).digest();
  return timingSafeEqual(ha, hb);
}

function bearer(header: string | undefined): string | null {
  if (!header) return null;
  const m = /^Bearer\s+(.+)$/i.exec(header.trim());
  return m ? m[1].trim() : null;
}

/** Returns the agent name for a request, or null if its key is missing or wrong. */
function agentFor(req: Request, config: RelayConfig): string | null {
  let key = bearer(req.headers.authorization);
  if (!key && config.allowKeyInUrl && typeof req.query.key === "string") key = req.query.key;
  if (!key) return null;
  let found: string | null = null;
  for (const [name, secret] of config.agentKeys) {
    if (sameSecret(key, secret)) found = name;
  }
  return found;
}

function jsonRpcError(res: Response, status: number, message: string): void {
  res.status(status).json({ jsonrpc: "2.0", error: { code: -32000, message }, id: null });
}

export function createRelay(config: RelayConfig): { server: http.Server; phone: PhoneLink } {
  const phone = new PhoneLink(config.callTimeoutMs);
  const app = express();
  app.disable("x-powered-by");
  app.use(express.json({ limit: "1mb" }));

  app.get("/", (_req, res) => {
    res.type("text/plain").send("Mobile QA Agent relay. Agents connect to /mcp; the phone connects to /phone.\n");
  });

  app.get("/healthz", (_req, res) => {
    res.json({ ok: true, phoneConnected: phone.connected });
  });

  // Stateless Streamable HTTP: a fresh MCP server per request, bound to the calling agent's name.
  app.post("/mcp", async (req, res) => {
    const caller = agentFor(req, config);
    if (!caller) {
      jsonRpcError(res, 401, "Missing or invalid agent key.");
      return;
    }
    const server = buildMcpServer(phone, caller);
    const transport = new StreamableHTTPServerTransport({ sessionIdGenerator: undefined });
    res.on("close", () => {
      void transport.close();
      void server.close();
    });
    try {
      await server.connect(transport);
      await transport.handleRequest(req, res, req.body);
    } catch (e) {
      if (!res.headersSent) jsonRpcError(res, 500, `Internal error: ${(e as Error).message}`);
    }
  });

  // This relay keeps no MCP sessions, so the session-stream endpoints are not offered.
  app.get("/mcp", (_req, res) => jsonRpcError(res, 405, "Method not allowed."));
  app.delete("/mcp", (_req, res) => jsonRpcError(res, 405, "Method not allowed."));

  const server = http.createServer(app);
  const wss = new WebSocketServer({ noServer: true, maxPayload: 16 * 1024 * 1024 });

  server.on("upgrade", (req, socket, head) => {
    const url = new URL(req.url ?? "/", "http://relay");
    const token = bearer(req.headers.authorization);
    if (url.pathname !== "/phone" || !token || !sameSecret(token, config.deviceToken)) {
      socket.write("HTTP/1.1 401 Unauthorized\r\nConnection: close\r\n\r\n");
      socket.destroy();
      return;
    }
    wss.handleUpgrade(req, socket, head, (ws) => phone.attach(ws));
  });

  // Keep the phone connection alive through proxies and detect dead connections.
  const heartbeat = setInterval(() => {
    for (const ws of wss.clients) ws.ping();
  }, 25_000);
  server.on("close", () => {
    clearInterval(heartbeat);
    for (const ws of wss.clients) ws.terminate();
  });

  return { server, phone };
}
