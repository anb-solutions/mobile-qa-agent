import { randomUUID } from "node:crypto";
import type { WebSocket } from "ws";

/** A call forwarded from an agent to the phone. */
export interface PhoneCall {
  type: "call";
  id: string;
  tool: string;
  args: Record<string, unknown>;
  /** Name of the agent making the call, shown on the phone and written to its log. */
  caller: string;
}

/** The phone's answer to a call. */
export interface PhoneResult {
  type: "result";
  id: string;
  ok: boolean;
  result?: unknown;
  error?: string;
}

export interface PhoneInfo {
  device: string;
  appVersion: string;
  connectedAt: string;
}

export class PhoneNotConnectedError extends Error {
  constructor() {
    super(
      "The phone is not connected. On the phone, open Mobile QA Agent and check that " +
        "accessibility access is on and 'Connect to relay' is switched on.",
    );
  }
}

interface Pending {
  resolve: (r: PhoneResult) => void;
  reject: (e: Error) => void;
  timer: NodeJS.Timeout;
}

/**
 * Holds the single phone connection and matches calls to results.
 * The phone enforces every permission; the relay only forwards.
 */
export class PhoneLink {
  private socket: WebSocket | null = null;
  private info: PhoneInfo | null = null;
  private pending = new Map<string, Pending>();

  constructor(private readonly callTimeoutMs = 45_000) {}

  get connected(): boolean {
    return this.socket !== null;
  }

  get phoneInfo(): PhoneInfo | null {
    return this.info;
  }

  attach(socket: WebSocket): void {
    // A newer connection replaces an older one (for example after the phone changes networks).
    if (this.socket) {
      this.socket.close(4000, "replaced by a newer connection");
      this.detach(this.socket);
    }
    this.socket = socket;
    this.info = { device: "unknown", appVersion: "unknown", connectedAt: new Date().toISOString() };

    socket.on("message", (data) => this.onMessage(socket, data.toString()));
    socket.on("close", () => this.detach(socket));
    socket.on("error", () => this.detach(socket));
  }

  private detach(socket: WebSocket): void {
    if (this.socket !== socket) return;
    this.socket = null;
    this.info = null;
    for (const [id, p] of this.pending) {
      clearTimeout(p.timer);
      p.reject(new Error("The phone disconnected before answering."));
      this.pending.delete(id);
    }
  }

  private onMessage(socket: WebSocket, raw: string): void {
    if (this.socket !== socket) return;
    let msg: unknown;
    try {
      msg = JSON.parse(raw);
    } catch {
      return;
    }
    if (!msg || typeof msg !== "object") return;
    const m = msg as Record<string, unknown>;
    if (m.type === "hello" && this.info) {
      this.info.device = String(m.device ?? "unknown").slice(0, 100);
      this.info.appVersion = String(m.appVersion ?? "unknown").slice(0, 50);
      return;
    }
    if (m.type === "result" && typeof m.id === "string") {
      const p = this.pending.get(m.id);
      if (!p) return;
      clearTimeout(p.timer);
      this.pending.delete(m.id);
      p.resolve({
        type: "result",
        id: m.id,
        ok: m.ok === true,
        result: m.result,
        error: typeof m.error === "string" ? m.error : undefined,
      });
    }
  }

  /** Sends a tool call to the phone and waits for its result. */
  call(tool: string, args: Record<string, unknown>, caller: string): Promise<PhoneResult> {
    const socket = this.socket;
    if (!socket) return Promise.reject(new PhoneNotConnectedError());
    const id = randomUUID();
    const msg: PhoneCall = { type: "call", id, tool, args, caller };
    return new Promise<PhoneResult>((resolve, reject) => {
      const timer = setTimeout(() => {
        this.pending.delete(id);
        reject(new Error(`The phone did not answer '${tool}' within ${this.callTimeoutMs / 1000}s.`));
      }, this.callTimeoutMs);
      this.pending.set(id, { resolve, reject, timer });
      socket.send(JSON.stringify(msg), (err) => {
        if (!err) return;
        clearTimeout(timer);
        this.pending.delete(id);
        reject(new Error(`Could not send to the phone: ${err.message}`));
      });
    });
  }
}
