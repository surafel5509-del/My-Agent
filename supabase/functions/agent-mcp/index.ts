// MY AI PHONE — MCP gateway (GitHub + Gmail through Composio-hosted MCP servers).
//
// Security model
//  * The Composio key lives only in Edge Function secrets (COMPOSIO_API_KEY).
//  * The Android client never sees it, and it is never sent to the AI model.
//  * The per-user MCP URL arrives from the client but is host-allowlisted, so this
//    function cannot be used as an open SSRF proxy.
//  * Every request is authenticated by the platform (`verify_jwt`), and the user id
//    comes from the verified JWT, never from the body.
//
// Protocol: MCP over Streamable HTTP (JSON-RPC 2.0):
//    initialize -> notifications/initialized -> tools/list -> tools/call

const CORS: Record<string, string> = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Headers": "authorization, x-client-info, apikey, content-type",
  "Access-Control-Allow-Methods": "POST, OPTIONS",
};

const DEFAULT_ALLOWED_HOSTS = ["mcp.composio.dev", "mcp.composio.ai", "composio.dev"];
const PROTOCOL_VERSION = "2025-06-18";
const REQUEST_TIMEOUT_MS = 20_000;
const MAX_TOOL_ARGUMENT_CHARS = 20_000;
const ALLOWED_SERVERS = new Set(["github", "gmail"]);

type RpcId = number;

const json = (body: unknown, status = 200) =>
  new Response(JSON.stringify(body), {
    status,
    headers: { ...CORS, "content-type": "application/json" },
  });

const fail = (kind: string, message: string, status = 400, detail?: string | null) =>
  json({ error: { kind, message, detail: detail ?? null } }, status);

function userIdFromJwt(token: string): string | null {
  try {
    const payload = token.split(".")[1];
    if (!payload) return null;
    const normalized = payload.replace(/-/g, "+").replace(/_/g, "/");
    const decoded = JSON.parse(atob(normalized));
    return typeof decoded.sub === "string" ? decoded.sub : null;
  } catch {
    return null;
  }
}

function allowedHosts(): string[] {
  const extra = (Deno.env.get("MCP_ALLOWED_HOSTS") ?? "")
    .split(",")
    .map((s) => s.trim().toLowerCase())
    .filter((s) => s.length > 0);
  return [...DEFAULT_ALLOWED_HOSTS, ...extra];
}

function validateMcpUrl(raw: unknown): { url: URL } | { error: string } {
  if (typeof raw !== "string" || raw.length === 0 || raw.length > 2048) {
    return { error: "mcp_url is required" };
  }
  let url: URL;
  try {
    url = new URL(raw);
  } catch {
    return { error: "mcp_url is not a valid URL" };
  }
  if (url.protocol !== "https:") return { error: "mcp_url must use https" };
  const host = url.hostname.toLowerCase();
  const ok = allowedHosts().some((h) => host === h || host.endsWith(`.${h}`));
  if (!ok) return { error: `host ${host} is not in the MCP allowlist` };
  return { url };
}

/** Extracts the JSON-RPC payload from either a JSON or an SSE response body. */
async function readRpcResponse(resp: Response, id: RpcId): Promise<Record<string, unknown> | null> {
  const contentType = resp.headers.get("content-type") ?? "";
  const text = await resp.text();
  if (contentType.includes("text/event-stream")) {
    for (const block of text.split("\n\n")) {
      const dataLines = block
        .split("\n")
        .filter((l) => l.startsWith("data:"))
        .map((l) => l.slice(5).trim());
      if (dataLines.length === 0) continue;
      const payload = dataLines.join("\n");
      try {
        const parsed = JSON.parse(payload);
        if (parsed && (parsed.id === id || parsed.method === undefined)) return parsed;
      } catch {
        // ignore keep-alive frames
      }
    }
    return null;
  }
  try {
    const parsed = JSON.parse(text);
    if (Array.isArray(parsed)) {
      return parsed.find((item) => item?.id === id) ?? parsed[0] ?? null;
    }
    return parsed;
  } catch {
    return null;
  }
}

class McpSession {
  private id = 1;
  private sessionId: string | null = null;
  private initialized = false;

  constructor(private url: URL, private apiKey: string) {}

  private headers(): Record<string, string> {
    const h: Record<string, string> = {
      "content-type": "application/json",
      "accept": "application/json, text/event-stream",
      "x-api-key": this.apiKey,
    };
    const scheme = (Deno.env.get("MCP_AUTH_SCHEME") ?? "x-api-key").toLowerCase();
    if (scheme === "bearer") h["authorization"] = `Bearer ${this.apiKey}`;
    if (this.sessionId) h["mcp-session-id"] = this.sessionId;
    return h;
  }

  private async post(body: Record<string, unknown>): Promise<{ resp: Response; rpc: Record<string, unknown> | null }> {
    const resp = await fetch(this.url, {
      method: "POST",
      headers: this.headers(),
      body: JSON.stringify(body),
      signal: AbortSignal.timeout(REQUEST_TIMEOUT_MS),
    });
    const sessionHeader = resp.headers.get("mcp-session-id");
    if (sessionHeader) this.sessionId = sessionHeader;
    const rpcId = typeof body.id === "number" ? body.id as number : -1;
    const rpc = rpcId >= 0 ? await readRpcResponse(resp, rpcId) : null;
    return { resp, rpc };
  }

  async initialize(): Promise<void> {
    if (this.initialized) return;
    const id = this.id++;
    const { resp, rpc } = await this.post({
      jsonrpc: "2.0",
      id,
      method: "initialize",
      params: {
        protocolVersion: PROTOCOL_VERSION,
        capabilities: {},
        clientInfo: { name: "my-ai-phone", version: "2.0.0" },
      },
    });
    if (!resp.ok) throw new McpError("provider", `MCP initialize failed (HTTP ${resp.status})`, await safeText(resp));
    if (!rpc) throw new McpError("provider", "MCP initialize returned no JSON-RPC payload");
    if (rpc.error) throw new McpError("provider", rpcErrorMessage(rpc.error), null);
    // Acknowledge; servers expect this notification before any other request.
    await this.post({ jsonrpc: "2.0", method: "notifications/initialized" });
    this.initialized = true;
  }

  async listTools(): Promise<Array<Record<string, unknown>>> {
    await this.initialize();
    const tools: Array<Record<string, unknown>> = [];
    let cursor: string | undefined;
    for (let page = 0; page < 10; page++) {
      const id = this.id++;
      const { resp, rpc } = await this.post({
        jsonrpc: "2.0",
        id,
        method: "tools/list",
        params: cursor ? { cursor } : {},
      });
      if (!resp.ok) throw new McpError("provider", `tools/list failed (HTTP ${resp.status})`, await safeText(resp));
      if (!rpc) throw new McpError("provider", "tools/list returned no JSON-RPC payload");
      if (rpc.error) throw new McpError("provider", rpcErrorMessage(rpc.error), null);
      const result = (rpc.result ?? {}) as Record<string, unknown>;
      const pageTools = Array.isArray(result.tools) ? result.tools as Array<Record<string, unknown>> : [];
      tools.push(...pageTools);
      const next = result.nextCursor;
      if (typeof next !== "string" || next.length === 0) break;
      cursor = next;
    }
    return tools;
  }

  async callTool(name: string, args: Record<string, unknown>): Promise<Record<string, unknown>> {
    await this.initialize();
    const id = this.id++;
    const { resp, rpc } = await this.post({
      jsonrpc: "2.0",
      id,
      method: "tools/call",
      params: { name, arguments: args },
    });
    if (!resp.ok) throw new McpError("provider", `tools/call failed (HTTP ${resp.status})`, await safeText(resp));
    if (!rpc) throw new McpError("provider", "tools/call returned no JSON-RPC payload");
    if (rpc.error) throw new McpError("provider", rpcErrorMessage(rpc.error), null);
    return (rpc.result ?? {}) as Record<string, unknown>;
  }
}

class McpError extends Error {
  constructor(public kind: string, message: string, public detail: string | null) {
    super(message);
  }
}

function rpcErrorMessage(error: unknown): string {
  if (error && typeof error === "object" && "message" in error) {
    return String((error as Record<string, unknown>).message);
  }
  return "MCP server returned an error";
}

async function safeText(resp: Response): Promise<string | null> {
  try {
    return (await resp.text()).slice(0, 400);
  } catch {
    return null;
  }
}

/** Best-effort per-user throttle. Cold starts reset it; the platform also limits us. */
const buckets = new Map<string, { tokens: number; at: number }>();
function allowRequest(userId: string): boolean {
  const now = Date.now();
  const bucket = buckets.get(userId) ?? { tokens: 30, at: now };
  const refill = Math.floor((now - bucket.at) / 1000) * 2; // 2 req/s
  bucket.tokens = Math.min(30, bucket.tokens + refill);
  bucket.at = now;
  if (bucket.tokens <= 0) {
    buckets.set(userId, bucket);
    return false;
  }
  bucket.tokens -= 1;
  buckets.set(userId, bucket);
  return true;
}

function normalizeTool(raw: Record<string, unknown>): Record<string, unknown> | null {
  const name = typeof raw.name === "string" ? raw.name : "";
  if (!name || name.length > 120) return null;
  const schema = (raw.inputSchema ?? raw.input_schema ?? { type: "object", properties: {} }) as Record<string, unknown>;
  return {
    name,
    title: typeof raw.title === "string" ? raw.title : name,
    description: typeof raw.description === "string" ? raw.description.slice(0, 1200) : "",
    input_schema: schema,
  };
}

Deno.serve(async (req: Request) => {
  if (req.method === "OPTIONS") return new Response("ok", { headers: CORS });
  if (req.method !== "POST") return fail("method", "Use POST", 405);

  const auth = req.headers.get("authorization") ?? "";
  const token = auth.toLowerCase().startsWith("bearer ") ? auth.slice(7) : "";
  const userId = userIdFromJwt(token);
  if (!userId) return fail("auth", "Missing or invalid user session", 401);

  const apiKey = Deno.env.get("COMPOSIO_API_KEY") ?? "";
  if (!apiKey) {
    return fail(
      "config",
      "Composio is not configured on the server",
      500,
      "Add COMPOSIO_API_KEY as a Supabase Edge Function secret.",
    );
  }
  if (!allowRequest(userId)) {
    return fail("rate_limit", "Too many integration calls. Wait a moment.", 429);
  }

  let body: Record<string, unknown>;
  try {
    body = await req.json();
  } catch {
    return fail("validation", "Request body must be JSON");
  }

  const action = String(body.action ?? "");
  const server = String(body.server ?? "");
  if (!ALLOWED_SERVERS.has(server)) {
    return fail("validation", "server must be 'github' or 'gmail'");
  }
  const checked = validateMcpUrl(body.mcp_url);
  if ("error" in checked) return fail("validation", checked.error, 400);

  const session = new McpSession(checked.url, apiKey);
  const started = Date.now();

  try {
    if (action === "tools") {
      const tools = (await session.listTools())
        .map(normalizeTool)
        .filter((t): t is Record<string, unknown> => t !== null);
      return json({
        server,
        tools,
        count: tools.length,
        duration_ms: Date.now() - started,
      });
    }

    if (action === "call") {
      const tool = String(body.tool ?? "");
      if (!/^[A-Za-z0-9_.:-]{1,120}$/.test(tool)) {
        return fail("validation", "tool name contains unsupported characters");
      }
      const args = body.arguments ?? {};
      if (typeof args !== "object" || Array.isArray(args)) {
        return fail("validation", "arguments must be a JSON object");
      }
      if (JSON.stringify(args).length > MAX_TOOL_ARGUMENT_CHARS) {
        return fail("validation", "arguments are too large");
      }
      const result = await session.callTool(tool, args as Record<string, unknown>);
      const content = Array.isArray(result.content) ? result.content : [];
      const text = content
        .map((item) => {
          const record = item as Record<string, unknown>;
          return typeof record.text === "string" ? record.text : JSON.stringify(record);
        })
        .join("\n")
        .slice(0, 8000);
      return json({
        server,
        tool,
        is_error: result.isError === true,
        content: content,
        text,
        structured: result.structuredContent ?? null,
        duration_ms: Date.now() - started,
      });
    }

    if (action === "ping") {
      await session.initialize();
      return json({ server, ok: true, duration_ms: Date.now() - started });
    }

    return fail("validation", "action must be 'tools', 'call' or 'ping'");
  } catch (err) {
    if (err instanceof McpError) {
      const status = err.kind === "auth" ? 401 : 502;
      return json({ error: { kind: err.kind, message: err.message, detail: err.detail } }, status);
    }
    const message = err instanceof Error ? err.message : "Integration call failed";
    const timedOut = /timeout|abort/i.test(message);
    return json(
      {
        error: {
          kind: timedOut ? "network" : "provider",
          message: timedOut ? "The integration timed out" : "The integration call failed",
          detail: message.slice(0, 300),
        },
      },
      timedOut ? 504 : 502,
    );
  }
});
