# SmartCare: build the chatbot (Module 6, version 1)

> How to use this file: put it at `docs/SMARTCARE_CHATBOT_TASK.md` in the Android project. Then tell Claude Code: "Read docs/SMARTCARE_CHATBOT_TASK.md fully, then read the existing code and the docs it points to. Make a short plan and wait for my OK before changing any file."

## 0. Context
SmartCare is a patient appointment and follow-up Android app for one clinic (university project, 4 members). Kotlin, XML layouts with Material Components (not Compose), package `com.example.smartcare`, Supabase backend (Auth plus Postgres). Showcase date: **5 January 2027**, so keep the scope small and finish the basics first.

Already finished and merged into `main`: user accounts, admin web panel, appointment booking, cancel and reschedule (with database functions), doctor consultation, prescriptions, reports. The "Ask SmartCare" tile on the patient home still says "Coming soon". You will replace that single tile entry only.

Read before planning:
- `docs/SMARTCARE_CHATBOT_DESIGN.md` (the full design, this file is the build plan for it)
- `docs/SMARTCARE_APPOINTMENT_TASK.md` (business rules, error codes, function names, time zone)
- `docs/SMARTCARE_RESCHEDULE_TEST_TASK.md` (the read-only function that lists times for rescheduling)
- `docs/SMARTCARE_UI_TASK.md` (theme and shared components), `docs/SMARTCARE_PHASE2_TASK.md` (security pattern)
- `database/smartcare_db.sql` (tables `chat_session`, `chat_message`, `faq`, `appointment`, `appointment_slot`, `doctor`, `clinic_setting`)
- The existing patient home, appointment screens and repositories, to reuse the Supabase client and the booking data layer.

## 1. Goal and scope
A chat screen where a patient types in Malay, English or mixed. The bot works out the intent with **our own trained model**, asks for missing details, shows a confirm card, then calls the **existing** appointment functions.

**In scope (v1)**
1. Intents: `BOOK`, `CANCEL`, `VIEW_APPOINTMENTS`, `CLINIC_INFO`, `FAQ`, `GREETING`, `FALLBACK`. Add `RESCHEDULE` and `HUMAN_HELP` only after the others work.
2. Own intent model (TF-IDF plus logistic regression), trained in Python, run inside a Supabase Edge Function.
3. Rule-based slot reading (date, time, doctor name).
4. Dialogue with confirm card before every write action.
5. Chat history saved in `chat_session` and `chat_message`, with RLS.
6. FAQ answers from the `faq` table.
7. Evaluation numbers for the report (accuracy, confusion matrix).

**Out of scope**
- Photos, medicine scan, voice input, staff or doctor chatbot, public statistics questions, waitlist, reminders from chat.
- Any AI API in the first pass (it is an optional step 9).
- New libraries in the Android app without asking. Ask first.
- Changing login, sign up, profile or staff home files.

## 2. Hard rules
- Anon key only in the Android app, read from `local.properties` through BuildConfig. Any AI API key lives only as a Supabase Edge Function secret that **the user sets**. Never put keys, passwords or logins in any file, commit or chat. Never ask the user to paste one.
- Row Level Security on every table touched. Writes go through `security definer` functions with `search_path = public`, revoke from `public`, grant to `authenticated`. Use `current_user_id()` and `current_role_name()`.
- The bot never writes data by itself: book, cancel and reschedule run only after the patient presses **Confirm**, and only through the existing functions (`book_appointment`, `cancel_appointment`, `reschedule_appointment`).
- **No medical advice.** Symptom words get: "I can't give medical advice. Please see a doctor or call the clinic." Emergency words show the clinic phone and "call emergency services".
- FAQ and clinic info answers come from tables, never from generated text.
- Never show raw Supabase or API error text. Map error codes to friendly messages (section 6).
- Times are Asia/Kuala_Lumpur. In SQL use `(now() at time zone 'Asia/Kuala_Lumpur')`. In Kotlin and the Edge Function use clinic local time explicitly.
- Do not log or store IC numbers, phone numbers or emails in chat text. Mask digit runs of 8 or more.
- Git: work on a branch `feature/kiwansz-chatbot` from the latest `main`. Never touch `main`. One commit per finished step. **Do not push.** The user pushes and opens the Pull Request.
- **Never run SQL or deploy anything yourself.** Give the SQL file and the deploy commands to the user and wait.
- Do not rewrite working code. Extend it.

## 3. Architecture
```
Android chat screen
   | POST { session_id, text }   (user session, anon key)
   v
Supabase Edge Function  chat-intent   (stateless)
   1. clean text (lowercase, normalise slang: esok, x boleh, appt, cnsel)
   2. own model -> intent + confidence      (weights from model.json)
   3. slot parser (date, time, doctor name)
   4. return { intent, confidence, source, slots }
   v
App state machine decides the next step, calls the appointment functions, shows the result
   v
log_chat_message(...) saves each message with intent, confidence, outcome
```
`source` is `OWN_MODEL`, `AI_API` or `RULE_FALLBACK`. Keep a single place in the function where the optional AI fallback plugs in (step 9), so adding it later changes nothing else.

Fallback when confidence is low: below 0.70 and no AI fallback, show quick-reply chips (Book, My appointments, Clinic info, FAQ). Never guess a write action from a low-confidence message.

## 4. Intents, example messages and actions
| Intent | Examples | Slots | Action |
|---|---|---|---|
| BOOK | nak buat appointment esok / book a doctor | doctor?, date?, time? | doctor chips, date, slot chips, confirm, `book_appointment` |
| CANCEL | batalkan temujanji saya / cancel my appt | which appointment | list own active appointments, confirm, `cancel_appointment` |
| VIEW_APPOINTMENTS | bila appointment saya / my appointments | none | list own upcoming appointments (read only) |
| CLINIC_INFO | klinik buka pukul berapa / clinic address | none | `clinic_setting` (name, address, phone) plus fixed text |
| FAQ | macam mana nak check in / how do I cancel | topic | best match in `faq` |
| GREETING | hi / assalamualaikum / hello | none | greeting plus menu chips |
| FALLBACK | anything else | none | "Sorry, I did not get that" plus chips |
| RESCHEDULE (later) | tukar ke hari isnin | new date/time | reuse the Reschedule data function, confirm, `reschedule_appointment` |
| HUMAN_HELP (later) | nak cakap dengan staff | none | show clinic phone |

Slots are read by **rules**, not the model: hari ini, esok, lusa, isnin to ahad, next week, 3pm, 3 petang, pagi, petang, and a doctor name matched (case-insensitive, partial) against `doctor.full_name` of active doctors. Dates return as `yyyy-MM-dd`.

## 5. Dialogue state (kept in the app)
```
IDLE | COLLECTING(intent, slots) | CONFIRMING(action, params)
```
- COLLECTING asks for the next missing slot with chips ("Which doctor?", "Which day?", then free slot chips, future `OPEN` slots only, same rules as the normal booking screen).
- CONFIRMING shows the confirm card. Yes or No by button, or typed ya, ok, boleh, tak, jangan, cancel.
- A new message with a strong different intent (confidence >= 0.80) resets the flow. "batal", "stop", "tak jadi" returns to IDLE.
- Success: show the check-in code large (book) or a short confirmation (cancel).

## 6. Error code to bot message
| Code | Message |
|---|---|
| SLOT_UNAVAILABLE | That slot was just taken. Pick another time? (show chips) |
| MAX_ACTIVE_REACHED | You already have the maximum active appointments. Cancel one first? |
| PAST_CUTOFF | Cancellation closes N hours before the appointment. Please contact the clinic. (N from `clinic_setting.cancel_cutoff_hours`) |
| NOT_FOUND, NOT_ALLOWED, anything else | Something went wrong. Please try again or contact the clinic. |

## 7. Database work
Create `supabase/chatbot_module.sql` and `supabase/chatbot_rollback.sql` (idempotent, `create or replace`, `drop policy if exists`). The rollback disables RLS on the three tables.
- `start_chat_session()` returns the new `session_id` for `current_user_id()`.
- `log_chat_message(p_session_id, p_sender, p_text, p_intent, p_confidence, p_outcome)`: checks the session belongs to the caller, masks digit runs of 8 or more in the text, inserts one `chat_message`.
- RLS `chat_session` and `chat_message`: a patient reads only their own rows. STAFF, DOCTOR and ADMIN read all (for evaluation). No direct insert, update or delete for anyone.
- RLS `faq`: any logged-in user reads rows with `is_active`. Insert and update only for STAFF and ADMIN.
- Seed `faq` with 12 to 15 clear Malay and English entries (how to book, cancel rules and cut-off, check-in with the code, what to bring, opening hours, no-show and grace period, how to change phone number, forgot password). Read the numbers (cut-off hours, grace period) from `clinic_setting` in the answer text where possible. Fake or generic content only, nothing private.
- Give the user a test query for each function, and one anon-key request with no login that must return nothing from `chat_message`.

## 8. Edge Function contract
Folder `supabase/functions/chat-intent/`. TypeScript, Deno.
Request: `{ "session_id": 12, "text": "nak cancel appt esok" }`
Response:
```json
{ "intent": "CANCEL", "confidence": 0.91, "source": "OWN_MODEL",
  "slots": { "date": "2026-12-13", "time": null, "doctor_name": null } }
```
- Require a logged-in user (verify the JWT). Reject empty text and text over 300 characters.
- Rate limit: 20 messages per minute per user.
- Load `model.json` once (vocabulary, idf weights, class coefficients, intercepts) and run TF-IDF plus softmax in plain TypeScript. No Python on the server.
- Keep the code small and testable: `clean()`, `vectorize()`, `predict()`, `parseSlots()` as separate functions with a few unit tests.
- Give the user the deploy command and wait. Never deploy yourself.

## 9. Own model: dataset and training
Folder `ml/` in the Android repo (or the user's chosen location):
```
ml/dataset/intents.csv     text,intent
ml/train.py                trains, evaluates, exports model.json
ml/eval_report.md          generated numbers for the workshop report
```
Dataset rules:
- At least **40 messages per intent** for v1 intents, mixed Malay, English and casual spelling, with typos and slang. Include 40 or more FALLBACK messages (random chat, off-topic, gibberish, symptom descriptions, "terima kasih").
- Never put real names, IC numbers or phone numbers in the dataset.
- Keep a separate `intents_holdout.csv` of 30 messages the model never trains on.

Starter examples (expand each intent to 40 or more, vary the wording):
```
BOOK: nak buat appointment esok | book a doctor for tomorrow | saya nak jumpa doktor | boleh book slot hari jumaat | i want to make an appointment | tempah temujanji | nk book appt lusa pagi | need to see doctor this week
CANCEL: batalkan temujanji saya | cancel my appointment | nak cancel appt esok | x jadi datang, batal je | i can't come, please cancel | tak dapat hadir, cancel booking | cnsel appt
VIEW_APPOINTMENTS: bila appointment saya | show my appointments | ada temujanji tak minggu ni | when is my next visit | senarai temujanji saya | check my booking
CLINIC_INFO: klinik buka pukul berapa | what time does the clinic open | alamat klinik di mana | clinic phone number | waktu operasi | where is the clinic | nombor telefon klinik
FAQ: macam mana nak check in | how do I check in | apa kena bawa masa datang | what is the cancel policy | berapa lama boleh lambat | how early should i arrive | kalau lupa password macam mana
GREETING: hi | hello | assalamualaikum | selamat pagi | hai | hey there
FALLBACK: terima kasih | asdfgh | what is the weather | saya demam dan sakit kepala | tolong saya | cuaca hari ini | bagi resepi nasi goreng
```
Training:
- scikit-learn: `TfidfVectorizer` (word 1 to 2-grams plus char 3 to 5-grams, lowercase) and `LogisticRegression`. 80/20 split with a fixed random seed, plus the holdout file.
- Print accuracy, per-intent precision and recall, and a confusion matrix. Save them in `ml/eval_report.md` and as a PNG of the matrix.
- Export `model.json` and copy it next to the Edge Function. Add a Python test that runs 5 sample messages through the exported weights in plain code and checks they match scikit-learn's prediction (to prove the TypeScript version will agree).
- Ask the user before installing Python packages.

## 10. Android chat screen (Clinic Sky theme, Figtree)
Reuse the existing theme, gradient header, pill buttons and floating-label fields. Screens already designed (the user can give screenshots): start with greeting and chips, booking with doctor cards and time chips, confirm card, success with the check-in code, error and safety states, unknown and offline states.
- Header: gradient, back button, "SmartCare Assistant", online dot.
- Bot bubble left (soft `#E3F4FC`), patient bubble right (`#0770A0`, white text), time under patient bubbles.
- Quick-reply chips (pill, accent border) under the last bot message, minimum 44dp tall.
- Confirm card with Confirm (gradient pill) and Cancel.
- Typing indicator while the Edge Function runs. Input bar at the bottom, send button disabled when empty.
- States: loading, empty start, error bubble with Retry, offline message.
- Accessibility: real buttons, content descriptions on icon buttons, text contrast 4.5:1.
- Entry: replace only the "Ask SmartCare" tile entry on the patient home. Tell the user the exact line you changed.
- Patients only. If a staff account somehow opens it, show a friendly "available for patients" message.
- Keep conversation state in a ViewModel so rotation does not lose it. Never show raw errors. Never crash on empty input.

## 11. Order of work
1. Read this file, the docs in section 0 and the current code. Reply with a short plan. Wait for the user's OK.
2. **Dataset and training** (`ml/`): build `intents.csv`, train, evaluate, export `model.json`. Commit. Show the user the accuracy and confusion matrix.
3. Edge Function `chat-intent` with the model and the slot parser, plus tests. Commit. Give the user the deploy command and a `curl` test, and wait.
4. SQL file (sessions, log function, RLS, FAQ seed). Commit. The user runs it in two stages (functions first, RLS second) and tests.
5. Android chat UI with a fake bot reply (no network yet): bubbles, chips, confirm card, states. Commit. The user checks it on the emulator.
6. Connect the UI to the Edge Function and save messages with `log_chat_message`. Intents `GREETING`, `CLINIC_INFO`, `FAQ`, `FALLBACK`, `VIEW_APPOINTMENTS`. Commit. User tests.
7. Actions: `BOOK`, then `CANCEL`, with the state machine, confirm card and error mapping. Commit after each. User tests with two patient accounts and one slot inside the cut-off.
8. Turn RLS on (if it was left for last) and retest every chat flow. Then `RESCHEDULE` and `HUMAN_HELP` if time allows.
9. **Optional, only if time is left and the user asks:** AI API fallback behind a flag `AI_FALLBACK_ENABLED` (default off). Used only when own-model confidence is below 0.70. Returns JSON (intent and slots) only, its text is never shown, 4 second timeout, switch between providers on failure, stop calling it for a few minutes after 3 failures, never send names, IC numbers or phone numbers. The user sets the key as an Edge Function secret.
10. Unit tests, cleanup, friendly messages for every error code, final report.

## 12. Tests to add
- Slot parser: esok, lusa, hari ini, weekday names, 3pm, 3 petang, doctor name partial match, past dates rejected.
- Text cleaning and slang normalisation.
- Prediction agrees with the Python export on sample messages.
- State machine: collect, confirm, cancel the flow, interrupt with a new intent.
- Error code to message mapping, digit masking in `log_chat_message`.
- Cut-off boundary (reuse the Appointment tests if present).

## 13. Demo script (the showcase)
One patient account: greeting, ask opening hours, FAQ question, book with chips and confirm, see the check-in code, view appointments, cancel with confirm, a message the bot cannot understand, a symptom message (safe reply), and one low-connection case (Edge Function unreachable shows the chips instead of crashing).

## 14. Final report (what to tell the user)
What works, what the user tested, the exact SQL run, the Edge Function deploy command used, accuracy and confusion matrix numbers, the line changed in the patient home, the list of intents and anything still open. Do not mention or store any key.

## 15. Done when
- A patient can book, view and cancel by chatting, with the same business rules as the normal screens, and confirm before every write.
- Unknown input never crashes the bot and never triggers an action.
- Symptom messages never get medical advice.
- Own-model accuracy on the 20 percent test split and on the holdout file is measured and written to `ml/eval_report.md`.
- RLS is on for `chat_session`, `chat_message` and `faq`, and an anon request with no login reads nothing from them.
- No key or password in any file, the app builds, tests pass, `local.properties` is not committed, and nothing was pushed.
