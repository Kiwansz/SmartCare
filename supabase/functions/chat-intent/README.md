# chat-intent (Supabase Edge Function)

Works out what a patient's chat message wants. It never reads or writes appointments and never
stores the message: the app decides what to do and logs the message through `log_chat_message`.

Request (with the patient's login token):
```json
{ "session_id": 12, "text": "nak cancel appt esok" }
```
Response:
```json
{ "intent": "CANCEL", "confidence": 0.91, "source": "OWN_MODEL",
  "slots": { "date": "2026-12-13", "time": null, "doctor_name": null, "doctor_id": null,
             "part_of_day": null, "week": null, "past_date": false } }
```
- `source`: `OWN_MODEL`, `RULE_FALLBACK` (no word of the message is known, intent `FALLBACK`,
  confidence 0) or `AI_API` (optional step 9, off).
- Errors: `401 UNAUTHORIZED`, `400 EMPTY_TEXT`, `400 TEXT_TOO_LONG` (over 300 characters),
  `400 BAD_SESSION`, `400 BAD_REQUEST`, `429 RATE_LIMITED` (over 20 a minute per user),
  `500 SERVER_ERROR`. The body is always `{ "error": "<code>" }`, never details.

| File | What it does |
|---|---|
| `index.ts` | Entry point: login check, doctor list, wiring |
| `handler.ts` | Request checks, rate limit, `classify()` (own model, then the AI fallback hook) |
| `nlp.ts` | `clean()`, `features()`, `vectorize()`, `predict()`: same steps as `ml/features.py` |
| `slots.ts` | `parseSlots()`: date, time, doctor, part of day (rules) |
| `model.json` | Weights, written by `python ml/train.py` (do not edit) |

Tests (no network needed): `deno test supabase/functions/chat-intent`

Deploy (the owner runs it): `npx supabase functions deploy chat-intent --project-ref <project ref> --use-api`

Try the live function: `powershell -ExecutionPolicy Bypass -File supabase\functions\chat-intent\try-chat-intent.ps1`

The rate limit is kept in memory, so it is per running copy of the function (best effort).
