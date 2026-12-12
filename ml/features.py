"""
Text cleaning, features and a plain-code predictor for the SmartCare intent model.

The Edge Function (TypeScript) repeats exactly these steps, reading the same
model.json, so every rule here must stay simple enough to copy line by line:

  clean(text)       lowercase, keep a-z and 0-9, collapse spaces, replace slang words
  features(text)    word 1-2 grams ("w:...") + character 3-5 grams inside each word ("c:...")
  vectorize(...)    term count x idf, then L2 normalise
  predict(...)      linear scores + softmax -> {intent: probability}

The slang table is stored inside model.json, so Python and TypeScript use one copy.
"""
import json
import math
import re

# Short forms, typos and slang -> one standard word (or words). Keys and values are
# already lowercase a-z/0-9 only. Applied word by word after the basic clean-up.
SLANG = {
    # appointment / booking
    "appt": "appointment", "apt": "appointment", "appoinment": "appointment",
    "appoitment": "appointment", "apointment": "appointment", "temujaji": "temujanji",
    "boking": "booking", "bookkan": "book", "bukkan": "book",
    # cancel
    "cnsel": "cancel", "cancle": "cancel", "cansel": "cancel", "cencel": "cancel",
    "cancelkan": "cancel", "batalkn": "batalkan",
    # doctor
    "dr": "doctor", "doc": "doctor", "doktor": "doctor",
    # Malay short forms
    "x": "tak", "tk": "tak", "nk": "nak", "nok": "nak", "sy": "saya",
    "sye": "saya", "aku": "saya", "esk": "esok", "harini": "hari ini", "hr": "hari",
    "mcm": "macam", "camne": "macam mana", "camana": "macam mana",
    "macamana": "macam mana", "pkl": "pukul", "brp": "berapa", "bape": "berapa",
    "tlg": "tolong", "blh": "boleh", "bleh": "boleh", "bole": "boleh", "leh": "boleh",
    "ape": "apa", "dgn": "dengan", "utk": "untuk", "yg": "yang", "dah": "sudah",
    "bukak": "buka", "tgk": "tengok", "skrg": "sekarang", "mlm": "malam",
    "ptg": "petang", "slmt": "selamat", "aslmkm": "assalamualaikum",
    "askum": "assalamualaikum", "salam": "assalamualaikum",
    # English short forms
    "pls": "please", "plz": "please", "u": "you", "ur": "your", "wat": "what",
    "wanna": "want to", "tmrw": "tomorrow", "tmr": "tomorrow", "tq": "thank you",
    "thx": "thanks", "tqvm": "thank you", "tenkiu": "thank you", "hye": "hi",
    "hai": "hi", "helo": "hello", "hallo": "hello",
}

_NOT_ALNUM = re.compile(r"[^a-z0-9]+")


def clean(text, slang=SLANG):
    """Lowercase, keep only a-z and 0-9 (everything else becomes a space), apply slang."""
    basic = _NOT_ALNUM.sub(" ", str(text).lower()).strip()
    if not basic:
        return ""
    words = []
    for word in basic.split(" "):
        words.extend(slang.get(word, word).split(" "))
    return " ".join(words)


def features(cleaned):
    """Word unigrams and bigrams, then character 3-5 grams of each word padded with spaces."""
    if not cleaned:
        return []
    words = cleaned.split(" ")
    out = ["w:" + w for w in words]
    out += ["w:" + words[i] + " " + words[i + 1] for i in range(len(words) - 1)]
    for w in words:
        padded = " " + w + " "
        for n in range(3, 6):
            for i in range(len(padded) - n + 1):
                out.append("c:" + padded[i:i + n])
    return out


def analyzer(text):
    """The callable given to scikit-learn's TfidfVectorizer."""
    return features(clean(text))


# ---------------------------------------------------------------------------
# Plain-code predictor that uses only model.json (no scikit-learn).
# ---------------------------------------------------------------------------

def load_model(path):
    with open(path, encoding="utf-8") as f:
        return json.load(f)


def vectorize(model, text):
    """Sparse TF-IDF vector {feature index: weight}, L2 normalised. Unknown features are ignored."""
    vocab = model["vocabulary"]
    idf = model["idf"]
    counts = {}
    for feat in features(clean(text, model["slang"])):
        index = vocab.get(feat)
        if index is not None:
            counts[index] = counts.get(index, 0) + 1
    vec = {i: c * idf[i] for i, c in counts.items()}
    norm = math.sqrt(sum(v * v for v in vec.values()))
    if norm > 0:
        vec = {i: v / norm for i, v in vec.items()}
    return vec


def predict(model, text):
    """Returns (best intent, its probability, {intent: probability}, number of known features)."""
    vec = vectorize(model, text)
    scores = []
    for row, bias in zip(model["coef"], model["intercept"]):
        scores.append(bias + sum(row[i] * v for i, v in vec.items()))
    top = max(scores)
    exps = [math.exp(s - top) for s in scores]
    total = sum(exps)
    probs = {label: e / total for label, e in zip(model["classes"], exps)}
    best = max(probs, key=probs.get)
    return best, probs[best], probs, len(vec)
