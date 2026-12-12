// HTTP handler for chat-intent. Stateless: works out the intent and slots of one message,
// never reads or writes appointments and never stores the text.
// Everything outside (login check, doctor list, clock, AI fallback) comes in through Deps,
// so the tests can run it without a network.

import { type LoadedModel, predict } from "./nlp.ts";
import { clinicToday, type Doctor, parseSlots, type Slots } from "./slots.ts";

export type Source = "OWN_MODEL" | "AI_API" | "RULE_FALLBACK";

export interface IntentResult {
  intent: string;
  confidence: number;
  source: Source;
  slots: Slots;
}

/** What an AI fallback may return (step 9). Only labels, never text for the patient. */
export interface AiGuess {
  intent: string;
  confidence: number;
}

export interface Deps {
  model: LoadedModel;
  /** The caller's user id when the Authorization header holds a valid login, else null. */
  verifyUser(authorization: string, apikey: string | null): Promise<string | null>;
  /** Active doctors (id and full name). May throw; slots then have no doctor. */
  loadDoctors(authorization: string, apikey: string | null): Promise<Doctor[]>;
  now(): Date;
  rateLimiter: RateLimiter;
  /** Optional AI fallback for low-confidence messages. Off (undefined) in version 1. */
  aiFallback?: (text: string) => Promise<AiGuess | null>;
}

export const MAX_TEXT_LENGTH = 300;

const CORS_HEADERS = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Headers": "authorization, x-client-info, apikey, content-type",
  "Access-Control-Allow-Methods": "POST, OPTIONS",
};

/** Sliding window: at most [limit] requests per user in [windowMs]. Kept in memory per instance. */
export class RateLimiter {
  private hits = new Map<string, number[]>();

  constructor(private limit = 20, private windowMs = 60_000) {}

  allow(userId: string, nowMs: number): boolean {
    const recent = (this.hits.get(userId) ?? []).filter((t) => nowMs - t < this.windowMs);
    if (recent.length >= this.limit) {
      this.hits.set(userId, recent);
      return false;
    }
    recent.push(nowMs);
    this.hits.set(userId, recent);
    if (this.hits.size > 5000) this.prune(nowMs);
    return true;
  }

  private prune(nowMs: number) {
    for (const [user, times] of this.hits) {
      if (times.every((t) => nowMs - t >= this.windowMs)) this.hits.delete(user);
    }
  }
}

function json(status: number, body: unknown): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { ...CORS_HEADERS, "Content-Type": "application/json" },
  });
}

const fail = (status: number, error: string) => json(status, { error });

/** Own model first; the single place where the optional AI fallback plugs in. */
export async function classify(
  text: string,
  deps: Pick<Deps, "model" | "aiFallback">,
): Promise<{ intent: string; confidence: number; source: Source }> {
  const prediction = predict(deps.model, text);
  if (prediction.known === 0) {
    // Nothing in the message is known to the model (gibberish, emoji only, another language).
    return { intent: "FALLBACK", confidence: 0, source: "RULE_FALLBACK" };
  }
  if (prediction.confidence < deps.model.model.threshold && deps.aiFallback) {
    const guess = await deps.aiFallback(text).catch(() => null);
    if (guess && deps.model.model.classes.includes(guess.intent)) {
      return { intent: guess.intent, confidence: round(guess.confidence), source: "AI_API" };
    }
  }
  return { intent: prediction.intent, confidence: round(prediction.confidence), source: "OWN_MODEL" };
}

function round(n: number): number {
  return Math.round(n * 1000) / 1000;
}

export function createHandler(deps: Deps): (req: Request) => Promise<Response> {
  const isCommonWord = (word: string) => deps.model.vocab.has("w:" + word);

  return async (req: Request): Promise<Response> => {
    if (req.method === "OPTIONS") return new Response(null, { status: 204, headers: CORS_HEADERS });
    if (req.method !== "POST") return fail(405, "METHOD_NOT_ALLOWED");

    try {
      const authorization = req.headers.get("Authorization") ?? "";
      const apikey = req.headers.get("apikey");
      if (!/^Bearer \S+$/.test(authorization)) return fail(401, "UNAUTHORIZED");
      const userId = await deps.verifyUser(authorization, apikey);
      if (!userId) return fail(401, "UNAUTHORIZED");

      if (!deps.rateLimiter.allow(userId, deps.now().getTime())) return fail(429, "RATE_LIMITED");

      let body: unknown;
      try {
        body = await req.json();
      } catch {
        return fail(400, "BAD_REQUEST");
      }
      if (typeof body !== "object" || body === null) return fail(400, "BAD_REQUEST");
      const { session_id: sessionId, text } = body as Record<string, unknown>;
      if (typeof sessionId !== "number" || !Number.isInteger(sessionId) || sessionId <= 0) {
        return fail(400, "BAD_SESSION");
      }
      if (typeof text !== "string" || text.trim() === "") return fail(400, "EMPTY_TEXT");
      const message = text.trim();
      if (message.length > MAX_TEXT_LENGTH) return fail(400, "TEXT_TOO_LONG");

      const doctors = await deps.loadDoctors(authorization, apikey).catch(() => [] as Doctor[]);
      const result: IntentResult = {
        ...(await classify(message, deps)),
        slots: parseSlots(message, clinicToday(deps.now()), doctors, deps.model.model.slang, isCommonWord),
      };
      return json(200, result);
    } catch (error) {
      // Never log the message text or the error details (they can hold personal data).
      console.error("chat-intent failed:", error instanceof Error ? error.name : typeof error);
      return fail(500, "SERVER_ERROR");
    }
  };
}
