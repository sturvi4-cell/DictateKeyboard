#!/usr/bin/env python3
"""
Build the bundled Russian word list and context tables: ru.json, ru_bigrams.txt, ru_trigrams.txt.

    python3 -I tools/dicts/build_ru.py --work <dir with the downloads> [--out app/src/main/assets/ime/dict]

The downloadable Russian list has 82,188 word forms. Russian inflects — a noun has a dozen forms, a
verb several dozen — so a list that size knows the lemma and misses the form being typed, which
autocorrect then "fixes" and glide typing cannot produce at all. This one keeps about 300,000.

Frequencies (see README.md for the downloads and their licences):
  * OPUS OpenSubtitles v2018, `ru.freq.gz` — the register closest to messaging; weight 0.6
  * Leipzig `rus-ru_web-public_2019_1M` — the web; weight 0.25
  * Leipzig `rus_news_2024_1M` — current names and vocabulary; weight 0.15

What is a word:
  * a form the Russian Hunspell dictionary accepts (wooorm/dictionaries `ru`, BSD-style licence,
    A. I. Lebedev) — consulted at build time only, as generate.py does; or
  * a form it rejects that at least two of the three corpora use, often — names (Трамп), abbreviations
    (США), words newer than the dictionary (дрон, соцсети) — in the casing the corpora give it
    mid-sentence, unless it is one edit from a much commoner word (пасибо, теб); or
  * a line of ru_extra.txt: everyday colloquial spellings (щас, чё, окей).

Context tables are counted from the sentences of both Leipzig packages and every second line of the
OpenSubtitles text (`mono/ru.txt.gz`), cut at any token outside the word list.
"""
import argparse, os, pickle, re, sys

# `python3 -I` leaves the script's own directory off the path, on purpose; name it explicitly.
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from common import (corpus_form, count_ngrams, edits1, gz_lines, hunspell_rejected, is_stammer, leipzig_sentences,
                    leipzig_words, log, merge_weighted, mid_sentence_forms, opus_freq, scale, write_json,
                    write_runs, write_table)

HERE = os.path.dirname(os.path.abspath(__file__))
RU = re.compile(r"^[а-яё]+(?:-[а-яё]+)*$")
ALPHABET = "абвгдеёжзийклмнопрстуфхцчшщъыьэюя"

# A Hunspell-rejected word is kept when the corpora agree on it this strongly: an equivalent of this
# many sightings in the subtitle corpus (about the 60,000th commonest word) …
EXTRA_MIN_COUNT = 120
# … and it is not one edit away from an accepted word this many times as common.
SLIP_RATIO = 20
# An abbreviation may be this many times as common as news and the web make it, and is never pushed
# below this fraction of what the subtitles made it.
ABBREVIATION_RATIO = 3
ABBREVIATION_FLOOR = 0.02


def cached(path, build):
    if os.path.isfile(path):
        return pickle.load(open(path, "rb"))
    value = build()
    pickle.dump(value, open(path, "wb"))
    return value


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--work", required=True, help="directory holding the downloads, one subdirectory each")
    ap.add_argument("--out", default=os.path.join(HERE, "..", "..", "app", "src", "main", "assets", "ime", "dict"))
    ap.add_argument("--hunspell", default="hunspell")
    ap.add_argument("--words", type=int, default=300_000)
    ap.add_argument("--bigrams", type=int, default=400_000)
    ap.add_argument("--trigrams", type=int, default=250_000)
    ap.add_argument("--skip-ngrams", action="store_true")
    a = ap.parse_args()
    W = a.work
    news_pkg = f"{W}/lz-rus-news/rus_news_2024_1M.tar.gz"
    web_pkg = f"{W}/lz-rus-web/rus-ru_web-public_2019_1M.tar.gz"
    subs = f"{W}/os-ru-mono/ru.txt.gz"

    opus, news, web = cached(f"{W}/ru_counts.pkl", lambda: (
        opus_freq(f"{W}/opus-ru/ru.freq.gz"), leipzig_words(news_pkg), leipzig_words(web_pkg)))
    opus_total = sum(opus.values())
    share = merge_weighted([(opus, 0.6), (news, 0.15), (web, 0.25)])
    cand = sorted((w for w in share if RU.match(w)), key=lambda w: (-share[w], w))[:1_500_000]
    log(f"{len(cand)} candidate forms")

    def check():
        dic = f"{W}/hunspell-ru/index"
        return (hunspell_rejected(a.hunspell, dic, cand),
                hunspell_rejected(a.hunspell, dic, [w[:1].upper() + w[1:] for w in cand]))
    bad_low, bad_cap = cached(f"{W}/ru_hunspell.pkl", check)

    spelling = {}
    for w in cand:
        if w not in bad_low:
            spelling[w] = w
        elif w[:1].upper() + w[1:] not in bad_cap:
            spelling[w] = w[:1].upper() + w[1:]
    log(f"hunspell accepts {len(spelling)}")

    # The words Hunspell rejects. Two corpora must know the word — a subtitle artefact (теб, орошо)
    # lives in one — and its combined share must be worth EXTRA_MIN_COUNT subtitle sightings.
    extra_file = [l.strip() for l in open(os.path.join(HERE, "ru_extra.txt"), encoding="utf-8")
                  if l.strip() and not l.startswith("#")]
    listed = {w.lower(): w for w in extra_file}
    pool = [w for w in cand if w not in spelling and len(w) > 1
            and share[w] * opus_total >= EXTRA_MIN_COUNT
            and ((w in opus) + (news.get(w, 0) >= 3) + (web.get(w, 0) >= 3)) >= 2]
    wanted = set(pool) | set(listed)
    forms = cached(f"{W}/ru_forms.pkl", lambda: mid_sentence_forms(
        (s for src in (leipzig_sentences(news_pkg), leipzig_sentences(web_pkg), gz_lines(subs, 6))
         for s in src), wanted))
    added = slips = unsure = 0
    for w in pool:
        if w in listed:
            continue
        form = corpus_form(w, forms.get(w))
        if form is None:
            unsure += 1
            continue
        # A lowercase word one edit from a far commoner one is that word mistyped. Names are spared:
        # Дэн is not a slip of день.
        if form == w and any(share.get(e, 0) >= SLIP_RATIO * share[w] and e in spelling
                             for e in edits1(w, ALPHABET)):
            slips += 1
            continue
        spelling[w] = form
        added += 1
    # An abbreviation's three capitals are not a drawn-out vowel.
    stammers = [w for w in spelling if w not in listed and not spelling[w].isupper() and is_stammer(w, share)]
    for w in stammers:
        del spelling[w]
    # Six tenths of the text is film dialogue, where a line is headed by who says it: МЕ and КТ came
    # out as common as мне and кто. An abbreviation is held to ABBREVIATION_RATIO times what news and
    # the web make of it — which leaves США and ФБР about where they were.
    elsewhere = merge_weighted([(news, 0.375), (web, 0.625)])
    damped = 0
    for w, form in spelling.items():
        if len(form) > 1 and form.isupper() and w not in listed:
            limit = max(ABBREVIATION_RATIO * elsewhere.get(w, 0.0), ABBREVIATION_FLOOR * share[w])
            if limit < share[w]:
                share[w] = limit
                damped += 1
    log(f"{len(stammers)} stammers dropped, {damped} abbreviations damped")
    floor = sorted(share[w] for w in spelling)[max(0, len(spelling) - a.words)]
    for low, form in listed.items():
        spelling[low] = form
        share.setdefault(low, floor)
    log(f"beyond hunspell: {added} from the corpora ({slips} dropped as slips, {unsure} of unsettled "
        f"casing), {len(listed)} listed")

    ranked = sorted(spelling, key=lambda w: (-share[w], w))
    ranked = ranked[:a.words] + [w for w in ranked[a.words:] if w in listed]
    data = scale([(spelling[w], share[w]) for w in ranked])
    n, size, sha = write_json(data, os.path.join(a.out, "ru.json"))
    log(f"ru.json: {n} words, {size} bytes, sha256 {sha}")

    if a.skip_ngrams:
        return
    vocab = set(ranked)
    runs = f"{W}/ru.runs"
    if not os.path.isfile(runs):
        lines = (s for src in (leipzig_sentences(news_pkg), leipzig_sentences(web_pkg), gz_lines(subs, 2))
                 for s in src)
        log(f"{write_runs(lines, vocab, runs)} runs")
    bi, tri = count_ngrams(runs, a.bigrams, a.trigrams)
    for kind, counts, top in (("bigrams", bi, a.bigrams), ("trigrams", tri, a.trigrams)):
        size, entries, sha = write_table(counts, top, os.path.join(a.out, f"ru_{kind}.txt"))
        log(f"ru_{kind}.txt: {entries} entries, {size} bytes, sha256 {sha}")


if __name__ == "__main__":
    main()
