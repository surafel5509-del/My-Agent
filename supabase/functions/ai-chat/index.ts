// MY AI PHONE — secure AI gateway (chat completions, tool calling, streaming).
// Provider keys stay in Edge Function secrets and are never returned to clients.

const CORS: Record<string, string> = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Headers": "authorization, x-client-info, apikey, content-type",
  "Access-Control-Allow-Methods": "POST, OPTIONS",
};

const UPSTREAM: Record<string, string> = {
  openrouter: "https://openrouter.ai/api/v1/chat/completions",
  groq: "https://api.groq.com/openai/v1/chat/completions",
};

const MAX_MESSAGES = 80;
const MAX_TOTAL_CHARS = 160_000;
const MAX_TOOLS = 64;

type WireMessage = {
  role: string;
  content?: string;
  tool_call_id?: string;
  name?: string;
  tool_calls?: unknown;
};

type ChatError = { kind: string; message: string; detail?: string | null };

const json = (body: unknown, status = 200) =>
  new Response(JSON.stringify(body), {
    status,
    headers: { ...CORS, "content-type": "application/json" },
  });

const errorResponse = (kind: string, message: string, status: number, detail?: string | null) =>
  json({ error: { kind, message, detail: detail ?? null } }, status);

function validate(body: Record<string, unknown>): string | null {
  const provider = String(body.provider ?? "");
  if (!UPSTREAM[provider]) return "provider must be 'openrouter' or 'groq'";
  if (typeof body.model !== "string" || body.model.length === 0 || body.model.length > 160) {
    return "model is required";
  }
  const messages = body.messages;
  if (!Array.isArray(messages) || messages.length === 0) return "messages are required";
  if (messages.length > MAX_MESSAGES) return `too many messages (max ${MAX_MESSAGES})`;
  let total = 0;
  for (const raw of messages) {
    const m = raw as WireMessage;
    if (!m || typeof m.role !== "string") return "each message needs a role";
    if (!["system", "user", "assistant", "tool"].includes(m.role)) return `bad role: ${m.role}`;
    if (typeof m.content === "string") total += m.content.length;
  }
  if (total > MAX_TOTAL_CHARS) return "conversation is too large for one request";
  if (body.tools !== undefined) {
    if (!Array.isArray(body.tools)) return "tools must be an array";
    if (body.tools.length > MAX_TOOLS) return "too many tools";
  }
  return null;
}

function sanitizeMessages(messages: WireMessage[]) {
  return messages.map((m) => {
    const out: Record<string, unknown> = { role: m.role, content: m.content ?? "" };
    if (m.role === "tool" && typeof m.tool_call_id === "string") out.tool_call_id = m.tool_call_id;
    if (m.role === "tool" && typeof m.name === "string") out.name = m.name;
    if (m.role === "assistant" && Array.isArray(m.tool_calls)) out.tool_calls = m.tool_calls;
    return out;
  });
}

function mapUpstreamError(status: number, bodyText: string): ChatError {
  let detail: string | undefined;
  let providerMessage = "";
  try {
    const parsed = JSON.parse(bodyText);
    providerMessage = String(parsed?.error?.message ?? parsed?.message ?? "");
    detail = providerMessage.slice(0, 300);
  } catch {
    detail = bodyText.slice(0, 300);
  }
  const lower = (providerMessage || bodyText).toLowerCase();
  if (status === 401 || status === 403) {
    return { kind: "provider_auth", message: "The provider rejected the server API key", detail };
  }
  if (status === 429) {
    return {
      kind: "rate_limit",
      message: "The provider rate limit was reached. Wait a moment or choose another model.",
      detail,
    };
  }
  if (status === 404 || lower.includes("model_not_found") || lower.includes("does not exist")) {
    return { kind: "model_unavailable", message: "That model is not available for this account", detail };
  }
  if (status === 400 || status === 422) {
    return { kind: "provider", message: providerMessage || "The provider rejected this request", detail };
  }
  if (status >= 500) {
    return { kind: "provider", message: "The provider is having trouble right now", detail };
  }
  return { kind: "provider", message: providerMessage || `Provider error (HTTP ${status})`, detail };
}

type ToolCallEntry = { id: string; type: string; function: { name: string; arguments: string } };

function handleStreaming(upstream: Response, provider: string): Response {
  const encoder = new TextEncoder();
  const decoder = new TextDecoder();

  const stream = new ReadableStream<Uint8Array>({
    async start(controller) {
      const send = (payload: unknown) => {
        controller.enqueue(encoder.encode(`data: ${JSON.stringify(payload)}\n\n`));
      };
      const reader = upstream.body?.getReader();
      if (!reader) {
        send({ done: true, finish_reason: "error" });
        controller.close();
        return;
      }
      let buffer = "";
      let finishReason: string | null = null;
      const toolCalls: Record<number, ToolCallEntry> = {};

      try {
        while (true) {
          const { done, value } = await reader.read();
          if (done) break;
          buffer += decoder.decode(value, { stream: true });
          let newline = buffer.indexOf("\n");
          while (newline >= 0) {
            const line = buffer.slice(0, newline).trim();
            buffer = buffer.slice(newline + 1);
            newline = buffer.indexOf("\n");
            if (!line || line.startsWith(":") || !line.startsWith("data:")) continue;
            const data = line.slice(5).trim();
            if (data === "[DONE]") continue;
            try {
              const chunk = JSON.parse(data);
              const choice = chunk?.choices?.[0];
              if (!choice) continue;
              const delta = choice.delta ?? {};
              if (typeof delta.content === "string" && delta.content.length > 0) {
                send({ delta: delta.content });
              }
              if (Array.isArray(delta.tool_calls)) {
                for (const tc of delta.tool_calls) {
                  const index = typeof tc.index === "number" ? tc.index : 0;
                  const entry = toolCalls[index] ?? {
                    id: "",
                    type: "function",
                    function: { name: "", arguments: "" },
                  };
                  if (typeof tc.id === "string" && tc.id.length > 0) entry.id = tc.id;
                  if (tc.function?.name) entry.function.name += String(tc.function.name);
                  if (tc.function?.arguments) entry.function.arguments += String(tc.function.arguments);
                  toolCalls[index] = entry;
                }
              }
              if (choice.finish_reason) finishReason = String(choice.finish_reason);
            } catch {
              // Ignore keep-alive or partial chunks; only valid events reach the client.
            }
          }
        }

        const collected = Object.keys(toolCalls)
          .map((k) => toolCalls[Number(k)])
          .filter((tc) => tc.function.name.length > 0)
          .map((tc, i) => ({
            id: tc.id || `call_${i}_${Date.now()}`,
            type: "function",
            function: tc.function,
          }));

        send({
          done: true,
          finish_reason: finishReason ?? (collected.length > 0 ? "tool_calls" : "stop"),
          provider,
          tool_calls: collected,
        });
        controller.enqueue(encoder.encode("data: [DONE]\n\n"));
      } catch (err) {
        const message = err instanceof Error ? err.message : "stream interrupted";
        send({ error: { kind: "network", message: "The reply stream was interrupted", detail: message } });
        send({ done: true, finish_reason: "error" });
      } finally {
        try {
          controller.close();
        } catch {
          // already closed
        }
        try {
          await reader.cancel();
        } catch {
          // ignore
        }
      }
    },
  });

  return new Response(stream, {
    status: 200,
    headers: {
      ...CORS,
      "content-type": "text/event-stream; charset=utf-8",
      "cache-control": "no-cache, no-transform",
      "connection": "keep-alive",
      "x-accel-buffering": "no",
    },
  });
}

Deno.serve(async (req: Request) => {
  if (req.method === "OPTIONS") return new Response("ok", { headers: CORS });
  if (req.method !== "POST") return errorResponse("method", "Use POST", 405);

  let body: Record<string, unknown>;
  try {
    body = await req.json();
  } catch {
    return errorResponse("validation", "Request body must be JSON", 400);
  }

  const validationError = validate(body);
  if (validationError) return errorResponse("validation", validationError, 400);

  const provider = String(body.provider);
  const model = String(body.model);
  const stream = body.stream === true;
  const key = provider === "groq"
    ? Deno.env.get("GROQ_API_KEY") ?? ""
    : Deno.env.get("OPENROUTER_API_KEY") ?? "";

  if (!key) {
    return errorResponse(
      "config",
      `${provider === "groq" ? "Groq" : "OpenRouter"} is not configured on the server`,
      400,
      `Add ${provider === "groq" ? "GROQ_API_KEY" : "OPENROUTER_API_KEY"} as a Supabase Edge Function secret.`,
    );
  }

  const upstreamBody: Record<string, unknown> = {
    model,
    messages: sanitizeMessages(body.messages as WireMessage[]),
    stream,
  };
  if (Array.isArray(body.tools) && body.tools.length > 0) {
    upstreamBody.tools = body.tools;
    upstreamBody.tool_choice = "auto";
  }
  if (typeof body.temperature === "number") upstreamBody.temperature = body.temperature;
  if (typeof body.max_tokens === "number") upstreamBody.max_tokens = body.max_tokens;

  const headers: Record<string, string> = {
    "Authorization": `Bearer ${key}`,
    "Content-Type": "application/json",
    "Accept": stream ? "text/event-stream" : "application/json",
  };
  if (provider === "openrouter") {
    headers["HTTP-Referer"] = "https://my-ai-phone.app";
    headers["X-Title"] = "MY AI PHONE";
  }

  let upstream: Response;
  try {
    upstream = await fetch(UPSTREAM[provider], {
      method: "POST",
      headers,
      body: JSON.stringify(upstreamBody),
      signal: AbortSignal.timeout(stream ? 120_000 : 90_000),
    });
  } catch (err) {
    const message = err instanceof Error ? err.message : "network error";
    return errorResponse("network", "Could not reach the AI provider", 502, message);
  }

  if (!upstream.ok) {
    const mapped = mapUpstreamError(upstream.status, await upstream.text());
    const status = mapped.kind === "rate_limit" ? 429 : mapped.kind === "model_unavailable" ? 404 : 502;
    return json({ error: mapped }, status);
  }

  if (stream) return handleStreaming(upstream, provider);

  const payload = await upstream.json();
  const choice = payload?.choices?.[0];
  const message = choice?.message ?? {};
  const toolCalls = Array.isArray(message.tool_calls)
    ? message.tool_calls
      .map((tc: Record<string, unknown>, i: number) => ({
        id: String(tc.id ?? `call_${i}`),
        type: "function",
        function: {
          name: String((tc.function as Record<string, unknown>)?.name ?? ""),
          arguments: String((tc.function as Record<string, unknown>)?.arguments ?? "{}"),
        },
      }))
      .filter((tc: { function: { name: string } }) => tc.function.name.length > 0)
    : [];

  return json({
    id: payload?.id ?? null,
    model: payload?.model ?? model,
    content: typeof message.content === "string" ? message.content : "",
    tool_calls: toolCalls,
    finish_reason: choice?.finish_reason ?? "stop",
    usage: payload?.usage ?? null,
  });
});
