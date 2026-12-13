# SmartCare: doctor consultation form, one scroll and dropdown lists

> How to use this file: put it at `docs/SMARTCARE_CONSULTATION_SCROLL_TASK.md` in the Android project. Open Claude Code in the project and say: "Read docs/SMARTCARE_CONSULTATION_SCROLL_TASK.md fully, then make a short plan and wait for my OK before changing any file."
>
> Note: `DemoConsultationActivity` belongs to Hanani (Module 7/8). Tell her before starting so you do not both edit the same file. Pull `main` first (it includes PR #10).

## 0. Goal
The doctor's "Start consultation" screen (`DemoConsultationActivity`, mode `FORM`) is now a 4-step wizard (Diagnosis, Prescription, MC, Review) with Back and Next buttons. Change it so that:

1. The doctor only **scrolls down**. All parts are on one page, in this order: patient card, Consultation, Prescription, MC, Finish button. No steps, no Next, no Back, no stepper.
2. **Chief Complaint** and **Diagnosis** are **dropdown lists**. The last option is **Others**. Picking Others shows a text box so the doctor can type.

## 1. Scope
**In scope**
- `DemoConsultationActivity.kt` (the `showForm` part only), `activity_demo_consultation.xml`, `strings_demo_consultation.xml`.
- One new resource file for the dropdown lists, and one small dropdown component (or a dropdown mode in `SmartField`, whichever is simpler and keeps the same look).
- A small unit test.

**Out of scope (do not change)**
- Queue, History and Detail modes of the same activity.
- How records are stored. Keep `SharedPreferences` JSON with the same keys: `complaint`, `diagnosis`, `notes`, `medications`, `leaveDays`, `issuedDate`. History and Detail screens must keep working with old and new records.
- Supabase, SQL, Row Level Security, `LIVE_PRESCRIPTIONS`. This screen stays a local demo.
- Module 1 files, `StaffFeature.kt`, `AndroidManifest.xml`, `build.gradle.kts`. No new libraries.

## 2. Read first
1. `DemoConsultationActivity.kt` (`showForm`, `render`, `renderStepper`, `onSaveInstanceState`).
2. `activity_demo_consultation.xml` (the `demoWizard` block).
3. `ui/SmartField.kt` and `res/layout/view_smart_field.xml` (the look to match).
4. `item_medication_editor.xml`, `strings_demo_consultation.xml`.

Then reply with a short plan and wait for the OK.

## 3. New layout (top to bottom, one ScrollView)
1. Header and patient card (unchanged).
2. **Section "Consultation"**
   - Chief Complaint: dropdown (required).
   - If Others: text field "Describe the complaint" (required).
   - Diagnosis: dropdown (required).
   - If Others: text field "Describe the diagnosis" (required).
   - Consultation Notes (optional, text).
   - "View Past Medical Records" button (keep).
3. **Section "Prescription"** (always visible, no checkbox)
   - Medication rows with "Add medication" (keep the existing row layout).
   - Medication is optional. If the first row is completely empty, treat it as no medication. If any field in a row is filled, medicine, dose and frequency are required.
4. **Section "Medical certificate (MC)"** (always visible, no checkbox)
   - Days stepper (minus and plus) that can go down to **0**. 0 shows "No MC". 1 or more shows the leave dates as today.
   - Saved as `leaveDays = 0` when no MC, same as the old "not required".
5. **One button at the bottom: "Finish consultation".** It replaces Next, Back and the Review step.

Use a clear section heading for each part (bold, 16sp, `@color/ink`, `accessibilityHeading="true"`), with 16dp space between sections.

## 4. Remove
- `demoStepper`, `renderStepper()`, the `step` variable, the `groups` list, `render(target)`, `demoStepBack`, `demoStepNext`, the whole Review step (`demoReviewStep`, `demoEditDiagnosis`, `demoEditRx`, `demoEditMc`, review text views) and the custom `onBackPressedDispatcher` callback (system Back just closes the screen).
- The two checkboxes `demoMedicationRequired` and `demoMcRequired` and their show or hide logic.
- Unused strings and ids left behind. Keep strings that other modes still use.

## 5. Dropdown behaviour
- Use the Material exposed dropdown: `TextInputLayout` with style `Widget.Material3.TextInputLayout.OutlinedBox.ExposedDropdownMenu` and a `MaterialAutoCompleteTextView`, `inputType="none"`, so **no keyboard appears** for the lists. Match the SmartField look (label inside, 54dp high, 18dp corners, Navy accent because this is a staff screen).
- Build it as a small reusable `SmartDropdown` class in `ui/`, or add a dropdown mode to `SmartField`. Expose: `setOptions(list)`, `selected: String?`, `error`, and a change listener.
- Options come from string arrays in a new file `res/values/arrays_consultation.xml` (`consultation_complaints`, `consultation_diagnoses`). The last item of each is the string `Others`.
- Choosing **Others** shows the extra text field below it (`isVisible = true`, focus it). Choosing anything else hides it and clears it.
- **What is saved:** the chosen list item, or the typed text if Others was chosen. Trim it. This goes into the same `complaint` and `diagnosis` JSON keys, so the History list title (`record.diagnosis`) still shows a real name and never the word "Others".
- **Restoring** (saved record, or rotation): if the saved text matches a list item, select it. If not (old free-text record or typed value), select Others and fill the text box.
- Dropdown opens on tap anywhere in the field. Long lists scroll inside the dropdown.

### Starting lists (English, edit with the doctor if needed)
Chief Complaint: Fever, Cough, Sore throat, Runny or blocked nose, Headache, Dizziness, Abdominal pain, Nausea or vomiting, Diarrhoea, Chest pain, Shortness of breath, Back pain, Joint or muscle pain, Skin rash or itch, Eye redness or pain, Ear pain, Painful urination, Fatigue, Others

Diagnosis: Acute upper respiratory tract infection, Acute pharyngitis or tonsillitis, Influenza-like illness, Acute bronchitis, Allergic rhinitis, Asthma, Acute gastroenteritis, Gastritis or dyspepsia, Urinary tract infection, Tension-type headache, Migraine, Hypertension, Type 2 diabetes mellitus, Musculoskeletal pain, Dermatitis or eczema, Acute conjunctivitis, Otitis media, Viral fever, Others

## 6. Validation and Finish
- Required: Chief Complaint and Diagnosis (and their text boxes when Others is chosen), and medication fields as in section 3.
- On Finish: validate everything, show inline errors on **all** invalid fields, then scroll to the **first** invalid one. Use `required(...)`-style messages with `demo_required` ("This field is required."). Never show raw exception text.
- If valid: save the record as before, then show the same "finished" dialog and `finish()` on OK.
- Hide the keyboard when a dropdown opens or Finish is pressed.

## 7. Rotation and state
Update `onSaveInstanceState` and the restore code: remove `step`, `medication_required`, `mc_required`. Keep complaint and diagnosis (store the chosen option and the other-text separately), notes, `leave_days`, medication rows. Rotating the phone mid-form must not lose anything or crash.

## 8. Tests
- Add a pure function, for example `resolveOption(saved: String, options: List<String>): Pair<String, String>` (selected option, other text) and unit tests: saved value in the list selects it; unknown value selects Others with the text; blank gives nothing selected.
- `StaffFeatureTest` and the other existing tests must still pass.
- Manual check: open "Today's patients", start a consultation, scroll the whole page, pick a complaint and diagnosis, try Others for both, add medication, set MC days to 0 and to 3, Finish with empty required fields (errors and scroll to first), then Finish correctly and open the record in History. Rotate once.

## 9. Rules
- Branch from `main`: `feature/<your-name>-consultation-scroll`. One commit per finished step. **Do not push**, the user pushes and opens a Pull Request.
- Never put keys, passwords or logins in any file. Do not touch `local.properties`.
- Show only fictional demo data, as the screen does now.
