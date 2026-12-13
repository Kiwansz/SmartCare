# SmartCare Reports: final report

Branch `feature/kiwansz-reports` in both repositories (`SmartCare` Android app and `smartcare-admin` web panel). Nothing has been pushed. Every commit is listed below.

## 1. What works

### Part A: reviews and feedback (Android)
- A patient can rate a COMPLETED visit once. "Rate your visit" appears on completed visits in My Appointments.
- The comment box has a 500-character counter and a note saying comments are anonymous and checked before they are shown.
- The public **Reviews** screen shows the average, star counts (counts under 5 show as "<5") and only APPROVED comments, with the month and year only. It shows no names, doctors or dates.

### Part B: Clinic Insights (Android, no login needed)
- It opens from the role picker ("Clinic insights" under Continue) and from a new tile on the patient home screen.
- It has three periods: This month, 3 months and This year.
- The screen shows:
  - clinic facts and doctors by type
  - completed visits this month and last month
  - common reasons for visit
  - age and gender as percentages only
  - the rating, with a link to Reviews
  - busiest days and hours
- Groups under 5 are hidden. When exactly one group is hidden, the next smallest is hidden too. A chart shows only when its total is at least 20; otherwise it says "Not enough data for this period yet."
- Diagnosis data is not shown on this screen.

### Part C: admin `/reports` page (web)
- It has a date filter with presets, a maximum of 2 years, in Malaysia time.
- Cards:
  - appointments and rates (completion, cancellation, no-show)
  - demand heatmap
  - doctors table
  - patients, age and gender
  - health trends
  - diagnosis analysis with "what changed"
  - medical certificates
  - feedback, with comment approve and hide
  - follow-ups and chatbot
- A rule-based insights panel shows up to 6 insights.
- CSV export: comment text is never included, small groups show as "<5", and cells are protected against spreadsheet formulas.
- The server refuses non-admins: logged out, `/reports` and `/reports/export` redirect to the login page. The report functions also check the ADMIN role inside the database.

### Part D: consultation form (Android, doctor)
- One scrolling page with dropdowns for complaint, diagnosis and MC days.
- **Real doctor queue:** the doctor dashboard (Today's Overview, Patient Queue, Upcoming Appointments, the "Today's patients" tile and View All) now lists the doctor's real appointments through `get_doctor_schedule` (`supabase/doctor_queue.sql`). Start Consultation is enabled once the patient has checked in. Finish saves through `save_consultation`, then marks the visit completed through `complete_visit`.
- **Prescriptions live:** `LIVE_PRESCRIPTIONS` is now true and the prescription migration (`prescription_phase2_migration.sql`, written by the prescription module owner) has been run. After a real consultation, the finish dialog offers **Write prescription**, which opens the Prescriptions screen at that visit. The consultation form's own medicine rows stay hidden for real visits.
- **Real visit history:** `get_visit_records` (`supabase/visit_records.sql`). The doctor's Patient History tile lists the patients they recorded, then each patient's visits. The patient's My records opens each completed visit (complaint, diagnosis, notes, MC, medicines, with View MC), and Consultation history shows all of them. The 10 test patients got 33 seeded prescriptions, which `patient_history_remove.sql` also removes.
- **Slots only for ready doctors:** Manage slots marks doctors who have not logged in and set their own password as not available. A trigger on `appointment_slot` (`supabase/doctor_slot_rule.sql`) refuses such slots from the app.

## 2. Checks and tests

| Check | Result |
|---|---|
| Android unit tests (`testDebugUnitTest`), including PublicReportsTest and ConsultationFormTest | Pass |
| Android build (`assembleDebug`) | Pass |
| Admin type check, lint on report files | Pass |
| Admin unit tests (`npm test`): small-group hiding with the second-smallest rule, age buckets, rates, insight rules, diagnosis mapping, MC length buckets (0, 7, 8 and 30 days), CSV safety, error mapping | 13 of 13 pass |
| Admin production build (`next build`) | Pass |
| Direct anon requests to `patient` and `appointment` | Empty list |
| Direct anon requests to `medical_history`, `feedback` and `chat_message` | Refused (permission denied) |
| Anon call to an admin report function | Refused |
| Public functions `get_public_clinic_stats` and `get_feedback_summary` | Aggregates only; hidden groups return no number |
| Committed files scanned for keys and passwords | None found (`.env.example` has empty placeholders only) |

**Tested on the emulator by Claude:**
- Clinic Insights in all three periods. This month shows the empty states; 3 months shows every chart with "<5" groups.
- Reviews, with average 3.9 from 60 reviews and approved comments only.

**Tested by Kiwansz:**
- Ran all the SQL in section 3. Stage A, the tests file and stage B reported success, and the demo seed loaded.
- Logged in to the admin `/reports` page and confirmed it looked fine.
- Finished a consultation from a real doctor login with **Finish consultation**: it works. That test used a fictional queue patient, so it saved on the phone only. The queue now uses real appointments.

- Tested the real doctor queue end to end: as patient 10, booked a slot today and checked in. As the doctor (hanani), started the consultation from the queue and finished it. The dashboard then showed Total 1, Waiting 0, Completed 1.

**Two crashes found during that test, now fixed:**
- Opening the consultation form crashed: the dropdown boxes needed outline mode for their arrow icon (`view_smart_dropdown.xml`).
- Picking an MC length crashed: clearing the "Number of days" box re-ran its own listener in a loop (`DemoConsultationActivity.kt`).

After the fixes, Claude checked on the emulator that the form opens and that 7 days, Other (10 days) and switching back to 3 days all work, showing the right MC dates.

## 3. SQL that was run (in the Supabase SQL Editor, by Kiwansz)

In this order:
1. `supabase/reports_preflight.sql` and `supabase/reports_preflight_2.sql`: read-only checks of the current schema.
2. `supabase/reports_module.sql` (stage A):
   - adds the report columns
   - adds feedback moderation (`comment_status`, `set_feedback_comment_status`)
   - replaces `submit_feedback`
   - adds `save_consultation`
   - adds the public functions and the admin `rpt_*` functions
3. `supabase/reports_tests.sql`: self-checks; all passed.
4. `supabase/reports_module_rls.sql` (stage B): RLS and grants for `feedback`, `medical_history`, `chat_session`, `chat_message` and `clinic_setting`.
5. `supabase/reports_demo_seed.sql`: fake data clearly marked DEMO:
   - 3 doctors, 48 patients and 155 appointments
   - matching feedback, history, MCs, follow-ups and chat
   - every row recorded in `reports_demo_rows`

6. `supabase/patient_history_seed.sql`: visit history for the 10 test patient accounts (47 appointments, 33 consultations).
7. `supabase/doctor_queue.sql`: the read-only `get_doctor_schedule` function for the doctor queue.
8. `supabase/prescription_phase2_migration.sql` (prescription module owner's file): structured prescriptions, RLS on the prescription tables.
9. `supabase/visit_records.sql`: `get_visit_records`, plus 33 test prescriptions.
10. `supabase/doctor_slot_rule.sql`: `list_slot_doctors` and the ready-doctor check on new slots.

**Not run yet:**
- `supabase/reports_demo_remove.sql`: removes all demo rows. Run it before real use or the final demo with real data.
- `supabase/reports_rollback.sql`: undoes stage A and stage B. Only needed if something must be reverted.

## 4. Lines changed in files owned by other members

Line numbers are in the current file on this branch.

**Role picker and patient home (Part B):**

| File | Lines | Change |
|---|---|---|
| `RoleActivity.kt` | 43–46 (4 added) | Click handler that opens Clinic Insights |
| `res/layout/activity_role.xml` | 156–165 (10 added) | "Clinic insights" text button under Continue |
| `HomeActivity.kt` | 54–56 (3 added) | Setup call for the new Clinic Insights tile |
| `res/layout/activity_home.xml` | 308–314 (7 added) | One full-width tile under the existing 2×2 grid |

The task said to replace one home tile, but all four existing tiles open working screens. A fifth tile was added instead, so nothing was removed.

**Other existing files:**

| File | Lines | Change |
|---|---|---|
| `FeedbackActivity.kt` | 49–51, 70 | Link to Reviews; the privacy note is hidden once a rating exists |
| `res/layout/activity_feedback.xml` | 69–71, 73–80, 83–85, 88–89, 122–130 | Comment box fixed inside its field, 500 counter, privacy note, "See reviews" button |
| `MyAppointmentsActivity.kt` | 155–164 (10 added) | "Rate your visit" button on completed visits |
| `data/FeedbackRepository.kt` | 14–16, 32–36, 40 | 500-character limit and `getSummary()` |
| `AndroidManifest.xml` | 138–143 | ReviewsActivity and ClinicInsightsActivity (not exported) |
| `DemoConsultationActivity.kt`, `activity_demo_consultation.xml`, `strings_demo_consultation.xml` | several blocks | Part D one-page form with dropdowns |
| `StaffHomeActivity.kt` (#10) | `showDoctorOverview` replaced, `renderDoctorOverview` added, `doctorName` field, Today's patients routing in `openFeature` | Real doctor queue |
| `DemoConsultationActivity.kt`, `activity_demo_consultation.xml` | real-visit mode, `showRealQueue`, `bindQueueCard`, 3 view ids | Real doctor queue and saving |
| `strings_demo_consultation.xml` | `demo_dashboard_sample` text, new `queue_*` strings | Real doctor queue |
| `VisitRecordsActivity.kt`, `data/VisitRecordsRepository.kt`, `strings_visit_records.xml` (new) | real visit history | Patient History and My records |
| `AndroidManifest.xml` | one activity entry | Visit history screen |
| `MedicalRecordsActivity.kt` | 2 lines: visit tile and Consultation history open the real history | My records |
| `DoctorPrescriptionsActivity.kt` | open at a given visit, `doctorPrescriptionIntent` | Write prescription after a consultation |
| `ManageSlotsActivity.kt`, `data/SlotDoctorsRepository.kt` (new), `string_appointments.xml` | doctor picker uses ready flags | Slots only for ready doctors |
| `build.gradle.kts` | `LIVE_PRESCRIPTIONS` true | Prescriptions live |
| `res/values/attrs.xml` | 25–30 | Attributes for the dropdown view |
| Admin `components/nav-links.tsx` | 1 line | Reports link |
| Admin `tsconfig.json` | 1 line | `allowImportingTsExtensions` so tests run directly |
| Admin `package.json` | 1 line | `npm test` script |

## 5. Commits

**SmartCare (Android and SQL):**
- 4fb7ed1 docs and preflight query
- f7c446d consultation form
- 30df8aa SQL stage A
- 7a3ad49 SQL stage B
- 7b91e8e demo seed and removal script
- 27221c2 Reviews (Part A)
- 9dcbd0c Clinic Insights (Part B)
- 65170b4 fix: consultation form crashed on open
- d3416e1 fix: crash when picking an MC length
- f8d906c real doctor queue

**smartcare-admin:**
- 1adda5b date range, charts, appointments and rates
- fc12457 demand and doctors
- 9568935 patients, age and gender, health trends
- 2d12428 diagnosis and MC
- d48cec9 feedback moderation
- 34298d5 follow-up and chatbot
- 0054273 insights, CSV and tests

## 6. Open items for the group

1. **Security, outside this task:** `prescription`, `prescription_item`, `medical_document` and `faq` have RLS off, so the anon key can read them. These tables were not part of this task and were left unchanged, but they need RLS.
2. **Chatbot:** the chatbot must fill `chat_message.intent_source`, or the chatbot card has little to show.
3. **`submit_feedback` was replaced**, and the shared-schema report columns were added. Anyone with their own copy of these should use the new version.
4. **Admin reports use the admin's own login session**, not the service key. The task text says the service key, but the database connects through PostgREST as authenticator with that key, so the `ADMIN` role check inside the functions could not work. The session client keeps that check working. The service key is still only on the server.
5. **Not yet seen on screen:** the role picker link and the patient home tile. The emulator was logged in as a doctor, and that account was not logged out. To check: log out and look under Continue on the role picker, or log in as a patient and scroll the home screen.
6. **Demo data:** run `reports_demo_remove.sql` when the demo data is no longer wanted.
7. **Existing lint errors**, not from this task, in `DoctorPrescriptionsActivity.kt` and `PrescriptionRegimenEditor.kt`. They were left alone.
8. **Local `main` is behind:** it does not include #9 and #10. Open the pull request against the remote `main`.
9. **Prescriptions:** live. Patients see medicines only after the doctor issues the prescription on the Prescriptions screen.

## 7. Done-when checklist

- [x] A patient can rate a completed visit once; the summary shows average, stars and approved anonymous comments.
- [x] Clinic Insights opens without login and shows aggregates only. Direct anon reads of `patient`, `medical_history`, `appointment` and `feedback` return nothing.
- [x] Groups under 5 never show a number; "Others" text never appears in any report.
- [x] Admin `/reports` has all card groups, the date filter, the insights panel, the diagnosis analysis and CSV export, and refuses non-admins on the server.
- [x] Times use Malaysia time (Asia/Kuala_Lumpur).
- [x] The apps build, the tests pass, no key or password is in a committed file, and nothing was pushed.
