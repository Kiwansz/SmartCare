"""
Train, evaluate and export the SmartCare intent model (TF-IDF + logistic regression).

Run from the repository root:
    python ml/train.py

Writes:
    ml/model.json                    weights for the Edge Function (plain TypeScript), also
                                     copied to supabase/functions/chat-intent/model.json
    ml/export_samples.json           scikit-learn's own answers for a few messages,
                                     used by the Python and TypeScript agreement tests
    ml/eval_report.md                numbers for the workshop report
    ml/confusion_matrix_test.png     20% test split
    ml/confusion_matrix_holdout.png  holdout file
"""
import csv
import json
import re
import sys
from collections import Counter
from datetime import datetime
from pathlib import Path
from zoneinfo import ZoneInfo

import numpy as np
from sklearn.feature_extraction.text import TfidfVectorizer
from sklearn.linear_model import LogisticRegression
from sklearn.metrics import accuracy_score, classification_report, confusion_matrix
from sklearn.model_selection import StratifiedKFold, cross_validate, train_test_split
from sklearn.pipeline import Pipeline

sys.path.insert(0, str(Path(__file__).resolve().parent))
from features import SLANG, analyzer, clean  # noqa: E402

ML = Path(__file__).resolve().parent
DATASET = ML / "dataset" / "intents.csv"
HOLDOUT = ML / "dataset" / "intents_holdout.csv"
FUNCTION_MODEL = ML.parent / "supabase" / "functions" / "chat-intent" / "model.json"

SEED = 42
TEST_SIZE = 0.20
C_CANDIDATES = [1, 3, 10, 30, 100]
THRESHOLD = 0.70          # below this the app shows quick-reply chips instead of acting
MIN_PER_INTENT = 40
CLASSES = ["BOOK", "CANCEL", "RESCHEDULE", "VIEW_APPOINTMENTS", "CLINIC_INFO", "FAQ", "GREETING", "HUMAN_HELP", "FALLBACK"]
WRITE_INTENTS = {"BOOK", "CANCEL", "RESCHEDULE"}
DECIMALS = 6

# Short sample messages saved with scikit-learn's answers (agreement tests).
SAMPLES = [
    "nak cancel appt esok",
    "Book Dr Aminah lusa pukul 3 petang!",
    "klinik buka pukul brp?",
    "macam mana nak check in",
    "Assalamualaikum",
    "saya demam dan batuk",
    "bila appointment saya minggu ni",
    "asdkjh qwe",
    "",
    "i can't come tmrw, pls cancel",
]


def read_csv(path):
    with open(path, encoding="utf-8", newline="") as f:
        rows = [(r["text"].strip(), r["intent"].strip()) for r in csv.DictReader(f)]
    return [r for r in rows if r[0]]


def check_dataset(rows, holdout):
    """Stop early on problems: unknown labels, too few examples, leaks, personal data."""
    problems = []
    counts = Counter(label for _, label in rows)
    for label in sorted(set(counts) | set(l for _, l in holdout)):
        if label not in CLASSES:
            problems.append(f"unknown intent {label}")
    for label in CLASSES:
        if counts[label] < MIN_PER_INTENT:
            problems.append(f"{label} has {counts[label]} examples, needs {MIN_PER_INTENT}")
    train_clean = {clean(t) for t, _ in rows}
    for text, _ in holdout:
        if clean(text) in train_clean:
            problems.append(f"holdout message also in training data: {text!r}")
    seen = {}
    for text, label in rows:
        key = clean(text)
        if key in seen and seen[key] != label:
            problems.append(f"same message with two intents: {text!r}")
        seen[key] = label
    for text, _ in rows + holdout:
        if re.search(r"\d{8,}", text):
            problems.append(f"long digit run (personal data?) in: {text!r}")
    if problems:
        sys.exit("Dataset problems:\n  " + "\n  ".join(problems))
    return counts


def make_pipeline(c):
    return Pipeline([
        ("tfidf", TfidfVectorizer(analyzer=analyzer, smooth_idf=True, sublinear_tf=False, norm="l2")),
        ("clf", LogisticRegression(alpha=1 / c, max_iter=5000, class_weight="balanced")),
    ])


def evaluate(pipe, texts, labels):
    probs = pipe.predict_proba(texts)
    classes = list(pipe.classes_)
    pred = [classes[i] for i in probs.argmax(axis=1)]
    conf = probs.max(axis=1)
    sure = conf >= THRESHOLD
    correct = np.array([p == y for p, y in zip(pred, labels)])
    wrong_write = int(sum(1 for p, y, s in zip(pred, labels, sure) if s and p != y and p in WRITE_INTENTS))
    return {
        "accuracy": accuracy_score(labels, pred),
        "report": classification_report(labels, pred, labels=CLASSES, digits=3, zero_division=0),
        "report_dict": classification_report(labels, pred, labels=CLASSES, output_dict=True, zero_division=0),
        "matrix": confusion_matrix(labels, pred, labels=CLASSES),
        "n": len(labels),
        "coverage": float(sure.mean()),
        "acc_sure": float(correct[sure].mean()) if sure.any() else float("nan"),
        "wrong_write": wrong_write,
        "errors": [(t, y, p, float(c)) for t, y, p, c in zip(texts, labels, pred, conf) if p != y],
        "low": [(t, y, p, float(c)) for t, y, p, c in zip(texts, labels, pred, conf) if c < THRESHOLD and p == y],
        "conf": conf,
        "correct": correct,
    }


def threshold_table(result):
    """How the confidence threshold trades answered messages against accuracy."""
    lines = ["| Threshold | Answered directly | Accuracy of those | Sent to quick-reply chips |", "|---|---|---|---|"]
    for t in (0.5, 0.6, 0.7, 0.8, 0.9):
        sure = result["conf"] >= t
        acc = f"{result['correct'][sure].mean():.1%}" if sure.any() else "-"
        mark = " (used)" if t == THRESHOLD else ""
        lines.append(f"| {t:.2f}{mark} | {sure.mean():.1%} | {acc} | {1 - sure.mean():.1%} |")
    return "\n".join(lines)


def plot_matrix(matrix, title, path):
    import matplotlib
    matplotlib.use("Agg")
    import matplotlib.pyplot as plt
    from matplotlib.colors import LinearSegmentedColormap

    # One hue, light -> dark (sequential). Colour = share of the true intent (row), text = count.
    cmap = LinearSegmentedColormap.from_list(
        "seq_blue", ["#ffffff", "#cce3fd", "#84b9f3", "#338ced", "#1b64be", "#0e3d7e"])
    rows = matrix.sum(axis=1, keepdims=True)
    share = np.divide(matrix, rows, out=np.zeros_like(matrix, dtype=float), where=rows > 0)

    fig, ax = plt.subplots(figsize=(7.6, 6.4), dpi=150)
    ax.imshow(share, cmap=cmap, vmin=0, vmax=1)
    ax.set_xticks(range(len(CLASSES)), labels=CLASSES, rotation=35, ha="right", fontsize=9, color="#333333")
    ax.set_yticks(range(len(CLASSES)), labels=CLASSES, fontsize=9, color="#333333")
    ax.set_xlabel("Predicted intent", fontsize=10, color="#333333")
    ax.set_ylabel("True intent", fontsize=10, color="#333333")
    ax.set_title(title, fontsize=11, color="#1a1a1a", loc="left", pad=12)
    for i in range(len(CLASSES)):
        for j in range(len(CLASSES)):
            n = int(matrix[i, j])
            if n == 0:
                continue
            ax.text(j, i, str(n), ha="center", va="center", fontsize=10,
                    color="#ffffff" if share[i, j] > 0.55 else "#1a1a1a")
    ax.set_xticks(np.arange(-0.5, len(CLASSES)), minor=True)
    ax.set_yticks(np.arange(-0.5, len(CLASSES)), minor=True)
    ax.grid(which="minor", color="#ffffff", linewidth=2)
    ax.tick_params(which="both", length=0)
    for spine in ax.spines.values():
        spine.set_visible(False)
    fig.tight_layout()
    fig.savefig(path, facecolor="#ffffff")
    plt.close(fig)


def export(pipe, path):
    tfidf = pipe.named_steps["tfidf"]
    clf = pipe.named_steps["clf"]
    vocab = {feat: int(i) for feat, i in sorted(tfidf.vocabulary_.items(), key=lambda kv: kv[1])}
    model = {
        "format": "smartcare-intent-v1",
        "created": datetime.now(ZoneInfo("Asia/Kuala_Lumpur")).strftime("%Y-%m-%d %H:%M"),
        "threshold": THRESHOLD,
        "C": round(1 / clf.alpha, 6),
        "classes": list(clf.classes_),
        "slang": SLANG,
        "vocabulary": vocab,
        "idf": [round(float(v), DECIMALS) for v in tfidf.idf_],
        "coef": [[round(float(v), DECIMALS) for v in row] for row in clf.coef_],
        "intercept": [round(float(v), DECIMALS) for v in clf.intercept_],
    }
    text = json.dumps(model, ensure_ascii=True, separators=(",", ":"))
    path.write_text(text, encoding="utf-8")
    # The Edge Function bundles its own copy; keep both identical.
    FUNCTION_MODEL.parent.mkdir(parents=True, exist_ok=True)
    FUNCTION_MODEL.write_text(text, encoding="utf-8")
    return model


def table_row(name, result):
    return (f"| {name} | {result['n']} | {result['accuracy']:.1%} | {result['report_dict']['macro avg']['f1-score']:.3f} "
            f"| {result['coverage']:.1%} | {result['acc_sure']:.1%} | {result['wrong_write']} |")


def per_intent_table(result):
    lines = ["| Intent | Precision | Recall | F1 | Messages |", "|---|---|---|---|---|"]
    for label in CLASSES:
        r = result["report_dict"][label]
        lines.append(f"| {label} | {r['precision']:.3f} | {r['recall']:.3f} | {r['f1-score']:.3f} | {int(r['support'])} |")
    return "\n".join(lines)


def matrix_table(matrix):
    short = {"VIEW_APPOINTMENTS": "VIEW", "CLINIC_INFO": "INFO", "GREETING": "GREET", "FALLBACK": "FALLBK"}
    head = "| True \\ Predicted | " + " | ".join(short.get(c, c) for c in CLASSES) + " |"
    lines = [head, "|---" * (len(CLASSES) + 1) + "|"]
    for label, row in zip(CLASSES, matrix):
        lines.append(f"| {label} | " + " | ".join(str(int(v)) for v in row) + " |")
    return "\n".join(lines)


def error_list(result):
    if not result["errors"]:
        return "None."
    return "\n".join(f"- \"{t}\": true {y}, predicted {p} ({c:.2f})" for t, y, p, c in result["errors"])


def main():
    rows = read_csv(DATASET)
    holdout = read_csv(HOLDOUT)
    counts = check_dataset(rows, holdout)
    texts = [t for t, _ in rows]
    labels = [l for _, l in rows]

    x_train, x_test, y_train, y_test = train_test_split(
        texts, labels, test_size=TEST_SIZE, random_state=SEED, stratify=labels)

    # Pick C by 5-fold cross-validation on the training part only. The app acts on the
    # probability (threshold), so the deciding score is log loss (how trustworthy the
    # probabilities are); accuracy is reported next to it.
    folds = StratifiedKFold(n_splits=5, shuffle=True, random_state=SEED)
    cv = {}
    for c in C_CANDIDATES:
        scores = cross_validate(make_pipeline(c), x_train, y_train, cv=folds, scoring=["accuracy", "neg_log_loss"])
        cv[c] = (float(scores["test_accuracy"].mean()), float(-scores["test_neg_log_loss"].mean()))
    best_c = min(C_CANDIDATES, key=lambda c: (round(cv[c][1], 6), c))

    split_pipe = make_pipeline(best_c).fit(x_train, y_train)
    test = evaluate(split_pipe, x_test, y_test)

    # Final model: all of intents.csv. The holdout file is still never seen in training.
    final_pipe = make_pipeline(best_c).fit(texts, labels)
    hold = evaluate(final_pipe, [t for t, _ in holdout], [l for _, l in holdout])

    model = export(final_pipe, ML / "model.json")
    probs = final_pipe.predict_proba(SAMPLES)
    samples = [{"text": t, "intent": final_pipe.classes_[p.argmax()], "confidence": round(float(p.max()), 6),
                "probs": {c: round(float(v), 6) for c, v in zip(final_pipe.classes_, p)}}
               for t, p in zip(SAMPLES, probs)]
    (ML / "export_samples.json").write_text(json.dumps(samples, indent=2), encoding="utf-8")

    plot_matrix(test["matrix"], f"Confusion matrix, 20% test split ({test['n']} messages)", ML / "confusion_matrix_test.png")
    plot_matrix(hold["matrix"], f"Confusion matrix, holdout file ({hold['n']} messages)", ML / "confusion_matrix_holdout.png")

    size_kb = (ML / "model.json").stat().st_size / 1024
    report = f"""# SmartCare intent model: evaluation

Generated by `python ml/train.py` on {model['created']} (Asia/Kuala_Lumpur). Do not edit by hand.

## Model
- TF-IDF over word 1-2 grams and character 3-5 grams (inside each word), after the
  clean-up and slang table in `ml/features.py`, then multinomial logistic regression
  (`class_weight="balanced"`).
- C = {best_c} (regularisation, `alpha = 1/C`), picked by the lowest log loss in 5-fold
  cross-validation on the training part only:

| C | CV accuracy | CV log loss |
|---|---|---|
{chr(10).join(f"| {c}{' (used)' if c == best_c else ''} | {cv[c][0]:.1%} | {cv[c][1]:.3f} |" for c in C_CANDIDATES)}

- {len(model['vocabulary'])} features, {len(model['classes'])} intents, `model.json` is {size_kb:.0f} KB.
- Confidence threshold {THRESHOLD:.2f}: below it the app shows quick-reply chips and never starts an action.

## Dataset
- `dataset/intents.csv`: {len(rows)} messages ({", ".join(f"{c} {counts[c]}" for c in CLASSES)}).
- Split 80/20, stratified, random seed {SEED}: {len(x_train)} train, {len(x_test)} test.
- `dataset/intents_holdout.csv`: {len(holdout)} extra messages written separately, never used in training.
- Mixed Malay and English, short forms and typos. No real names, IC numbers or phone numbers.

## Results
| Set | Messages | Accuracy | Macro F1 | Confident (>= {THRESHOLD:.2f}) | Accuracy when confident | Wrong BOOK/CANCEL/RESCHEDULE when confident |
|---|---|---|---|---|---|---|
{table_row("20% test split (model trained on 80%)", test)}
{table_row("Holdout file (model trained on all of intents.csv)", hold)}

"Wrong BOOK/CANCEL/RESCHEDULE when confident" counts messages that would wrongly start
a booking, cancel or reschedule flow. Even then nothing is written: every action needs the patient to press Confirm.

### Confidence threshold, 20% test split
{threshold_table(test)}

### Confidence threshold, holdout file
{threshold_table(hold)}

### Per intent, 20% test split
{per_intent_table(test)}

### Confusion matrix, 20% test split
![Confusion matrix, test split](confusion_matrix_test.png)

{matrix_table(test['matrix'])}

### Per intent, holdout file
{per_intent_table(hold)}

### Confusion matrix, holdout file
![Confusion matrix, holdout](confusion_matrix_holdout.png)

{matrix_table(hold['matrix'])}

## Wrong predictions
Test split:
{error_list(test)}

Holdout file:
{error_list(hold)}

## Agreement with the exported weights
`python -m unittest discover -s ml -p "test_*.py"` runs sample messages through `model.json` in plain
Python (no scikit-learn) and checks the intent and probabilities match scikit-learn. The Edge Function
tests use `export_samples.json` the same way.
"""
    (ML / "eval_report.md").write_text(report, encoding="utf-8")

    print(f"C={best_c}  cv={cv}")
    print(f"Test split accuracy: {test['accuracy']:.3f}  ({test['n']} messages)")
    print(test["report"])
    print(test["matrix"])
    print(f"Holdout accuracy: {hold['accuracy']:.3f}  ({hold['n']} messages)")
    print(hold["report"])
    print(hold["matrix"])
    print(f"Confident share: test {test['coverage']:.1%}, holdout {hold['coverage']:.1%}")
    print("Test errors:", test["errors"])
    print("Holdout errors:", hold["errors"])
    print("Correct but unsure (holdout):", hold["low"])
    print(f"model.json: {len(model['vocabulary'])} features, {size_kb:.0f} KB")


if __name__ == "__main__":
    main()
