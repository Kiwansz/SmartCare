# SmartCare: Reviews, Clinic Insights and Admin Analytics (version 2, with design decisions)

> How to use this file: put it at `docs/SMARTCARE_REPORTS_TASK.md` in the Android project (and a copy in `smartcare-admin/docs/`). It replaces the first version. Then tell Claude Code: "Read docs/SMARTCARE_REPORTS_TASK.md fully, then read the existing code and the docs it points to. Make a short plan and wait for my OK before changing any file."

**One job, one person.** Everything below (database, admin reports, Android screens and the doctor consultation form changes) is done in one go by the same developer. No work is handed to other members. Database changes only add columns and functions, so existing code keeps working; still mention them in the group chat after they are in.

## 0. Context
SmartCare is a patient appointment and follow-up Android app for one clinic (university project, 4 members). Kotlin, XML layouts with Material Components (not Compose), package `com.example.smartcare`, Supabase (Auth plus Postgres) shared backend. The admin web panel is a separate Next.js repo (`smartcare-admin`), already built by Kiwansz (login, dashboard, staff accounts, clinic settings).

The supervisor asked for three additions:
1. **Review / feedback**: patients rate and comment on their visit, and the ratings are visible as a summary.
2. **Clinic Insights (public reports)**: anyone who installs the app can view clinic facts and **aggregated** statistics.
3. **Report analysis in the admin web panel**: charts, trends, diagnosis analysis and simple written insights for the Admin.

Read before planning:
- `database/smartcare_db.sql` (tables `feedback`, `medical_history`, `appointment`, `appointment_slot`, `attendance_record`, `follow_up`, `chat_message`, `doctor`, `patient`, `clinic_setting`).
- `docs/SMARTCARE_UI_TASK.md` (theme and components), `docs/SMARTCARE_PHASE2_TASK.md` (security pattern), `docs/SMARTCARE_ADMIN_TASK.md` (admin rules), `docs/SMARTCARE_APPOINTMENT_TASK.md` (business rules, time zone), `docs/SMARTCARE_CONSULTATION_SCROLL_TASK.md` (the doctor's complaint and diagnosis dropdowns, section 5 here depends on it), `docs/SMARTCARE_CHATBOT_DESIGN.md` (chatbot numbers for the admin card).
- The mockups (design reference, sample data only): https://claude.ai/artifact/U1wC7z9iFxevKKsR1o8TqE . Four screens: Rate your visit, Reviews, Clinic insights (public), Admin /reports. Match layout and chart types. Do not copy the sample numbers.

## 1. What changed from version 1 (decisions already made)
1. **Comments are approved before they show.** `feedback.comment_status` (`PENDING`, `APPROVED`, `HIDDEN`, default `PENDING`) replaces the plain `is_hidden`. Only `APPROVED` comments appear anywhere public. All reviews, whatever the comment status, still count in the rating.
2. **Public statistics use presets only**: `MONTH`, `3_MONTHS`, `YEAR`. No free dates in public functions (free dates let someone subtract two ranges and find small groups). Admin functions may take `p_from` and `p_to`.
3. **Complaint and diagnosis come from fixed lists** chosen by the doctor, not guessed from text (see section 5). Keyword guessing is only a fallback for old rows.
4. **New admin card group: Diagnosis analysis** (illnesses by month, share, age groups affected). Admin only. Not in the public screen.
5. **Chart types:** donut (pie) charts for shares (age groups, gender, appointment status, new vs returning, diagnosis share, follow-up status, chatbot intents and source). Bars for ranked lists and star ratings. Lines or columns for trends over time. A heatmap for weekday by hour. Tables only for doctors and the monthly diagnosis numbers.
6. Opening hours are left out (no column exists in `clinic_setting`).
7. Rule-based insights only. No model prediction.

## 2. Hard rules
- **Privacy first.** Public and patient-facing reports show **aggregates only**. Never names, IC numbers, phone numbers, appointment ids, doctor-patient pairs, or free-text notes. Hide any group smaller than **5** (show "fewer than 5" or "<5").
  - Extra guard: when exactly one group in a breakdown is hidden, also hide the next smallest, so the hidden value cannot be worked out from the total. Show a breakdown only when its total is at least 20; otherwise show "Not enough data yet".
  - Percentages only for age and gender (no counts).
  - The text typed under "Others" (complaint or diagnosis) is never shown anywhere. All "Others" count as one group.
- Anon key only in the Android app. `service_role` key only in the admin panel server (`.env.local`, `import "server-only"`). Never put keys, passwords or logins in any committed file or in the chat.
- Row Level Security on every table touched. Writes go through `security definer` functions. Use `current_user_id()` and `current_role_name()`. Set `search_path = public`, revoke execute from `public`, grant only what is needed.
- **Public stats are the one exception to "authenticated only":** grant execute on the public functions (`get_public_clinic_stats`, `get_feedback_summary`) to `anon` and `authenticated`, and return aggregates only. No public policy on any base table.
- Never show raw Supabase error text. Map error codes to friendly messages.
- **Time zone.** Appointment slot times are stored as clinic local time (Asia/Kuala_Lumpur). Columns with `default now()` (`booked_at`, `submitted_at`, `recorded_at`, `created_at`, `sent_at`) are most likely UTC. Check the real values first, then convert them: `(col at time zone 'UTC') at time zone 'Asia/Kuala_Lumpur'`. For "now" use `(now() at time zone 'Asia/Kuala_Lumpur')`, never plain `now()`. Month boundaries, lead time and busiest hours depend on this.
- No new libraries without asking (admin charts: ask first. Donuts and bars can be plain SVG, so a library may not be needed at all). Android charts: a small custom view, or ask first.
- Git: work on a branch, never push to main, one commit per finished step, do not push (the user pushes and opens the Pull Request). **Commit messages and PR descriptions must not contain Co-Authored-By, Claude-Session or "Generated with Claude Code" lines.**
- Do not edit Module 1 files except the single entries named below. Do not rewrite working code.

## 3. Part A: Review / feedback (Android)
Table `feedback` exists: `appointment_id` (unique), `patient_id`, `rating` 1 to 5, `comment` (max 500), `submitted_at`. Module 9 owns the basic submit flow. This task adds RLS, moderation and the summary. Read the existing submit flow first and extend it, so nothing is built twice.
- Patient submits **one** review per `COMPLETED` appointment of their own through `submit_feedback(p_appointment_id, p_rating, p_comment)` (security definer, checks ownership and status, raises `NOT_ALLOWED`, `NOT_COMPLETED`, `ALREADY_REVIEWED`). New rows start with `comment_status = 'PENDING'` (rows without a comment can stay `PENDING`, they are never shown).
- Patient reads only their own rows. Staff and admin read all. No direct writes.
- `set_feedback_comment_status(p_feedback_id, p_status)` for STAFF and ADMIN (`APPROVED`, `HIDDEN`, `PENDING`).
- **Public** `get_feedback_summary()` returns: average rating, review count, count per star (1 to 5, a star count under 5 shown as "<5"), and the latest 10 **approved** comments without any name or id, only comments of 3 or more words, newest first, month and year only for the date. Below 5 reviews: only "not enough reviews yet".
- Screens (Clinic Sky): "Rate your visit" (5 stars, optional comment up to 500 characters with counter, note that names and phone numbers must not be written and that comments appear after clinic staff check them, Submit), "Reviews" (average, star bars, comment list).
- Staff-side comment checking (approve or hide) is done in the admin panel (Part C), and may also be offered to staff if time allows.

## 4. Part B: Clinic Insights (Android, public)
Opens **even before login**. Entry: one small "Clinic insights" link on the role picker (a single entry, tell the user the exact line you changed) and a tile on the patient home (replace only that tile entry).
Everything comes from `get_public_clinic_stats(p_period text)`, aggregates only. Content, in this order:
1. Clinic facts: name, address, phone (from `clinic_setting`), number of active doctors by type (GENERAL, SPECIALIST).
2. Visits this month versus last month (completed appointments).
3. **Common reasons for visit** by complaint category (ranked bars). Source: `medical_history.complaint_category`.
4. **Age groups** (0 to 12, 13 to 17, 18 to 39, 40 to 59, 60 and above) as a **donut**, percentages only.
5. **Gender** as a **donut**, percentages only.
6. Average rating and review count.
7. Busiest days of the week and busiest hours (bars).
8. Footer line: "Statistics are anonymous and grouped. Groups under 5 are hidden."
UI: Clinic Sky cards, preset filter chips (This month, 3 months, This year), loading, empty ("Not enough data yet") and error states. **Diagnosis (illness) data is not shown publicly** unless the supervisor agrees (section 12, question 6).

## 5. Complaint and diagnosis categories (shared-schema change, additive only)
The doctor's consultation screen (`SMARTCARE_CONSULTATION_SCROLL_TASK.md`) offers two dropdown lists ending in "Others". Reports group by a **category code**, saved together with the text.

**New columns on `medical_history`:**
- `complaint_category varchar(30)`
- `diagnosis_category varchar(40)`
`chief_complaint` and `diagnosis` keep the real text (the History list still shows the real name). The category columns hold the code below. If the doctor chose "Others", the category is `OTHER` and the typed text is kept only in the text column.

**Complaint list to `complaint_category`:**
| Dropdown item | Code |
|---|---|
| Fever | FEVER |
| Cough, Sore throat, Runny or blocked nose | COUGH_FLU |
| Headache, Dizziness | HEADACHE |
| Abdominal pain, Nausea or vomiting, Diarrhoea | STOMACH |
| Chest pain, Shortness of breath | CHEST_BREATHING |
| Back pain, Joint or muscle pain | MUSCLE_JOINT |
| Skin rash or itch | SKIN |
| Eye redness or pain, Ear pain | EYE_EAR |
| Painful urination | URINARY |
| Fatigue, Others | OTHER |
`INJURY` and `CHECKUP` exist as codes but the starting list has no item for them. Add "Injury" and "Health check-up" to the dropdown (before Others) in Part D, or drop the two codes.

**Diagnosis list to `diagnosis_category`:** URTI (Acute upper respiratory tract infection), PHARYNGITIS_TONSILLITIS, ILI (Influenza-like illness), BRONCHITIS, ALLERGIC_RHINITIS, ASTHMA, GASTROENTERITIS, GASTRITIS_DYSPEPSIA, UTI, TENSION_HEADACHE, MIGRAINE, HYPERTENSION, T2DM (Type 2 diabetes mellitus), MUSCULOSKELETAL, DERMATITIS, CONJUNCTIVITIS, OTITIS_MEDIA, VIRAL_FEVER, OTHER.
- Chronic conditions (HYPERTENSION, T2DM) are admin only and are always hidden in any public output.
- In the admin mockup the sample card uses illness names that are not in this list (dengue, HFMD, COVID-19). Use the names from the list above in the real build.

**Fallback for old rows** (no category yet): in SQL map by keywords (`ilike '%demam%'`, `'%fever%'`, `'%batuk%'`, `'%cough%'` and so on), count them as approximate, and label that on the screen. Do not run it on rows that already have a category.

**Who saves the category?** This job does it too (Part D, section 5.2), so the real data reaches `medical_history`.

## 5.1 MC duration (medical certificate)
Some illnesses need a long MC (influenza can need more than 7 days), so a plus and minus stepper is not enough. Change in the same consultation screen (`DemoConsultationActivity`, section "Medical certificate (MC)" of the consultation task), as part of Part D:
- Replace the days stepper with a **dropdown** (same `SmartDropdown` style as complaint and diagnosis): `No MC`, `1 day`, `2 days`, `3 days`, `4 days`, `5 days`, `6 days`, `7 days`, `Other`.
- Picking **Other** shows a number field "Number of days" (required, whole number from 8 to 30). Picking anything else hides and clears it. Above 30 days: show a message to contact the clinic manager, do not save.
- Saved as `leaveDays` (an integer, 0 for No MC) exactly as before, so History and Detail keep working. The leave dates are shown from today for that many days.
- **Restoring** a saved record or after rotation: 0 to 7 selects the matching item, above 7 selects Other and fills the number.
- Add a small pure function and unit tests (for example `resolveMcOption(days: Int): Pair<String, Int?>`): 0 gives No MC, 5 gives "5 days", 12 gives Other with 12.
- In the database the MC already exists in `medical_certificate` (`start_date`, `end_date`). Days = `end_date - start_date + 1`. No new column is needed for reports.
- The admin report uses it in the MC card (section 6, row 9a): share of consultations with an MC, average days, a **donut** of lengths (No MC, 1 to 2, 3 to 5, 6 to 7, more than 7), and average MC days per diagnosis (groups under 5 hidden). One insight rule, for example "Influenza MCs average 5.1 days and 4 were longer than 7 days".

## 5.2 Part D: doctor consultation form (same job)
Do `docs/SMARTCARE_CONSULTATION_SCROLL_TASK.md` as part of this job (it is not a separate task):
- One scrolling page, no wizard. Chief Complaint and Diagnosis are dropdowns ending in "Others" (lists in that file, mapped to codes in section 5).
- MC is a dropdown with "Other" for more than 7 days (section 5.1).
- **Save to the database:** add `save_consultation(p_appointment_id, p_complaint, p_complaint_category, p_diagnosis, p_diagnosis_category, p_notes, p_mc_days)` (security definer, doctor only, checks the appointment belongs to that doctor and is not already recorded). It writes `medical_history` (text and both category columns) and, when `p_mc_days > 0`, `medical_certificate` (`start_date` today in Malaysia time, `end_date` = start + days - 1). Prescription saving stays as it is now.
- Read the consultation code first. If the screen has no real `appointment_id` yet (it is a local demo with fake patients), keep the local save so the screen still works, call `save_consultation` only when a real appointment is open, and report this clearly in the final report. The demo seed fills the gap for the charts.
- Tell the user which files in `DemoConsultationActivity` and layouts were changed.

## 6. Part C: Admin web analytics (smartcare-admin)
New page `/reports`, navy admin look (see the mockup). Every server action and page re-checks `role = 'ADMIN'` and `account_status = 'ACTIVE'`. Queries run on the server with the service client and return aggregates (per-doctor numbers allowed, never patient names). One SQL function per card group, admin only, parameters `p_from`, `p_to` (check `current_role_name() = 'ADMIN'` inside). Date range: 7 days, 30 days, 90 days, year, custom. Cache nothing sensitive in the browser. Friendly empty states.

| # | Card group | Content and chart type |
|---|---|---|
| 1 | Insights panel (top) | 3 to 6 plain sentences made by rules, each with the numbers behind it. A rule fires only when its threshold is met. Examples: "No-show rate rose from 6% to 11%", "Thursday 10:00 is the busiest slot", "Influenza diagnoses rose from 14 to 27" |
| 2 | Appointments | Total, completed, cancelled, rescheduled, no-show, upcoming. Weekly trend as columns. Status split as a **donut** |
| 3 | Rates | No-show rate, cancellation rate, cancellations inside the cut-off window, average lead time between booking and visit |
| 4 | Demand | Weekday by hour **heatmap**, slot utilisation (booked divided by open) |
| 5 | Doctors | Table: appointments and average rating per doctor. Rating hidden ("Not enough reviews") under 5 reviews |
| 6 | Patients | New sign-ups by week (columns), new versus returning (**donut**) |
| 7 | Age and gender | Age groups (**donut**) and gender (**donut**), percentages only |
| 8 | Health trends | Complaint categories by month (table or bars), labelled as aggregate data |
| 9 | **Diagnosis analysis** | Monthly table of diagnoses with change from last month and most affected age group. **Line chart** of the top 3 illnesses by month. **Donut** of this month's share by illness. **Stacked bar** of age groups for the top illnesses. A short "What changed" list made by rules. Groups under 5 hidden |
| 9a | Medical certificates (MC) | Share of consultations with MC, average days, MC length **donut**, average MC days per diagnosis (table), count of MCs longer than 7 days. Groups under 5 hidden |
| 10 | Feedback | Average rating over time (columns), star distribution (bars), comments waiting for a check with **Approve** and **Hide** buttons |
| 11 | Follow-up | Created, completed, unsuccessful, completion rate, status split (**donut**) |
| 12 | Chatbot | Messages per day, intents (**donut**), answered by own model versus AI API (**donut**), failed actions. Needs `chat_message.intent_source` (see section 7) |
| 13 | Export | Download the current report as CSV (PDF only if time allows) |

## 7. Database work (give SQL to the user to run, never run SQL yourself)
Create `supabase/reports_module.sql` and `supabase/reports_rollback.sql`, idempotent (`create or replace`, `drop policy if exists`, `add column if not exists`). Run in stages: columns and functions first (RLS off), test, then RLS last.
- **Shared-schema changes (tell the group first):**
  - `feedback.comment_status varchar(10) not null default 'PENDING' check (comment_status in ('PENDING','APPROVED','HIDDEN'))`
  - `medical_history.complaint_category varchar(30)`, `medical_history.diagnosis_category varchar(40)`
  - `chat_message.intent_source varchar(15)` (`OWN_MODEL`, `AI_API`, `RULE_FALLBACK`). The chatbot logging function must fill it. Without it the chatbot card cannot show the AI fallback share.
- **RLS:** `feedback` (patient own, clinic roles all, no direct writes). `medical_history` is not covered by the supervisor text but the "done when" needs it: patient reads own rows, doctor, staff and admin read, no direct writes. Check first whether `feedback` and `medical_history` currently have RLS (at the 14 Nov handover they had none, which would let the anon key read them).
- **Functions:** `submit_feedback`, `set_feedback_comment_status`, `get_feedback_summary` (public), `get_public_clinic_stats(p_period)` (public), and admin-only report functions for each card group in section 6.
- A test query for each function the user can paste in the SQL Editor, plus one anon-key request that proves a patient name, IC number or comment text of a non-approved review can never come back from a public function. Also an anon request to `patient`, `medical_history`, `appointment` and `feedback` that must return nothing.
- Demo seed in a separate file `supabase/reports_demo_seed.sql` (section 9).

## 8. Things to check before building (all handled in this job)
- Do `feedback` and `medical_history` already have RLS or a submit screen from another branch? Read the code and `main` first and build on what exists.
- Does anything set `COMPLETED` on appointments (`set_appointment_status`)? Without it nobody can review a visit.
- Does the chat logging function exist? If yes, make it fill `intent_source`; if not, add the column and leave the chatbot card empty until it exists.
- Pull `main` first (it includes the consultation screen changes) and work on one branch for the Android side and one for `smartcare-admin`.

## 9. Demo seed data
`supabase/reports_demo_seed.sql`: about 150 fake appointments over 3 months, 60 reviews, varied complaint and diagnosis categories (use the lists in section 5), a mix of approved, pending and hidden comments, some groups deliberately under 5 so hiding can be demonstrated. Fake data only, clearly marked (for example fake names starting with "DEMO", fake IC numbers that are not real), plus a script to remove all of it.

## 10. Order of work
1. Read this file, the docs in section 0 and the current code. Reply with a short plan and wait for the user's OK. List any clash from section 8.
2. SQL: schema changes, functions (including `save_consultation`), then RLS last. Commit. The user runs it in two stages and tests.
3. Demo seed. The user runs it.
4. Admin `/reports`: appointment and rate cards first, then demand, doctors, patients, diagnosis analysis, feedback, follow-up, chatbot. Commit per card group.
5. Android: feedback screens (Part A). Commit.
6. Android: Clinic Insights (Part B). Commit.
6a. Android: consultation form (Part D, section 5.2): one scroll, dropdowns, MC dropdown, save. Commit.
7. Insights rules, CSV export, empty and error states.
8. Unit tests: small-group hiding (under 5, including the second-smallest rule), age group buckets, rate calculations, insight rules, complaint and diagnosis mapping, MC length buckets (0, 7, 8 and 30 days), error mapping.
9. Final report: what works, what the user tested, the exact SQL run, the lines changed in the role picker and patient home, anything open.

## 11. Done when
- A patient can rate a completed visit once. The summary shows average, star counts and only approved anonymous comments.
- Without logging in, Clinic Insights opens and shows only aggregates. A direct anon request to `patient`, `medical_history`, `appointment` or `feedback` returns nothing.
- Groups under 5 never show a number. "Others" text never appears in any report.
- The admin `/reports` page shows all card groups with the date filter, the insights panel, the diagnosis analysis and CSV export, and refuses non-admin users on the server.
- Times are correct in Malaysia time.
- The apps build, tests pass, no key or password is in any committed file, nothing was pushed.

## 12. Questions for the supervisor (with suggested answers)
1. Which statistics may be public? Suggested: clinic facts, grouped complaint categories, age and gender percentages, rating summary. Per-doctor numbers and diagnosis data for the Admin only.
2. Is a minimum group size of 5 acceptable, and should rare conditions be hidden? Suggested: yes, rare ones fall into "Others".
3. Complaint and diagnosis category: chosen by the doctor from the fixed lists? Suggested: yes (already in the consultation task).
4. Should comments be checked before they show? Suggested: yes, staff or admin approve.
5. Is a rule-based insights panel enough, or is a model-based forecast expected? Suggested: rules only.
6. May illness (diagnosis) statistics be public? Suggested: admin only, because illness data is more sensitive.
