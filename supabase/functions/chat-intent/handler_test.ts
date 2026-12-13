// deno test supabase/functions/chat-intent
import { ok, strictEqual } from "node:assert";
import functionModel from "./model.json" with { type: "json" };
import { classify, createHandler, type Deps, MAX_TEXT_LENGTH, RateLimiter } from "./handler.ts";
import { type IntentModel, loadModel } from "./nlp.ts";

const model = loadModel(functionModel as IntentModel);
const GOOD_TOKEN = "Bearer good-token";
// 10:00 on Saturday 12 December 2026 in Kuala Lumpur.
const NOW = new Date("2026-12-12T02:00:00Z");

function deps(overrides: Partial<Deps> = {}): Deps {
  return {
    model,
    verifyUser: (auth) => Promise.resolve(auth === GOOD_TOKEN ? "user-1" : null),
    loadDoctors: () => Promise.resolve([{ doctor_id: 7, full_name: "Aminah Rahman" }]),
    now: () => NOW,
    rateLimiter: new RateLimiter(20, 60_000),
    ...overrides,
  };
}

function post(body: unknown, auth: string | null = GOOD_TOKEN): Request {
  const headers: Record<string, string> = { "Content-Type": "application/json" };
  if (auth !== null) headers.Authorization = auth;
  return new Request("http://localhost/chat-intent", {
    method: "POST",
    headers,
    body: typeof body === "string" ? body : JSON.stringify(body),
  });
}

async function call(handler: (r: Request) => Promise<Response>, req: Request) {
  const res = await handler(req);
  return { status: res.status, body: await res.json() };
}

Deno.test("answers intent, confidence, source and slots", async () => {
  const { status, body } = await call(createHandler(deps()), post({ session_id: 12, text: "nak cancel appt esok" }));
  strictEqual(status, 200);
  strictEqual(body.intent, "CANCEL");
  strictEqual(body.source, "OWN_MODEL");
  ok(body.confidence > 0 && body.confidence <= 1);
  strictEqual(body.slots.date, "2026-12-13");
  strictEqual(body.slots.time, null);
  strictEqual(body.slots.doctor_name, null);
});

Deno.test("reads the doctor from the doctor list", async () => {
  const { body } = await call(createHandler(deps()), post({ session_id: 1, text: "book dr aminah lusa 3 petang" }));
  strictEqual(body.intent, "BOOK");
  strictEqual(body.slots.doctor_id, 7);
  strictEqual(body.slots.date, "2026-12-14");
  strictEqual(body.slots.time, "15:00");
});

Deno.test("doctor list failure still answers, without a doctor", async () => {
  const handler = createHandler(deps({ loadDoctors: () => Promise.reject(new Error("down")) }));
  const { status, body } = await call(handler, post({ session_id: 1, text: "book dr aminah" }));
  strictEqual(status, 200);
  strictEqual(body.slots.doctor_id, null);
});

Deno.test("needs a valid login", async () => {
  const handler = createHandler(deps());
  strictEqual((await call(handler, post({ session_id: 1, text: "hi" }, null))).status, 401);
  strictEqual((await call(handler, post({ session_id: 1, text: "hi" }, "Bearer bad"))).body.error, "UNAUTHORIZED");
  strictEqual((await call(handler, post({ session_id: 1, text: "hi" }, "Basic abc"))).status, 401);
});

Deno.test("rejects empty, too long and badly formed requests", async () => {
  const handler = createHandler(deps());
  strictEqual((await call(handler, post({ session_id: 1, text: "   " }))).body.error, "EMPTY_TEXT");
  strictEqual((await call(handler, post({ session_id: 1 }))).body.error, "EMPTY_TEXT");
  strictEqual((await call(handler, post({ session_id: 1, text: "a".repeat(MAX_TEXT_LENGTH + 1) }))).body.error, "TEXT_TOO_LONG");
  strictEqual((await call(handler, post({ session_id: 1, text: "a".repeat(MAX_TEXT_LENGTH) }))).status, 200);
  strictEqual((await call(handler, post({ session_id: "12", text: "hi" }))).body.error, "BAD_SESSION");
  strictEqual((await call(handler, post({ session_id: 0, text: "hi" }))).body.error, "BAD_SESSION");
  strictEqual((await call(handler, post("{not json"))).body.error, "BAD_REQUEST");
  strictEqual((await call(handler, post("[1,2]"))).body.error, "BAD_SESSION");
});

Deno.test("only POST (and OPTIONS for browsers)", async () => {
  const handler = createHandler(deps());
  strictEqual((await handler(new Request("http://localhost/chat-intent", { method: "GET" }))).status, 405);
  strictEqual((await handler(new Request("http://localhost/chat-intent", { method: "OPTIONS" }))).status, 204);
});

Deno.test("rate limit: 20 messages per minute per user", async () => {
  let now = NOW.getTime();
  const handler = createHandler(deps({ now: () => new Date(now) }));
  for (let i = 0; i < 20; i++) strictEqual((await call(handler, post({ session_id: 1, text: "hi" }))).status, 200);
  const blocked = await call(handler, post({ session_id: 1, text: "hi" }));
  strictEqual(blocked.status, 429);
  strictEqual(blocked.body.error, "RATE_LIMITED");
  now += 60_000;
  strictEqual((await call(handler, post({ session_id: 1, text: "hi" }))).status, 200);
});

Deno.test("rate limit is per user", () => {
  const limiter = new RateLimiter(2, 60_000);
  ok(limiter.allow("a", 0));
  ok(limiter.allow("a", 1));
  ok(!limiter.allow("a", 2));
  ok(limiter.allow("b", 2));
});

Deno.test("unknown words become a rule fallback with zero confidence", async () => {
  const { body } = await call(createHandler(deps()), post({ session_id: 1, text: "zzqx vvkk" }));
  strictEqual(body.intent, "FALLBACK");
  strictEqual(body.source, "RULE_FALLBACK");
  strictEqual(body.confidence, 0);
});

Deno.test("server errors never show details", async () => {
  const handler = createHandler(deps({ verifyUser: () => Promise.reject(new Error("secret detail")) }));
  const { status, body } = await call(handler, post({ session_id: 1, text: "hi" }));
  strictEqual(status, 500);
  strictEqual(body.error, "SERVER_ERROR");
});

Deno.test("AI fallback hook: only used below the threshold, and only with a known intent", async () => {
  let calls = 0;
  const ai = (intent: string) => () => {
    calls++;
    return Promise.resolve({ intent, confidence: 0.9 });
  };
  // Confident message: the hook is not called.
  const sure = await classify("cancel my appointment", { model, aiFallback: ai("BOOK") });
  strictEqual(sure.source, "OWN_MODEL");
  strictEqual(calls, 0);
  // Find a message the own model knows but is unsure about.
  let unsure: string | undefined;
  for (const text of ["saya nak", "nak tanya sikit", "boleh tolong", "macam mana ni", "ok boleh", "doktor"]) {
    const r = await classify(text, { model });
    if (r.source === "OWN_MODEL" && r.confidence < model.model.threshold) {
      unsure = text;
      break;
    }
  }
  ok(unsure, "no low-confidence message in the list; add one");
  strictEqual((await classify(unsure, { model, aiFallback: ai("BOOK") })).source, "AI_API");
  strictEqual(calls, 1);
  strictEqual((await classify(unsure, { model, aiFallback: ai("NOT_AN_INTENT") })).source, "OWN_MODEL");
  const failing = () => Promise.reject(new Error("timeout"));
  strictEqual((await classify(unsure, { model, aiFallback: failing })).source, "OWN_MODEL");
  // No hook (version 1): stays with the own model.
  strictEqual((await classify(unsure, { model })).source, "OWN_MODEL");
});
