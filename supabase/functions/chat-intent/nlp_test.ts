// deno test supabase/functions/chat-intent
import { deepStrictEqual, ok, strictEqual } from "node:assert";
import functionModel from "./model.json" with { type: "json" };
import mlModel from "../../../ml/model.json" with { type: "json" };
import samples from "../../../ml/export_samples.json" with { type: "json" };
import { clean, features, type IntentModel, loadModel, predict } from "./nlp.ts";

const model = loadModel(functionModel as IntentModel);
const slang = model.model.slang;
const TOLERANCE = 1e-4;

Deno.test("clean: lowercase and punctuation (same cases as ml/test_export.py)", () => {
  strictEqual(clean("  Klinik BUKA pukul berapa?!  ", slang), "klinik buka pukul berapa");
  strictEqual(clean("", slang), "");
  strictEqual(clean("?!...", slang), "");
});

Deno.test("clean: slang and short forms", () => {
  strictEqual(clean("nk cnsel appt esk", slang), "nak cancel appointment esok");
  strictEqual(clean("x boleh datang", slang), "tak boleh datang");
  strictEqual(clean("camne nak check-in", slang), "macam mana nak check in");
  strictEqual(clean("harini", slang), "hari ini");
});

Deno.test("clean: a slang key that is also an Object property is not special", () => {
  strictEqual(clean("constructor toString", slang), "constructor tostring");
});

Deno.test("features: words, word pairs and character pieces inside words", () => {
  const f = features("hi doctor");
  for (const expected of ["w:hi", "w:hi doctor", "c: hi", "c:hi ", "c: doct"]) ok(f.includes(expected), expected);
  ok(!f.includes("c:i d"));
  deepStrictEqual(features(""), []);
});

Deno.test("model.json next to the function is the same as ml/model.json", () => {
  strictEqual(functionModel.created, mlModel.created);
  deepStrictEqual(functionModel.intercept, mlModel.intercept);
  strictEqual(functionModel.idf.length, mlModel.idf.length);
});

Deno.test("predict agrees with scikit-learn on ml/export_samples.json", () => {
  ok(samples.length >= 5);
  for (const sample of samples) {
    const p = predict(model, sample.text);
    strictEqual(p.intent, sample.intent, sample.text);
    ok(Math.abs(p.confidence - sample.confidence) < TOLERANCE, sample.text);
    for (const [label, prob] of Object.entries(sample.probs)) {
      ok(Math.abs(p.probs[label] - (prob as number)) < TOLERANCE, `${sample.text} ${label}`);
    }
  }
});

Deno.test("predict: probabilities add up to 1", () => {
  const p = predict(model, "nak book appointment esok");
  const total = Object.values(p.probs).reduce((a, b) => a + b, 0);
  ok(Math.abs(total - 1) < 1e-9);
  strictEqual(p.intent, "BOOK");
});

Deno.test("predict: gibberish and empty text are FALLBACK", () => {
  for (const text of ["zzqx vvkk", "asdkjh qwe", "   "]) strictEqual(predict(model, text).intent, "FALLBACK", text);
  strictEqual(predict(model, "").known, 0);
});
