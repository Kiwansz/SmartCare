// Runs the SmartCare intent model (TF-IDF + logistic regression) from model.json.
// Line-by-line copy of ml/features.py; ml/export_samples.json proves both give the same answers.

export interface IntentModel {
  format: string;
  created: string;
  threshold: number;
  classes: string[];
  slang: Record<string, string>;
  vocabulary: Record<string, number>;
  idf: number[];
  coef: number[][];
  intercept: number[];
}

export interface Prediction {
  intent: string;
  confidence: number;
  probs: Record<string, number>;
  /** How many features of the message the model knows. 0 means nothing was recognised. */
  known: number;
}

/** Lowercase, keep only a-z and 0-9 (everything else becomes a space), replace slang words. */
export function clean(text: string, slang: Record<string, string>): string {
  const basic = String(text).toLowerCase().replace(/[^a-z0-9]+/g, " ").trim();
  if (!basic) return "";
  const words: string[] = [];
  for (const word of basic.split(" ")) {
    const replaced = Object.hasOwn(slang, word) ? slang[word] : word;
    words.push(...replaced.split(" "));
  }
  return words.join(" ");
}

/** Word unigrams and bigrams, then character 3-5 grams of each word padded with spaces. */
export function features(cleaned: string): string[] {
  if (!cleaned) return [];
  const words = cleaned.split(" ");
  const out = words.map((w) => "w:" + w);
  for (let i = 0; i < words.length - 1; i++) out.push("w:" + words[i] + " " + words[i + 1]);
  for (const w of words) {
    const padded = " " + w + " ";
    for (let n = 3; n <= 5; n++) {
      for (let i = 0; i + n <= padded.length; i++) out.push("c:" + padded.slice(i, i + n));
    }
  }
  return out;
}

/** A model ready to use: the vocabulary as a Map for fast, safe lookups. */
export interface LoadedModel {
  model: IntentModel;
  vocab: Map<string, number>;
}

export function loadModel(model: IntentModel): LoadedModel {
  const n = model.idf.length;
  if (model.coef.length !== model.classes.length || model.intercept.length !== model.classes.length) {
    throw new Error("model.json: classes, coef and intercept do not match");
  }
  if (model.coef.some((row) => row.length !== n)) throw new Error("model.json: coef width does not match idf");
  return { model, vocab: new Map(Object.entries(model.vocabulary)) };
}

/** Sparse TF-IDF vector (feature index -> weight), L2 normalised. Unknown features are ignored. */
export function vectorize(loaded: LoadedModel, text: string): Map<number, number> {
  const { model, vocab } = loaded;
  const counts = new Map<number, number>();
  for (const feat of features(clean(text, model.slang))) {
    const index = vocab.get(feat);
    if (index !== undefined) counts.set(index, (counts.get(index) ?? 0) + 1);
  }
  const vec = new Map<number, number>();
  let sumSquares = 0;
  for (const [i, c] of counts) {
    const v = c * model.idf[i];
    vec.set(i, v);
    sumSquares += v * v;
  }
  const norm = Math.sqrt(sumSquares);
  if (norm > 0) for (const [i, v] of vec) vec.set(i, v / norm);
  return vec;
}

/** Linear scores + softmax. The first class wins a tie, as in Python. */
export function predict(loaded: LoadedModel, text: string): Prediction {
  const { model } = loaded;
  const vec = vectorize(loaded, text);
  const scores = model.coef.map((row, k) => {
    let s = model.intercept[k];
    for (const [i, v] of vec) s += row[i] * v;
    return s;
  });
  const top = Math.max(...scores);
  const exps = scores.map((s) => Math.exp(s - top));
  const total = exps.reduce((a, b) => a + b, 0);
  const probs: Record<string, number> = {};
  let best = 0;
  model.classes.forEach((label, k) => {
    probs[label] = exps[k] / total;
    if (exps[k] > exps[best]) best = k;
  });
  return { intent: model.classes[best], confidence: exps[best] / total, probs, known: vec.size };
}
