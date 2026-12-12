# SmartCare Assistant (chatbot): final report

Branch `feature/kiwansz-chatbot`, made from `main`. Nothing has been pushed. The owner pushes the branch and opens the Pull Request.
No key, password or token appears in any file or commit. `local.properties` is not committed.

## 1. What works

The patient home's **Ask SmartCare** tile opens the SmartCare Assistant. The chat understands Malay and English, including short forms and typos.

| The patient says or taps | The bot does |
|---|---|
| hi / assalamualaikum | Greets and shows the menu chips |
| klinik buka pukul berapa | Clinic name, address, phone and hours, read from `clinic_setting` and the `faq` table |
| apa perlu bawa / lupa password | The matching FAQ answer from the `faq` table. Vague questions get the list of questions to tap |
| nak buat appointment esok | Asks for the day, doctor and time, then shows a confirm card. `book_appointment` runs only after **Confirm**, and the check-in code is shown |
| bila appointment saya | The patient's own upcoming appointments |
| nak cancel appointment | Asks which appointment and checks the cut-off. Shows a confirm card; `cancel_appointment` runs only after **Yes, cancel it** |
| tukar appointment ke hari isnin | Asks which appointment, checks the cut-off, then asks for the new day. Shows the same doctor's times first and other doctors only if that doctor is busy. `reschedule_appointment` runs only after **Yes, change it**, and the new check-in code is shown |
| nak cakap dengan staff | Says staff can't reply in the chat and gives the clinic phone and hours |
| saya demam / sakit dada | "I can't give medical advice", with the clinic phone. Emergency words also get **Call 999**. This check runs on the phone before the model, so it works offline |
| asdfgh, or anything unclear (confidence under 0.70) | "Sorry, I didn't get that", with chips. It never starts an action |

Rules kept everywhere:
- **No write without Confirm.** Book, cancel and reschedule go only through the existing database functions, which check every rule again: the booking limit, the cut-off, full slots and the slot being in the past.
- **The booking limit is checked first.** A patient at the limit is told straight away, before being asked for a day, doctor or time.
- **No raw error text.** Every database refusal is mapped to a friendly message in one place, `ChatErrors.kt`, with a unit test for each sentence. Anything unknown gives "Something went wrong. Please try again or contact the clinic."
- **Connection problems:**
  - No connection shows a "No connection" card with **Retry**.
  - The header changes to **Offline · check your connection**.
  - "Too many messages" and "Please log in again" have their own messages.
  - The conversation is kept.
- **Rotation keeps the conversation.** It is held in a ViewModel.
- **Patients only.** Any other account sees "The SmartCare Assistant is available for patients only."
- **What the log stores:**
  - Every turn is saved through `start_chat_session` and `log_chat_message`.
  - The database hides runs of 8 or more digits, and emails, before saving.
  - Check-in codes are never written to the log.
  - Intent, confidence, source and outcome are stored on the patient's message, which is what the Reports dashboard reads.

## 2. What the owner tested
- Ran the SQL files listed in section 3 and pasted each result. Both test runs printed "ALL CHECKS PASSED".
- Deployed `chat-intent` twice, in step 5 and again in step 7 after retraining.
- In the emulator:
  - Booked an appointment through the chat (hanani, Fri 18 Dec 2026, 4:20 PM) and got a check-in code. This test found that 10-character codes did not fit the card, which is now fixed.
  - Checked the chat screen, the bot answers and each step's changes.

Tested by Claude in the emulator with the owner's patient account:
- Every chip and the typed messages in section 1.
- The booking refused by the database at the active-appointment limit.
- The cancel and reschedule confirm cards, closed with **Keep it** or **Keep current**. Nothing was changed, and the logs show no cancel or reschedule call.
- The FAQ matched in Malay.
- Airplane mode, then Retry.
- Rotation.
- No crashes in the log.

## 3. SQL run in the Supabase SQL Editor (by the owner, in this order)
1. `supabase/chatbot_preflight.sql`: read only. Checked the tables, columns and existing functions.
2. `supabase/chatbot_preflight_2.sql`: read only. Printed the exact error sentences of the appointment functions.
3. `supabase/chatbot_module.sql` (part A): the chat functions (`start_chat_session`, `log_chat_message`, `get_chat_faq`, `chat_mask_text`) and the 15 FAQ entries.
4. `supabase/chatbot_tests.sql`: printed "ALL CHECKS PASSED (functions only; ...)".
5. `supabase/chatbot_module_rls.sql` (part B): RLS on `chat_session`, `chat_message` and `faq`. Readers are the patient (own rows) and ADMIN only.
6. `supabase/chatbot_tests.sql` again: printed "ALL CHECKS PASSED (functions and RLS)".

Undo, if ever needed: `supabase/chatbot_rollback.sql`. It has not been run.

Security retest (step 7):
- `supabase/chatbot_anon_check.ps1`: every chat table and function returns HTTP 401 to the anon key with no login.
- `chat-intent` with no login also returns HTTP 401.

## 4. Edge Function deploy command (run by the owner)
```
npx supabase login
npx supabase functions deploy chat-intent --project-ref nrqvwwsgophmtaotsrlk --use-api
```
The CLI warns that `--project-ref` will be replaced by `--remote=<ref>` in v4. The command still works today.

## 5. Own model: accuracy
- TF-IDF (words and character pieces) plus logistic regression, trained in `ml/` and run in the Edge Function from `model.json`.
- No outside AI service is used.
- Full details: `ml/eval_report.md`. Confusion matrices: `ml/confusion_matrix_test.png` and `ml/confusion_matrix_holdout.png`.

| Set | Messages | Accuracy | Macro F1 | Accuracy when confident (≥ 0.70) | Wrong action intent when confident |
|---|---|---|---|---|---|
| 20% test split | 147 | **87.1%** | 0.878 | 93.2% | 2 |
| Holdout file (never trained on) | 38 | **92.1%** | 0.925 | 97.1% | 0 |

- **Dataset:** 733 messages in `ml/dataset/intents.csv`, plus 38 holdout messages. No real names, IC numbers or phone numbers.
- **Before RESCHEDULE and HUMAN_HELP were added (7 intents):** 85.8% on the test split and 90.0% on the holdout file.
- **"Wrong action intent when confident"** counts messages that would wrongly start a book, cancel or reschedule flow. Even then nothing is written, because the patient must still press Confirm.

Holdout confusion matrix (rows are the true intent):

| True \ Predicted | BOOK | CANCEL | RESCHED | VIEW | INFO | FAQ | GREET | HUMAN | FALLBK |
|---|---|---|---|---|---|---|---|---|---|
| BOOK | 4 | | | | | | | | |
| CANCEL | | 3 | | 1 | | | | | |
| RESCHEDULE | | | 4 | | | | | | |
| VIEW_APPOINTMENTS | | | | 4 | | | | | |
| CLINIC_INFO | | | | | 3 | | | | 1 |
| FAQ | | | | | | 4 | | | |
| GREETING | | | | | | | 4 | | |
| HUMAN_HELP | | | | | | | | 4 | |
| FALLBACK | | | | | | 1 | | | 5 |

## 6. Intents
`GREETING`, `CLINIC_INFO`, `FAQ`, `VIEW_APPOINTMENTS`, `BOOK`, `CANCEL`, `RESCHEDULE`, `HUMAN_HELP`, `FALLBACK`.

## 7. The one line changed outside the chat
`app/src/main/java/com/example/smartcare/HomeActivity.kt`, lines 47–49. The `tileChat` entry used to show "Coming soon". It now opens the chat:
```kotlin
setupTile(R.id.tileChat, R.drawable.ic_sc_chat, R.string.tile_chat, R.string.tile_chat_sub, chat = true) {
    startActivity(Intent(this, com.example.smartcare.chat.ChatActivity::class.java))
}
```
`AndroidManifest.xml` registers `.chat.ChatActivity`. No new libraries were added, and no Module 1 files were changed.

## 8. Tests
- **Android unit tests:** 136, all passing. 67 of them are chat tests:
  - state machine
  - book, cancel and reschedule
  - error mapping
  - safety words
  - FAQ matching
  - Edge Function reply parsing
  - log text
- **Edge Function:** 33 Deno tests, all passing (slot parser, text clean-up, prediction, request checks).
- **Model export:** 10 Python tests, all passing. They check that the plain-code prediction matches scikit-learn.

Commands:
```
./gradlew :app:testDebugUnitTest
deno test supabase/functions/chat-intent
python -m unittest discover -s ml -p "test_*.py"
```

## 9. Still open
- **Not yet tried with real data changes:**
  - A cancel that goes through ("Yes, cancel it") and a reschedule that goes through ("Yes, change it") in the chat. Both are covered by unit tests and use the same functions as the normal screens.
  - The task's two-patient test, and a slot inside the cut-off.
- **Optional AI fallback (task step 9):** not built, as agreed. The Edge Function has a hook for it, switched off.
- **Weak spots in the model:**
  - Some RESCHEDULE messages are read as BOOK (test recall 0.71).
  - FAQ and off-topic messages are sometimes mixed up.
  - Both are safe: an action still needs Confirm, low confidence shows chips, and symptom words are caught on the phone before the model.
- **Language:** the bot's own sentences are in English, with Malay in the greeting and the check-in note. FAQ answers are in both languages.
- **Rate limit:** the Edge Function's limit (20 messages a minute) is kept in memory per running copy, so it is best effort.
- **Landscape:** the header takes a lot of the screen. It still works, but the screen is tight.
- **Git housekeeping:** `supabase/.temp/` was created by the Supabase CLI. It is not committed and could be added to `.gitignore`.

## 10. Commits on this branch
```
Chatbot: final step, FAQ matching in Malay, offline header, cleanup and final report
a072e8d Chatbot step 7: reschedule and talk-to-staff in the chat
f32645c Chat: fit the 10-character check-in code inside the booked card
1582153 Chatbot step 6: book and cancel inside the chat
009a7dd Chatbot step 5: connect the chat to chat-intent and save messages
c0b5077 Chatbot step 4: chat screen with a pretend bot
2b69ae5 Chatbot: map appointment error sentences to chat codes and messages
1b6c922 Chatbot step 3: chat functions, FAQ entries, RLS, rollback and tests
b284ea9 Chatbot step 3: read-only preflight query for the chat, FAQ and appointment functions
94b1249 Chatbot step 2: chat-intent Edge Function with the own model and slot reader
dcdd123 Chatbot step 1 fix: made-up doctor names in the dataset, copy model.json to the Edge Function
b17e101 Chatbot step 1: intent dataset, training, evaluation and model export
89dc859 Chatbot: add the build plan (docs/SMARTCARE_CHATBOT_TASK.md)
```
