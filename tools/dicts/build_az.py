#!/usr/bin/env python3
"""
Build the bundled Azerbaijani word list and context tables: az.json, az_bigrams.txt, az_trigrams.txt.

    python3 -I tools/dicts/build_az.py --work <dir with the downloads> [--out app/src/main/assets/ime/dict]

Azerbaijani (Latin script) has no downloadable list: generate_all.py leaves it out for want of a
frequency list, and without a list the keyboard offers no suggestions, no autocorrect and no glide
typing for the language at all.

Sources (see README.md for the downloads and their licences):
  * Leipzig `aze_newscrawl_2013_1M` — a million sentences of news; weight 0.4
  * Leipzig `aze_wikipedia_2021_1M` — a million sentences of Wikipedia; weight 0.2
  * OPUS OpenSubtitles v2024, `mono/az.txt.gz` — the only conversational text there is, and small:
    about 100,000 usable lines; weight 0.4, so that mən, sən and hə are not ranked the way a
    newspaper uses them. A good part of that file is unusable and is filtered out by [subtitle_lines]:
    South Azerbaijani in Arabic script, and files whose ə was lost to a wrong encoding (`vergil?rin`).

There is no Hunspell dictionary for Azerbaijani under a licence that could be used, so what counts as a
word is decided by the corpora alone: written in the Azerbaijani alphabet, seen in two of the three
sources or often in one, and with a casing the corpora agree on mid-sentence. That keeps names
(Bakı, İlham) with their capital and drops most one-off typos; it cannot drop a misspelling the
newspapers themselves make often.

Lowercasing follows the Azerbaijani alphabet — I is the capital of ı and İ of i — as the app does for
this language (DictFold.foldKey).
"""
import argparse, os, pickle, re, sys

# `python3 -I` leaves the script's own directory off the path, on purpose; name it explicitly.
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from collections import Counter

from common import (EDGE_PUNCT, corpus_form, count_ngrams, edits1, gz_lines, is_stammer, is_word, leipzig_sentences,
                    leipzig_words, log, merge_weighted, mid_sentence_forms, scale, write_json, write_runs,
                    write_table)

HERE = os.path.dirname(os.path.abspath(__file__))
ALPHABET = "abcçdeəfgğhxıijkqlmnoöprsştuüvyz"
AZ = re.compile(rf"^[{ALPHABET}]+(?:-[{ALPHABET}]+)*$")
ARABIC = re.compile(r"[\u0600-\u06FF]")
# What a lost ə leaves behind: a question mark with a letter right before it and text going on after.
BROKEN = re.compile(r"\w\?\s*[a-zçğıöşü]|\w\?\w")

# A spelling typed on a keyboard without the Azerbaijani letters (men, gelirem, muharibesi) is in every
# corpus. It is dropped when the same word with its letters is this many times as common — which
# leaves the pairs that are two words (on and ön, ac and aç), because both of those are common.
TWIN_RATIO = 16
BARE = str.maketrans("əıöüşçğ", "eiouscg")

# How far the evidence of a subtitle line's file reaches, in lines. The mono file has no file
# boundaries; a line is trusted when a line with an ə is this close and no damaged one is.
NEIGHBOURHOOD = 40


def az_lower(s: str) -> str:
    return s.replace("İ", "i").replace("I", "ı").lower()


def subtitle_lines(path: str) -> list:
    lines = list(gz_lines(path))
    good = [i for i, l in enumerate(lines) if "ə" in l]
    bad = [i for i, l in enumerate(lines) if ARABIC.search(l) or BROKEN.search(l)]
    import bisect

    def near(index, i):
        at = bisect.bisect_left(index, i - NEIGHBOURHOOD)
        return at < len(index) and index[at] <= i + NEIGHBOURHOOD
    kept = [l for i, l in enumerate(lines) if near(good, i) and not near(bad, i)]
    log(f"subtitles: {len(kept)} of {len(lines)} lines kept")
    return kept


def count_words(lines) -> Counter:
    out = Counter()
    for text in lines:
        for raw in text.split():
            tok = az_lower(raw.strip(EDGE_PUNCT))
            if is_word(tok):
                out[tok] += 1
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--work", required=True, help="directory holding the downloads, one subdirectory each")
    ap.add_argument("--out", default=os.path.join(HERE, "..", "..", "app", "src", "main", "assets", "ime", "dict"))
    ap.add_argument("--words", type=int, default=200_000)
    ap.add_argument("--bigrams", type=int, default=300_000)
    ap.add_argument("--trigrams", type=int, default=150_000)
    a = ap.parse_args()
    W = a.work
    news_pkg = f"{W}/lz-aze-news/aze_newscrawl_2013_1M.tar.gz"
    wiki_pkg = f"{W}/lz-aze-wiki/aze_wikipedia_2021_1M.tar.gz"

    subs_lines = subtitle_lines(f"{W}/os-az-mono/az.txt.gz")
    cache = f"{W}/az_counts.pkl"
    if os.path.isfile(cache):
        news, wiki = pickle.load(open(cache, "rb"))
    else:
        news, wiki = leipzig_words(news_pkg, az_lower), leipzig_words(wiki_pkg, az_lower)
        pickle.dump((news, wiki), open(cache, "wb"))
    subs = count_words(subs_lines)
    log(f"tokens: news {sum(news.values())}, wiki {sum(wiki.values())}, subtitles {sum(subs.values())}")
    share = merge_weighted([(news, 0.4), (wiki, 0.2), (subs, 0.4)])

    def seen(w):
        return news.get(w, 0) + wiki.get(w, 0) + subs.get(w, 0)
    cand = [w for w in share if AZ.match(w) and (len(w) > 1 or w in "oə")
            and (((w in news) + (w in wiki) + (w in subs)) >= 2 or seen(w) >= 8)]
    cand.sort(key=lambda w: (-share[w], w))
    log(f"{len(cand)} candidate forms")

    wanted = set(cand)
    fcache = f"{W}/az_forms.pkl"
    if os.path.isfile(fcache):
        forms = pickle.load(open(fcache, "rb"))
    else:
        forms = mid_sentence_forms(
            (s for src in (leipzig_sentences(news_pkg), leipzig_sentences(wiki_pkg), subs_lines) for s in src),
            wanted, az_lower)
        pickle.dump(forms, open(fcache, "wb"))

    best_twin: dict = {}
    for w in cand:
        key = w.translate(BARE)
        if share[w] > share.get(best_twin.get(key), 0):
            best_twin[key] = w
    spelling = {}
    unsure = slips = bare = 0
    known = set()
    for w in cand:
        if is_stammer(w, share):
            continue
        if share[best_twin[w.translate(BARE)]] >= TWIN_RATIO * share[w]:
            bare += 1
            continue
        form = corpus_form(w, forms.get(w), az_lower, minimum=3)
        if form is None:
            unsure += 1
            continue
        # A rare lowercase word one edit from a word hundreds of times as common is that word mistyped.
        if form == w and seen(w) < 12 and any(e in known and share[e] >= 300 * share[w]
                                              for e in edits1(w, ALPHABET)):
            slips += 1
            continue
        spelling[w] = form
        known.add(w)
        if len(spelling) >= a.words:
            break
    log(f"{len(spelling)} words kept ("
        f"{unsure} of unsettled casing, {slips} dropped as slips, "
        f"{bare} as spellings without the Azerbaijani letters)")
    ranked = list(spelling)
    data = scale([(spelling[w], share[w]) for w in ranked])
    n, size, sha = write_json(data, os.path.join(a.out, "az.json"))
    log(f"az.json: {n} words, {size} bytes, sha256 {sha}")

    vocab = set(ranked)
    runs = f"{W}/az.runs"
    lines = (s for src in (leipzig_sentences(news_pkg), leipzig_sentences(wiki_pkg), subs_lines, subs_lines)
             for s in src)
    log(f"{write_runs(lines, vocab, runs, az_lower)} runs")
    bi, tri = count_ngrams(runs, a.bigrams, a.trigrams)
    for kind, counts, top in (("bigrams", bi, a.bigrams), ("trigrams", tri, a.trigrams)):
        size, entries, sha = write_table(counts, top, os.path.join(a.out, f"az_{kind}.txt"))
        log(f"az_{kind}.txt: {entries} entries, {size} bytes, sha256 {sha}")


if __name__ == "__main__":
    main()
