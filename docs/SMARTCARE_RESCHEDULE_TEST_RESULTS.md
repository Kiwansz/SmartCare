# Reschedule task: test results so far

Run on the Android emulator, signed in as test patient 9 (Wong Kar Hoe), on 12 Dec 2026.
Database checks were run by the project owner in the Supabase SQL Editor.

## Patient

| Checklist line | Result | Evidence |
|---|---|---|
| Book a time | PASS | Booked hanani, Fri 18 Dec 4:20 PM, reason "Check-up". "You're booked!" with a check-in code; shows as #219 in My Appointments. |
| Booking limit | PASS (app only) | Limit is 1. With one active booking the Book screen shows "You have 1 of 1 active appointment" and the button reads "Limit reached", disabled. The database-side limit was not triggered from the app. |
| Cancel before the cut-off | PASS | Cancelled #218 (Fri 18 Dec 4:20 PM). Moved to History; the time reappeared on Book with "1 spot left". |
| Cancel after the cut-off | NOT RUN | Needs a booking that starts within 24 hours; no such slot existed. Skipped for now. |
| Reschedule: move works | PASS | #217 (Sat 19 Dec 7:10 PM, DEMO Doctor A) moved to Fri 18 Dec 4:20 PM with hanani. New code shown, back to My Appointments, reason kept. |
| Reschedule: old slot freed, new slot taken | PASS | `supabase/reschedule_check.sql`: old slot 213 OPEN 0 of 1; new slot 266 FULL 1 of 1. |
| Reschedule: two log events | PASS | Two RESCHEDULED events for this move (on #217 and #218). |
| Reschedule: full slot rejected | PARTLY | Full times are shown as "Full" and cannot be tapped. A database-side rejection (two patients at once) was not run. |
| Reschedule after the cut-off | NOT RUN | Same reason as cancel after the cut-off. |
| Two patients racing for the last spot | NOT RUN | Needs two devices signed in at once. |

## Reschedule screen (UI)

| Check | Result |
|---|---|
| Current booking card, change deadline notice | PASS |
| All free times for 14 days, grouped by day and doctor; doctor filter | PASS |
| "Full", "Current", "n left" labels; picked time shows a tick | PASS |
| Bottom bar "Move to …", Confirm disabled until a pick, "Moving…" while saving | PASS |
| Choice kept after rotating the phone | PASS |
| Load error with Retry | NOT RUN (needs the network cut) |

Design change agreed with the owner: one list of all free times instead of the 14-day date strip and
Morning / Afternoon / Evening groups.

## Staff

| Checklist line | Result |
|---|---|
| Bulk slots, two doctors at the same start time | NOT RUN (database now allows it: `appointment_slot_doctor_start_key`) |
| Remove a slot (empty vs booked) | NOT RUN |
| Walk-in booking | NOT RUN (function fixed in `supabase/appointment_fix.sql`) |

## Note

The emulator clock is set to GMT, so its Book date strip starts one day early. The deadline on the
Reschedule screen uses the server's Malaysia time and is not affected.
