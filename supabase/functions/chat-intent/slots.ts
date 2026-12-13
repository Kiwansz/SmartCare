// Reads date, time and doctor name from a chat message with simple rules (not the model).
// All dates are clinic dates (Asia/Kuala_Lumpur) as yyyy-MM-dd; times are 24-hour HH:mm.

export const CLINIC_TIME_ZONE = "Asia/Kuala_Lumpur";

export type PartOfDay = "MORNING" | "AFTERNOON" | "EVENING";
export type Week = "THIS_WEEK" | "NEXT_WEEK";

export interface Doctor {
  doctor_id: number;
  full_name: string;
}

export interface Slots {
  date: string | null;
  time: string | null;
  doctor_name: string | null;
  doctor_id: number | null;
  /** "pagi", "petang", "morning"... or the part of day of the time found. */
  part_of_day: PartOfDay | null;
  /** "minggu depan" / "next week" with no day named. */
  week: Week | null;
  /** True when the message named a date that has already passed (the date is then null). */
  past_date: boolean;
}

/** Today's date in the clinic's time zone, e.g. "2026-12-12". */
export function clinicToday(now: Date = new Date()): string {
  // en-CA formats as yyyy-mm-dd.
  return new Intl.DateTimeFormat("en-CA", {
    timeZone: CLINIC_TIME_ZONE, year: "numeric", month: "2-digit", day: "2-digit",
  }).format(now);
}

// ---------- date helpers (whole days, no time zone involved) ----------

function toDays(iso: string): number {
  const [y, m, d] = iso.split("-").map(Number);
  return Date.UTC(y, m - 1, d) / 86_400_000;
}

function fromDays(days: number): string {
  return new Date(days * 86_400_000).toISOString().slice(0, 10);
}

function addDays(iso: string, n: number): string {
  return fromDays(toDays(iso) + n);
}

/** 0 = Monday ... 6 = Sunday. */
function weekday(iso: string): number {
  return (new Date(toDays(iso) * 86_400_000).getUTCDay() + 6) % 7;
}

function validDate(y: number, m: number, d: number): string | null {
  if (m < 1 || m > 12 || d < 1 || d > 31) return null;
  const iso = `${String(y).padStart(4, "0")}-${String(m).padStart(2, "0")}-${String(d).padStart(2, "0")}`;
  return fromDays(toDays(iso)) === iso ? iso : null; // rejects 31/2 and similar
}

// ---------- word lists ----------

const WEEKDAYS: Record<string, number> = {
  isnin: 0, monday: 0, mon: 0,
  selasa: 1, tuesday: 1, tue: 1, tues: 1,
  rabu: 2, wednesday: 2, wed: 2,
  khamis: 3, thursday: 3, thu: 3, thur: 3, thurs: 3,
  jumaat: 4, jumat: 4, friday: 4, fri: 4,
  sabtu: 5, saturday: 5, sat: 5,
  ahad: 6, sunday: 6, sun: 6,
};

const MONTHS: Record<string, number> = {
  jan: 1, januari: 1, january: 1,
  feb: 2, februari: 2, february: 2,
  mac: 3, mar: 3, march: 3,
  apr: 4, april: 4,
  mei: 5, may: 5,
  jun: 6, june: 6,
  jul: 7, julai: 7, july: 7,
  ogos: 8, aug: 8, august: 8,
  sep: 9, sept: 9, september: 9,
  okt: 10, oct: 10, oktober: 10, october: 10,
  nov: 11, november: 11,
  dis: 12, dec: 12, disember: 12, december: 12,
};

const PART_WORDS: Record<string, PartOfDay> = {
  pagi: "MORNING", morning: "MORNING",
  tengahari: "AFTERNOON", petang: "AFTERNOON", afternoon: "AFTERNOON",
  malam: "EVENING", evening: "EVENING", night: "EVENING", tonight: "EVENING",
};

/** Words in doctor names that say nothing about who the doctor is. */
const NAME_STOP_WORDS = new Set(["doctor", "doktor", "dr", "demo", "dato", "datuk", "prof", "bin", "binti", "bt", "bte"]);

// ---------- text ----------

/** Lowercase, keep a-z, 0-9 and the separators used in dates and times (: . / -), apply slang. */
export function slotWords(text: string, slang: Record<string, string>): string[] {
  const basic = String(text).toLowerCase().replace(/[^a-z0-9:./-]+/g, " ").trim();
  if (!basic) return [];
  const words: string[] = [];
  for (const raw of basic.split(" ")) {
    const word = raw.replace(/^[.:/-]+|[.:/-]+$/g, "");
    if (!word) continue;
    const replaced = Object.hasOwn(slang, word) ? slang[word] : word;
    words.push(...replaced.split(" "));
  }
  // "tengah hari" -> "tengahari", so it is one part-of-day word.
  const joined: string[] = [];
  for (let i = 0; i < words.length; i++) {
    if (words[i] === "tengah" && words[i + 1] === "hari") {
      joined.push("tengahari");
      i++;
    } else joined.push(words[i]);
  }
  return joined;
}

// ---------- date ----------

interface DateResult {
  date: string | null;
  week: Week | null;
  past: boolean;
}

/** A day and month with no year: the nearest one, unless it passed less than a month ago. */
function resolveDayMonth(d: number, m: number, y: number | null, today: string): DateResult {
  const year = y !== null ? (y < 100 ? 2000 + y : y) : Number(today.slice(0, 4));
  let iso = validDate(year, m, d);
  if (iso === null) return { date: null, week: null, past: false };
  if (y === null && toDays(iso) < toDays(today) - 31) iso = validDate(year + 1, m, d);
  if (iso === null) return { date: null, week: null, past: false };
  if (toDays(iso) < toDays(today)) return { date: null, week: null, past: true };
  return { date: iso, week: null, past: false };
}

export function parseDate(words: string[], today: string): DateResult {
  const text = " " + words.join(" ") + " ";
  const has = (phrase: string) => text.includes(" " + phrase + " ");

  // 1. Numbers: 25/12, 25/12/2026, 25-12-26
  const numeric = text.match(/ (\d{1,2})[/-](\d{1,2})(?:[/-](\d{2,4}))? /);
  if (numeric) {
    return resolveDayMonth(Number(numeric[1]), Number(numeric[2]), numeric[3] ? Number(numeric[3]) : null, today);
  }

  // 2. Month names: "25 dec", "25 disember 2026", "dec 25"
  for (let i = 0; i < words.length; i++) {
    const month = MONTHS[words[i]];
    if (month === undefined) continue;
    const before = /^\d{1,2}$/.test(words[i - 1] ?? "") ? Number(words[i - 1]) : null;
    const after = /^\d{1,2}$/.test(words[i + 1] ?? "") ? Number(words[i + 1]) : null;
    const day = before ?? after;
    if (day === null) continue;
    const yearWord = words[before !== null ? i + 1 : i + 2] ?? "";
    const year = /^\d{4}$/.test(yearWord) ? Number(yearWord) : null;
    return resolveDayMonth(day, month, year, today);
  }

  // 3. Relative words
  if (has("semalam") || has("yesterday")) return { date: null, week: null, past: true };
  if (has("lusa") || has("day after tomorrow")) return { date: addDays(today, 2), week: null, past: false };
  if (has("esok") || has("besok") || has("tomorrow")) return { date: addDays(today, 1), week: null, past: false };
  if (has("hari ini") || has("hari ni") || has("today") || has("tonight") ||
      /(pagi|petang|tengahari|malam) (ni|ini) /.test(text)) {
    return { date: today, week: null, past: false };
  }

  // 4. Day names: "isnin" (next one, today included), "isnin depan" / "next monday" (after today),
  //    "isnin minggu depan" / "monday next week" (the Monday of next week)
  const nextWeek = has("minggu depan") || has("next week");
  for (let i = 0; i < words.length; i++) {
    const target = WEEKDAYS[words[i]];
    if (target === undefined) continue;
    const todayDow = weekday(today);
    if (nextWeek) {
      const nextMonday = addDays(today, 7 - todayDow);
      return { date: addDays(nextMonday, target), week: null, past: false };
    }
    let delta = (target - todayDow + 7) % 7;
    const isNext = words[i - 1] === "next" || words[i + 1] === "depan";
    if (isNext && delta === 0) delta = 7;
    return { date: addDays(today, delta), week: null, past: false };
  }

  // 5. A week with no day
  if (nextWeek) return { date: null, week: "NEXT_WEEK", past: false };
  if (has("minggu ni") || has("minggu ini") || has("this week")) return { date: null, week: "THIS_WEEK", past: false };
  return { date: null, week: null, past: false };
}

// ---------- time ----------

function hhmm(h: number, m: number): string | null {
  if (h < 0 || h > 23 || m < 0 || m > 59) return null;
  return `${String(h).padStart(2, "0")}:${String(m).padStart(2, "0")}`;
}

/** Clinic guess for an hour said with no am/pm: 1-7 is afternoon, 8-11 is morning. */
function clinicHour(h: number): number {
  return h >= 1 && h <= 7 ? h + 12 : h;
}

export function parseTime(words: string[]): string | null {
  const text = " " + words.join(" ") + " ";

  // 3pm, 3 pm, 3.30pm, 3:30 am
  let m = text.match(/ (\d{1,2})(?:[:.](\d{2}))? ?(am|pm) /);
  if (m) {
    let h = Number(m[1]);
    if (h < 1 || h > 12) return null;
    if (m[3] === "pm" && h !== 12) h += 12;
    if (m[3] === "am" && h === 12) h = 0;
    return hhmm(h, Number(m[2] ?? 0));
  }

  // 3 petang, 10 pagi, 8.30 malam, 1 tengahari
  m = text.match(/ (\d{1,2})(?:[:.](\d{2}))? (pagi|petang|tengahari|malam) /);
  if (m) {
    let h = Number(m[1]);
    if (h < 1 || h > 12) return null;
    if (m[3] === "pagi" && h === 12) h = 0;
    if ((m[3] === "petang" || m[3] === "malam") && h !== 12) h += 12;
    if (m[3] === "tengahari" && h <= 6) h += 12;
    return hhmm(h, Number(m[2] ?? 0));
  }

  // pukul 3, jam 10.30, at 2
  m = text.match(/ (?:pukul|jam|at) (\d{1,2})(?:[:.](\d{2}))? /);
  if (m) return hhmm(clinicHour(Number(m[1])), Number(m[2] ?? 0));

  // 15:30, 3:30 (a colon means a time; a dot alone could be anything)
  m = text.match(/ (\d{1,2}):(\d{2}) /);
  if (m) {
    const h = Number(m[1]);
    return hhmm(m[1].length === 1 ? clinicHour(h) : h, Number(m[2]));
  }
  return null;
}

export function parsePartOfDay(words: string[], time: string | null): PartOfDay | null {
  for (const w of words) if (PART_WORDS[w]) return PART_WORDS[w];
  if (time === null) return null;
  const h = Number(time.slice(0, 2));
  return h < 12 ? "MORNING" : h < 18 ? "AFTERNOON" : "EVENING";
}

// ---------- doctor ----------

/**
 * Matches a doctor by name, case-insensitive. A whole name word always counts ("aminah");
 * a shorter piece counts from 4 letters ("amin") unless it is an everyday word the model
 * already knows ([isCommonWord]). Two doctors matching equally well gives no match.
 */
export function matchDoctor(
  words: string[],
  doctors: Doctor[],
  isCommonWord: (word: string) => boolean = () => false,
): Doctor | null {
  let best: Doctor | null = null;
  let bestScore = 0;
  let tie = false;
  for (const doctor of doctors) {
    const nameWords = doctor.full_name.toLowerCase().split(/[^a-z]+/)
      .filter((w) => w.length >= 3 && !NAME_STOP_WORDS.has(w));
    let score = 0;
    for (const w of words) {
      if (w.length < 3 || NAME_STOP_WORDS.has(w)) continue;
      for (const name of nameWords) {
        if (w === name) score = Math.max(score, 2);
        else if (w.length >= 4 && name.startsWith(w) && !isCommonWord(w)) score = Math.max(score, 1);
      }
    }
    if (score > bestScore) {
      best = doctor;
      bestScore = score;
      tie = false;
    } else if (score > 0 && score === bestScore) {
      tie = true;
    }
  }
  return tie ? null : best;
}

// ---------- all together ----------

export function parseSlots(
  text: string,
  today: string,
  doctors: Doctor[],
  slang: Record<string, string>,
  isCommonWord?: (word: string) => boolean,
): Slots {
  const words = slotWords(text, slang);
  const date = parseDate(words, today);
  const time = parseTime(words);
  const doctor = matchDoctor(words, doctors, isCommonWord);
  return {
    date: date.date,
    time,
    doctor_name: doctor?.full_name ?? null,
    doctor_id: doctor?.doctor_id ?? null,
    part_of_day: parsePartOfDay(words, time),
    week: date.week,
    past_date: date.past,
  };
}
