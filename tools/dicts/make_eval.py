#!/usr/bin/env python3
"""
Writes the running-text samples the glide and autocorrect stands are measured on
(`app/src/test/resources/typing-eval/<lang>.txt`): a few thousand words with the two words before
them, drawn evenly from text the dictionaries and context tables were **not** built from.

    python3 -I tools/dicts/make_eval.py --work W

Held-out text per language:
  ru  the odd lines of OPUS OpenSubtitles v2018 `mono/ru.txt.gz` (build_ru.py counts the even ones)
  az  Leipzig `aze_news_2020_30K`  (build_az.py uses newscrawl 2013 and Wikipedia 2021)
  en  Leipzig `eng_news_2020_30K`  (tools/glide-dict uses eng_news_2024_1M)

One line per sample, `before2 before1 word`, lower-cased by the language's own rule, with `-` where
the keyboard would see no previous word (the start of a line, or a comma, digit or full stop in
between — the same rule `previousWordsOf` in the keyboard applies). The word itself is any word of
the text, in the dictionary or not: what share of them the dictionary knows is one of the figures
the stand reports.
"""
import argparse, os, random, re, sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from common import gz_lines, leipzig_sentences, log
from build_az import az_lower

SAMPLES = 4000
WORD = re.compile(r"[^\W\d_]+(?:['’-][^\W\d_]+)*")


def samples(lines, lower, rng, want=SAMPLES, pool=400_000):
    """Reservoir-samples [want] word positions out of the first [pool] usable lines."""
    out, seen = [], 0
    for n, line in enumerate(lines):
        if n >= pool:
            break
        # A context reaches back over spaces only.
        for piece in re.split(r"[^\w\s'’-]|\d|\s[-–—]\s", line):
            words = [lower(w).replace("’", "'") for w in WORD.findall(piece)]
            for i, word in enumerate(words):
                seen += 1
                row = (words[i - 2] if i >= 2 else "-", words[i - 1] if i >= 1 else "-", word)
                if len(out) < want:
                    out.append(row)
                elif rng.randrange(seen) < want:
                    out[rng.randrange(want)] = row
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--work", required=True)
    ap.add_argument("--out", default=os.path.join(os.path.dirname(__file__), "..", "..",
                                                  "app", "src", "test", "resources", "typing-eval"))
    args = ap.parse_args()
    w = args.work
    sources = {
        "ru": (lambda: (l for i, l in enumerate(gz_lines(os.path.join(w, "os-ru-mono", "ru.txt.gz")))
                        if i % 2 == 1 and i % 37 == 1), str.lower),
        "az": (lambda: leipzig_sentences(os.path.join(w, "eval-aze_news_2020_30K", "aze_news_2020_30K.tar.gz")),
               az_lower),
        "en": (lambda: leipzig_sentences(os.path.join(w, "eval-eng_news_2020_30K", "eng_news_2020_30K.tar.gz")),
               str.lower),
    }
    os.makedirs(args.out, exist_ok=True)
    for lang, (lines, lower) in sources.items():
        rows = samples(lines(), lower, random.Random(20261220))
        path = os.path.join(args.out, f"{lang}.txt")
        with open(path, "w", encoding="utf-8") as f:
            for row in rows:
                f.write(" ".join(row) + "\n")
        log(f"{lang}: {len(rows)} samples -> {path}")


if __name__ == "__main__":
    main()
