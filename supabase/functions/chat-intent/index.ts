// Supabase Edge Function: chat-intent
// POST { "session_id": 12, "text": "nak cancel appt esok" } with the patient's login token.
// Returns { intent, confidence, source, slots }. See handler.ts.

import modelJson from "./model.json" with { type: "json" };
import { createHandler, RateLimiter } from "./handler.ts";
import { type IntentModel, loadModel } from "./nlp.ts";
import type { Doctor } from "./slots.ts";

const SUPABASE_URL = Deno.env.get("SUPABASE_URL") ?? "";
const ANON_KEY = Deno.env.get("SUPABASE_ANON_KEY") ?? "";
const TIMEOUT_MS = 3000;
const DOCTOR_CACHE_MS = 5 * 60_000;

const model = loadModel(modelJson as IntentModel);

function headers(authorization: string, apikey: string | null): HeadersInit {
  return { Authorization: authorization, apikey: ANON_KEY || apikey || "" };
}

/** Asks Supabase Auth who the token belongs to. Invalid or expired tokens give null. */
async function verifyUser(authorization: string, apikey: string | null): Promise<string | null> {
  const res = await fetch(`${SUPABASE_URL}/auth/v1/user`, {
    headers: headers(authorization, apikey),
    signal: AbortSignal.timeout(TIMEOUT_MS),
  });
  if (!res.ok) {
    await res.body?.cancel();
    return null;
  }
  const user = await res.json();
  return typeof user?.id === "string" ? user.id : null;
}

// Active doctors change rarely, so one list is shared for a few minutes.
let doctorCache: { at: number; doctors: Doctor[] } | null = null;

/** Reads active doctors with the caller's own login, so the table's RLS still applies. */
async function loadDoctors(authorization: string, apikey: string | null): Promise<Doctor[]> {
  if (doctorCache && Date.now() - doctorCache.at < DOCTOR_CACHE_MS) return doctorCache.doctors;
  const res = await fetch(`${SUPABASE_URL}/rest/v1/doctor?select=doctor_id,full_name&is_active=eq.true`, {
    headers: headers(authorization, apikey),
    signal: AbortSignal.timeout(TIMEOUT_MS),
  });
  if (!res.ok) {
    await res.body?.cancel();
    throw new Error("doctor list unavailable");
  }
  const rows = await res.json();
  const doctors: Doctor[] = (Array.isArray(rows) ? rows : [])
    .filter((r) => typeof r?.doctor_id === "number" && typeof r?.full_name === "string")
    .map((r) => ({ doctor_id: r.doctor_id, full_name: r.full_name }));
  doctorCache = { at: Date.now(), doctors };
  return doctors;
}

Deno.serve(createHandler({
  model,
  verifyUser,
  loadDoctors,
  now: () => new Date(),
  rateLimiter: new RateLimiter(20, 60_000),
  // aiFallback: step 9 (off in version 1). Plug it in here and nowhere else.
}));
