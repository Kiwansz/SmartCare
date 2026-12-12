// deno test supabase/functions/chat-intent
import { strictEqual } from "node:assert";
import functionModel from "./model.json" with { type: "json" };
import { clinicToday, type Doctor, parseSlots } from "./slots.ts";

const slang = (functionModel as { slang: Record<string, string> }).slang;
// Saturday 12 December 2026 (clinic date).
const TODAY = "2026-12-12";
// Made-up doctors for the tests.
const DOCTORS: Doctor[] = [
  { doctor_id: 1, full_name: "Aminah Rahman" },
  { doctor_id: 2, full_name: "Farid Hassan" },
  { doctor_id: 3, full_name: "Tan Mei Ling" },
  { doctor_id: 4, full_name: "DEMO Doctor A" },
  { doctor_id: 5, full_name: "Aminuddin Yusof" },
];
const COMMON = new Set(["nak", "saya", "book", "appointment", "esok", "doctor"]);

const slots = (text: string) => parseSlots(text, TODAY, DOCTORS, slang, (w) => COMMON.has(w));
const date = (text: string) => slots(text).date;
const time = (text: string) => slots(text).time;

Deno.test("clinic date uses Malaysia time, not UTC", () => {
  strictEqual(clinicToday(new Date("2026-12-12T15:59:00Z")), "2026-12-12"); // 23:59 in KL
  strictEqual(clinicToday(new Date("2026-12-12T16:00:00Z")), "2026-12-13"); // 00:00 in KL
});

Deno.test("relative days: hari ini, esok, lusa", () => {
  strictEqual(date("nak book hari ini"), "2026-12-12");
  strictEqual(date("harini ada slot?"), "2026-12-12");
  strictEqual(date("petang ni boleh?"), "2026-12-12");
  strictEqual(date("today please"), "2026-12-12");
  strictEqual(date("nak buat appointment esok"), "2026-12-13");
  strictEqual(date("esk pagi"), "2026-12-13");
  strictEqual(date("book for tomorrow"), "2026-12-13");
  strictEqual(date("tmrw"), "2026-12-13");
  strictEqual(date("nk book appt lusa pagi"), "2026-12-14");
  strictEqual(date("the day after tomorrow"), "2026-12-14");
});

Deno.test("day names, Malay and English", () => {
  strictEqual(date("isnin"), "2026-12-14");
  strictEqual(date("hari selasa"), "2026-12-15");
  strictEqual(date("rabu"), "2026-12-16");
  strictEqual(date("khamis petang"), "2026-12-17");
  strictEqual(date("boleh book slot hari jumaat"), "2026-12-18");
  strictEqual(date("sabtu"), "2026-12-12"); // today is Saturday
  strictEqual(date("ahad"), "2026-12-13");
  strictEqual(date("on monday"), "2026-12-14");
  strictEqual(date("friday afternoon"), "2026-12-18");
});

Deno.test("next day names and next week", () => {
  strictEqual(date("sabtu depan"), "2026-12-19");
  strictEqual(date("next saturday"), "2026-12-19");
  strictEqual(date("isnin depan"), "2026-12-14");
  strictEqual(date("rabu minggu depan"), "2026-12-16");
  strictEqual(date("wednesday next week"), "2026-12-16");
  strictEqual(slots("minggu depan").week, "NEXT_WEEK");
  strictEqual(slots("minggu depan").date, null);
  strictEqual(slots("ada slot minggu ni").week, "THIS_WEEK");
  strictEqual(slots("next week").week, "NEXT_WEEK");
});

Deno.test("written dates", () => {
  strictEqual(date("25/12"), "2026-12-25");
  strictEqual(date("25/12/2026"), "2026-12-25");
  strictEqual(date("25-12-26"), "2026-12-25");
  strictEqual(date("25 dec"), "2026-12-25");
  strictEqual(date("25 disember 2026"), "2026-12-25");
  strictEqual(date("dec 25"), "2026-12-25");
  strictEqual(date("3/1"), "2027-01-03"); // January is next year
  strictEqual(date("12/12"), "2026-12-12");
  strictEqual(date("31/2"), null);
});

Deno.test("past dates are rejected", () => {
  for (const text of ["1/12", "10 dec", "10/12/2026", "semalam", "yesterday"]) {
    const s = slots(text);
    strictEqual(s.date, null, text);
    strictEqual(s.past_date, true, text);
  }
  strictEqual(slots("esok").past_date, false);
});

Deno.test("times with am/pm", () => {
  strictEqual(time("3pm"), "15:00");
  strictEqual(time("book for 3pm tomorrow"), "15:00");
  strictEqual(time("3 pm"), "15:00");
  strictEqual(time("3.30pm"), "15:30");
  strictEqual(time("10:15 am"), "10:15");
  strictEqual(time("12pm"), "12:00");
  strictEqual(time("12am"), "00:00");
  strictEqual(time("13pm"), null);
});

Deno.test("times with pagi, petang, malam, tengah hari", () => {
  strictEqual(time("3 petang"), "15:00");
  strictEqual(time("pukul 3 petang"), "15:00");
  strictEqual(time("3 ptg"), "15:00");
  strictEqual(time("nak appointment pukul 10 pagi"), "10:00");
  strictEqual(time("8.30 malam"), "20:30");
  strictEqual(time("1 tengah hari"), "13:00");
  strictEqual(time("12 tengahari"), "12:00");
});

Deno.test("times with pukul / jam and no am/pm use clinic hours", () => {
  strictEqual(time("book dr aminah esok pukul 3"), "15:00");
  strictEqual(time("pkl 2"), "14:00");
  strictEqual(time("jam 10.30"), "10:30");
  strictEqual(time("at 9"), "09:00");
  strictEqual(time("15:30"), "15:30");
  strictEqual(time("3:30"), "15:30");
  strictEqual(time("pukul 25"), null);
});

Deno.test("numbers that are not times", () => {
  strictEqual(time("batuk dah 3 hari"), null);
  strictEqual(time("saya ada 2 anak"), null);
  strictEqual(time("25/12"), null);
});

Deno.test("part of day", () => {
  strictEqual(slots("esok pagi").part_of_day, "MORNING");
  strictEqual(slots("petang khamis").part_of_day, "AFTERNOON");
  strictEqual(slots("tonight").part_of_day, "EVENING");
  strictEqual(slots("pukul 3").part_of_day, "AFTERNOON");
  strictEqual(slots("nak book").part_of_day, null);
});

Deno.test("doctor names: whole and partial, any case", () => {
  strictEqual(slots("book dr aminah esok").doctor_id, 1);
  strictEqual(slots("Book Dr AMINAH").doctor_name, "Aminah Rahman");
  strictEqual(slots("nak jumpa doktor farid").doctor_id, 2);
  strictEqual(slots("dr fari").doctor_id, 2);
  strictEqual(slots("doktor rahman").doctor_id, 1);
  strictEqual(slots("dr tan please").doctor_id, 3);
  strictEqual(slots("aminuddin").doctor_id, 5);
});

Deno.test("doctor names: no match, ambiguous, common and title words", () => {
  strictEqual(slots("nak book appointment esok").doctor_id, null);
  strictEqual(slots("amin").doctor_id, null); // Aminah and Aminuddin both match
  strictEqual(slots("demo doctor").doctor_id, null);
  strictEqual(slots("dr").doctor_id, null);
  strictEqual(slots("ta").doctor_id, null);
});

Deno.test("empty text gives empty slots", () => {
  const s = slots("   ");
  strictEqual(s.date, null);
  strictEqual(s.time, null);
  strictEqual(s.doctor_name, null);
  strictEqual(s.past_date, false);
});
