// MY AI PHONE — model catalog gateway.
// Provider API keys live only in Supabase Edge Function secrets; the Android client
// never sees them. Free status is derived exclusively from real provider metadata.

const CORS: Record<string, string> = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Headers": "authorization, x-client-info, apikey, content-type",
  "Access-Control-Allow-Methods": "GET, POST, OPTIONS",
};

const OPENROUTER_MODELS = "https://openrouter.ai/api/v1/models";
const GROQ_MODELS = "https://api.groq.com/openai/v1/models";

type CatalogModel = {
  id: string;
  name: string;
  provider: string;
  context_length: number | null;
  prompt_price_per_million: number | null;
  completion_price_per_million: number | null;
  supports_tools: boolean;
  free: boolean;
  free_reason: string | null;
  description: string | null;
};

const json = (body: unknown, status = 200) =>
  new Response(JSON.stringify(body), {
    status,
    headers: { ...CORS, "content-type": "application/json" },
  });

const fail = (kind: string, message: string, status = 500, detail?: string) =>
  json({ error: { kind, message, detail: detail ?? null } }, status);

/** Per-token price string -> per-million-token number (null when absent/invalid). */
function perMillion(value: unknown): number | null {
  if (value === null || value === undefined) return null;
  const n = Number(value);
  if (!Number.isFinite(n)) return null;
  return Math.round(n * 1_000_000 * 1e6) / 1e6;
}

function fetchJson(url: string, headers: Record<string, string>): Promise<Response> {
  return fetch(url, { headers, signal: AbortSignal.timeout(20_000) });
}

async function openRouterCatalog(): Promise<Response> {
  const key = Deno.env.get("OPENROUTER_API_KEY") ?? "";
  const headers: Record<string, string> = {
    "Accept": "application/json",
    "HTTP-Referer": "https://my-ai-phone.app",
    "X-Title": "MY AI PHONE",
  };
  if (key) headers["Authorization"] = `Bearer ${key}`;

  const resp = await fetchJson(OPENROUTER_MODELS, headers);
  if (!resp.ok) {
    const detail = (await resp.text()).slice(0, 400);
    return fail("provider", "OpenRouter model list could not be loaded", 502, detail);
  }
  const payload = await resp.json() as { data?: Array<Record<string, unknown>> };
  const raw = Array.isArray(payload.data) ? payload.data : [];

  const models: CatalogModel[] = raw.map((m) => {
    const id = String(m.id ?? "");
    const pricing = (m.pricing ?? {}) as Record<string, unknown>;
    const prompt = perMillion(pricing.prompt);
    const completion = perMillion(pricing.completion);
    const request = perMillion(pricing.request);
    const params = Array.isArray(m.supported_parameters) ? (m.supported_parameters as string[]) : [];
    // Free is provable only when every published price component is exactly zero.
    const free = prompt === 0 && completion === 0 && (request === null || request === 0);
    return {
      id,
      name: String(m.name ?? id),
      provider: "openrouter",
      context_length: typeof m.context_length === "number" ? (m.context_length as number) : null,
      prompt_price_per_million: prompt,
      completion_price_per_million: completion,
      supports_tools: params.includes("tools"),
      free,
      free_reason: free ? "OpenRouter pricing metadata shows $0 prompt and completion" : null,
      description: typeof m.description === "string" ? m.description : null,
    };
  }).filter((m) => m.id.length > 0 && m.id !== "auto");

  models.unshift({
    id: "openrouter/free",
    name: "OpenRouter Free Router",
    provider: "openrouter",
    context_length: null,
    prompt_price_per_million: 0,
    completion_price_per_million: 0,
    supports_tools: true,
    free: true,
    free_reason: "OpenRouter's own router restricted to free models",
    description: "Routes to an available free model. Availability and rate limits change over time.",
  });

  return json({
    provider: "openrouter",
    fetched_at: new Date().toISOString(),
    verification: "pricing_metadata",
    note: key
      ? "Free means the provider's published price for this model is $0 per token right now. Limits can change without notice."
      : "OPENROUTER_API_KEY is not set on the server, so chat will fail until you add it as a function secret. This list is the public catalog.",
    models,
  });
}

async function groqCatalog(): Promise<Response> {
  const key = Deno.env.get("GROQ_API_KEY") ?? "";
  if (!key) {
    return fail(
      "config",
      "Groq is not configured on the server",
      400,
      "Add GROQ_API_KEY as a Supabase Edge Function secret.",
    );
  }
  const resp = await fetchJson(GROQ_MODELS, { "Authorization": `Bearer ${key}`, "Accept": "application/json" });
  if (!resp.ok) {
    const detail = (await resp.text()).slice(0, 300);
    return fail(
      resp.status === 401 ? "provider_auth" : "provider",
      resp.status === 401 ? "Groq rejected the server API key" : "Groq model list could not be loaded",
      502,
      detail,
    );
  }
  const payload = await resp.json() as { data?: Array<Record<string, unknown>> };
  const raw = Array.isArray(payload.data) ? payload.data : [];

  // Groq publishes no per-model pricing. Only operator-verified entries are marked free.
  const allowlist = new Set(
    (Deno.env.get("GROQ_FREE_MODELS") ?? "").split(",").map((s) => s.trim()).filter((s) => s.length > 0),
  );

  const models: CatalogModel[] = raw.map((m) => {
    const id = String(m.id ?? "");
    const free = allowlist.has(id);
    return {
      id,
      name: id,
      provider: "groq",
      context_length: typeof m.context_window === "number" ? (m.context_window as number) : null,
      prompt_price_per_million: null,
      completion_price_per_million: null,
      supports_tools: true,
      free,
      free_reason: free ? "Verified by the server operator (GROQ_FREE_MODELS)" : null,
      description: m.owned_by ? `Served by ${String(m.owned_by)}` : null,
    };
  }).filter((m) => m.id.length > 0);

  return json({
    provider: "groq",
    fetched_at: new Date().toISOString(),
    verification: allowlist.size > 0 ? "operator_allowlist" : "unavailable",
    note: allowlist.size > 0
      ? "Groq does not publish per-model pricing in its API. Models marked free were verified by the server operator. Rate limits apply per account and can change."
      : "Groq does not publish per-model pricing in its API, so MY AI PHONE cannot verify which models are free for your account. Pick a model manually; free-tier limits depend on your Groq plan.",
    models,
  });
}

Deno.serve(async (req: Request) => {
  if (req.method === "OPTIONS") return new Response("ok", { headers: CORS });
  if (req.method !== "GET" && req.method !== "POST") return fail("method", "Use GET", 405);

  const provider = (new URL(req.url).searchParams.get("provider") ?? "openrouter").toLowerCase();
  try {
    if (provider === "openrouter") return await openRouterCatalog();
    if (provider === "groq") return await groqCatalog();
    return fail("validation", "Unknown provider", 400);
  } catch (err) {
    const message = err instanceof Error ? err.message : "Unexpected failure";
    const timedOut = /timeout|abort/i.test(message);
    return fail(timedOut ? "network" : "provider", "Could not reach the provider", 502, message);
  }
});
