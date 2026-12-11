# SmartCare: redesign Reschedule + verify appointments before the chatbot

> How to use: tell Claude Code "Read docs/SMARTCARE_RESCHEDULE_TEST_TASK.md fully, then read the existing appointment code. Make a short plan and wait for my OK before changing any file."

## 0. Rules (same as before)

- New branch from latest `main` (`git pull origin main` first), e.g. `feature/kiwansz-reschedule`. Never push to main. Do not push at all; the user pushes and opens the PR.
- Kotlin, XML layouts, Material Components, package `com.example.smartcare`. No Compose, no new libraries (ask first).
- Anon key only, from `local.properties`. Never write keys, passwords or logins into any file.
- Do not change Module 1 files. Do not rewrite working booking or cancel logic. Reuse the existing appointment functions and the cancel/reschedule rules (cut-off hours, booking limit).
- Never show raw Supabase error text. One commit per finished step.
- Commit messages: no Co-Authored-By, Claude-Session or "Generated with" lines.

## 1. Redesign the Reschedule screen (patient)

Problem: choosing the new time is hard to use. Make it match the redesigned Book screen (Clinic Sky, Figtree).

Layout, top to bottom:

1. Header with back arrow and title "Reschedule".
2. Current appointment card (read only): date, time, doctor, reason. Label "Current". Muted style.
3. Cut-off notice if reschedule is still allowed: "You can change this until {date time}". If the cut-off has passed, show the notice and disable the whole picker with a clear message instead of an error after tapping.
4. Date strip: reuse the 14-day horizontal strip from Book. Days with no free slots are greyed and not selectable. Selected day uses the accent fill.
5. Time slots as chips in a grid, grouped Morning / Afternoon / Evening. Each chip shows the time, plus "{n} left" when 3 or fewer. Full slots are disabled and say "Full". The patient's current slot is marked "Current" and not selectable.
6. Empty state per day: "No free times on this day. Try another date."
7. Loading: skeleton or progress while slots load. Error: friendly message with Retry.
8. Sticky bottom bar: summary "Move to Wed 26 Nov, 2:30 PM" and a pill button "Confirm change". Disabled until a new slot is picked. Button shows loading state and blocks double taps.
9. After confirm: success state, then go back to My Appointments showing the new time. Keep the same check-in code behaviour as the existing reschedule logic.

Doctor: default to the same doctor. If the existing logic already allows a different doctor, keep it as a small "Change doctor" option. Do not add it if it does not exist today.

Quality: touch targets 48dp or more, selected state not by colour alone (also a check or border), content descriptions on chips, survives rotation without losing the selection, no crash on empty or slow network.

## 2. Test checklist (run on emulator, report pass/fail per line)

Patient:

- Book a slot. The Home card and My Appointments both show it.
- Booking limit: try to exceed the maximum active appointments. Friendly message, no booking made.
- Cancel before the cut-off: works, the slot becomes free again.
- Cancel after the cut-off: blocked with a clear message.
- Reschedule (new screen): the old slot is freed, the new slot is taken, history log has both events. Rescheduling into a full slot is rejected.
- Two patients racing for the last spot: only one wins.

Staff:

- Bulk slots: create for several days. Check the count, and that two doctors can hold the same start time (if `slot_start` is still unique on its own, report it).
- Remove slot: allowed for an empty slot. A slot with a booking is blocked or handled with a clear message.
- Walk-in booking: pick a patient, book. It appears in that patient's My Appointments and in the staff list.

Report real results. If something cannot be run, say so. Do not claim it works from reading code.

## 3. Verify `appointment_extras.sql` against the real tables

Give SQL to paste into the Supabase SQL editor (the user runs it, Claude does not). It should:

1. List the columns of `appointment`, `appointment_slot`, `appointment_event_log` (`information_schema.columns`).
2. List the functions created by `appointment_extras.sql` with their argument lists (`pg_proc`).
3. Check the unique constraints and indexes on `appointment_slot`.
4. Check RLS is on for `appointment`, `appointment_slot`, `appointment_event_log`, `doctor` (`pg_class.relrowsecurity`) and list their policies.

Then compare the walk-in function's column names with the real columns and report every mismatch. Fix mismatches in a new SQL file (and a rollback), never by editing tables by hand.

## 4. Order of work

1. Read the existing Book, My Appointments and Reschedule code and `appointment_extras.sql`. Reply with a plan. Wait for OK.
2. Section 3 SQL checks. The user pastes the results back.
3. Reschedule redesign (section 1). Commit.
4. Run the section 2 checklist. Report.
5. Final report: what changed, what passed, what is still open.

## 5. Done when

- Reschedule picks a new date and time easily, matches the Book screen, and handles full, empty, error and past-cut-off states.
- All checklist lines pass, or each failure is listed with its cause.
- No column-name mismatch left in the SQL.
- The app builds, `local.properties` is not committed, and nothing is pushed.
