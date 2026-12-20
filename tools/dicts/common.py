#!/usr/bin/env python3
"""
Shared pieces of the bundled-dictionary builders (build_ru.py, build_az.py).

These build the word lists and context tables that ship inside the APK for the personal build — Russian
at several times the size of the downloadable list, and Azerbaijani, which has no downloadable list at
all. They sit beside tools/glide-dict rather than inside it because that pipeline is the upstream
author's and publishes to his GitHub release; what a word is, how a run of words ends and how a table is
written are imported from there (wordfilter.py, ngramcount.py), so the two can never disagree.

Every corpus is read from a path given on the command line and never executed or imported: run these
with `python3 -I` and keep the downloads in a directory of their own (see README.md).
"""
import gzip, hashlib, heapq, io, json, math, os, re, subprocess, sys, tarfile, zlib
from collections import Counter
from multiprocessing import Pool

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.join(os.path.dirname(HERE), "glide-dict"))
from ngramcount import EDGE_PUNCT, write_table  # noqa: E402
from wordfilter import is_word  # noqa: E402

# How many entries the upstream lists scale their 128..255 over: generate_all.py keeps the top 100,000
# of a frequency list and Hunspell leaves roughly this many (Russian: 82,188). The app's thresholds —
# AutoCommitGate.MIN_FREQ, WordLearningGate.NEAR_MISS_MIN_FREQ, the learned-word ranks — are all
# calibrated on that scale, so a longer list must not move it.
SCALE_ANCHOR_RANK = 82_000

# Lowest value a word may be stored with. The rarer two thirds of a long list fall below 128; the
# corrector's prior treats everything under 128 alike (TouchScoring.lmPrior), the glide classifier
# does not.
SCALE_FLOOR = 96


def log(msg: str):
    sys.stderr.write(msg + "\n")
    sys.stderr.flush()


# ── reading corpora ─────────────────────────────────────────────────────────────────────────────────

def opus_freq(path: str, lower=str.lower) -> Counter:
    """word → count from an OPUS `<lang>.freq.gz` (count, whitespace, token per line), lowercased."""
    out = Counter()
    with gzip.open(path, "rt", encoding="utf-8", errors="replace") as f:
        for line in f:
            parts = line.split(None, 1)
            if len(parts) != 2 or not parts[0].isdigit():
                continue
            word = lower(parts[1].strip().strip(EDGE_PUNCT))
            if is_word(word):
                out[word] += int(parts[0])
    return out


def _tar_member(path: str, suffix: str):
    tar = tarfile.open(path, mode="r:gz")
    name = next((m for m in tar.getnames() if m.endswith(suffix)), None)
    if name is None:
        sys.exit(f"error: no {suffix} in {path}")
    return io.TextIOWrapper(tar.extractfile(name), encoding="utf-8", errors="replace")


def leipzig_words(path: str, lower=str.lower) -> Counter:
    """word → count from a Leipzig package's `*-words.txt` (id ⇥ word ⇥ count), lowercased."""
    out = Counter()
    for line in _tar_member(path, "-words.txt"):
        parts = line.rstrip("\n").split("\t")
        if len(parts) < 3 or not parts[2].isdigit():
            continue
        word = lower(parts[1].strip())
        if is_word(word):
            out[word] += int(parts[2])
    return out


def leipzig_sentences(path: str):
    """The sentences of a Leipzig package, one string each."""
    for line in _tar_member(path, "-sentences.txt"):
        sid, tab, text = line.partition("\t")
        if tab and sid.isdigit():
            yield text.rstrip("\n")


def gz_lines(path: str, every: int = 1):
    """The lines of a gzipped text file (an OPUS `mono/<lang>.txt.gz`); every [every]-th one."""
    with gzip.open(path, "rt", encoding="utf-8", errors="replace") as f:
        for i, line in enumerate(f):
            if i % every == 0:
                yield line.rstrip("\n")


def shares(counts: Counter) -> dict:
    total = sum(counts.values()) or 1
    return {w: c / total for w, c in counts.items()}


def merge_weighted(sources: list) -> dict:
    """Combine `(word→count, weight)` sources into word → share. Counts from corpora of different sizes
    are not comparable, so each becomes a relative frequency first; the weights say how much each
    register should count for somebody typing messages on a phone."""
    out: dict = {}
    wsum = sum(w for _, w in sources)
    for counts, weight in sources:
        for word, share in shares(counts).items():
            out[word] = out.get(word, 0.0) + share * weight / wsum
    return out


# ── Hunspell (build-time oracle only) ───────────────────────────────────────────────────────────────

def hunspell_rejected(hunspell: str, dic_base: str, words: list) -> set:
    """The subset of [words] the dictionary at `<dic_base>.dic/.aff` rejects."""
    bad = set()
    for i in range(0, len(words), 200_000):
        proc = subprocess.run([hunspell, "-l", "-d", dic_base, "-i", "utf-8"],
                              input="\n".join(words[i:i + 200_000]) + "\n",
                              capture_output=True, text=True)
        if proc.returncode != 0:
            sys.exit(f"hunspell failed: {proc.stderr[:500]}")
        bad.update(w for w in proc.stdout.split("\n") if w)
    return bad


# ── scaling and writing the word list ───────────────────────────────────────────────────────────────

def scale(ranked: list) -> dict:
    """`[(spelling, share), …]`, most frequent first → spelling → stored frequency.

    The upstream scale is linear in log frequency between the commonest word (255) and the rarest of
    about 82,000 (128). The same line is used here and simply continued below 128 for the words past
    that rank, so every word both lists share keeps the value the app's thresholds were tuned on.
    """
    hi = math.log(ranked[0][1])
    lo = math.log(ranked[min(SCALE_ANCHOR_RANK, len(ranked)) - 1][1])
    span = (hi - lo) or 1.0
    out = {}
    for form, share in ranked:
        v = 128 + round(127 * (math.log(share) - lo) / span)
        v = max(SCALE_FLOOR, min(255, v))
        if v > out.get(form, 0):
            out[form] = v
    return out


def write_json(data: dict, path: str) -> tuple:
    os.makedirs(os.path.dirname(path) or ".", exist_ok=True)
    with open(path, "w", encoding="utf-8") as f:
        json.dump(data, f, ensure_ascii=False, separators=(",", ":"))
    blob = open(path, "rb").read()
    return len(data), len(blob), hashlib.sha256(blob).hexdigest()


# ── word runs and n-grams ───────────────────────────────────────────────────────────────────────────

_vocab = None
_lower = str.lower


def _init_worker(vocab, lower):
    global _vocab, _lower
    _vocab, _lower = vocab, lower


def _runs_of(lines: list) -> str:
    """Word runs of a batch of sentences, one run per line — ngramcount.windows, with one difference:
    a token outside the dictionary ends the run as punctuation does. The app can only ever look a
    table up by words it knows, and a row with a word it does not know is a row nobody can reach."""
    out = []
    for text in lines:
        run = []
        for raw in text.split():
            tok = _lower(raw.strip(EDGE_PUNCT))
            if tok in _vocab:
                run.append(tok)
            else:
                if len(run) >= 2:
                    out.append(" ".join(run))
                run = []
        if len(run) >= 2:
            out.append(" ".join(run))
    return "\n".join(out) + "\n" if out else ""


def _batches(lines, size=50_000):
    batch = []
    for line in lines:
        batch.append(line)
        if len(batch) >= size:
            yield batch
            batch = []
    if batch:
        yield batch


def write_runs(lines, vocab: set, path: str, lower=str.lower, procs: int = 12) -> int:
    """Tokenise [lines] into the runs file at [path]. Returns the number of runs."""
    n = 0
    with Pool(procs, _init_worker, (vocab, lower)) as pool, open(path, "w", encoding="utf-8") as f:
        for chunk in pool.imap(_runs_of, _batches(lines), chunksize=1):
            f.write(chunk)
            n += chunk.count("\n")
    return n


SHARDS = 16


def _count_shard(args):
    path, shard, keep_bi, keep_tri, weight_of = args
    bi, tri = Counter(), Counter()
    crc = zlib.crc32
    with open(path, encoding="utf-8") as f:
        for line in f:
            run = line.split()
            for i in range(1, len(run)):
                k = run[i - 1] + " " + run[i]
                if crc(k.encode()) % SHARDS == shard:
                    bi[k] += 1
                if i >= 2:
                    k = run[i - 2] + " " + k
                    if crc(k.encode()) % SHARDS == shard:
                        tri[k] += 1
    return (heapq.nlargest(keep_bi, bi.items(), key=lambda kv: kv[1]),
            heapq.nlargest(keep_tri, tri.items(), key=lambda kv: kv[1]))


def count_ngrams(path: str, keep_bi: int, keep_tri: int, procs: int = 6) -> tuple:
    """Exact bigram and trigram counts over a runs file, as ngramcount.count_ngrams does it — the
    n-grams are split into shards by hash and each shard is counted whole, so nothing is ever dropped
    part-way through the corpus — but with the shards in parallel and a hash that is the same in
    every process."""
    bi, tri = {}, {}
    with Pool(procs) as pool:
        jobs = [(path, s, keep_bi, keep_tri, None) for s in range(SHARDS)]
        for i, (b, t) in enumerate(pool.imap_unordered(_count_shard, jobs)):
            bi.update(b)
            tri.update(t)
            log(f"  shard {i + 1}/{SHARDS}")
    return bi, tri


# ── casing and the words Hunspell does not know ─────────────────────────────────────────────────────

def mid_sentence_forms(lines, wanted: set, lower=str.lower) -> dict:
    """lowercase word → Counter(spelling), counted only where no sentence starts (generate.py's
    load_mid_sentence_forms, for any iterable of sentences and only the words in [wanted])."""
    forms: dict = {}
    for text in lines:
        start = True
        for raw in text.split():
            tok = raw.strip(EDGE_PUNCT)
            if tok and not start:
                low = lower(tok)
                if low in wanted:
                    forms.setdefault(low, Counter())[tok] += 1
            start = raw.rstrip("\"'”’)»").endswith((".", "!", "?", ":")) or (start and not tok)
    return forms


def corpus_form(word: str, counts: Counter, lower=str.lower, share: float = 0.6, minimum: int = 5):
    """How the corpus writes [word] mid-sentence: itself, with a capital (a name), or all in capitals
    (an abbreviation) — whichever it does [share] of the time on [minimum] sightings; None when the
    corpus has not seen it often enough to say."""
    total = sum(counts.values()) if counts else 0
    if total < minimum:
        return None
    by_shape = Counter()
    for form, c in counts.items():
        if form == word:
            by_shape["lower"] += c
        elif form == form.upper() and len(form) > 1:
            by_shape["upper"] += c
        elif lower(form[1:]) == form[1:]:
            by_shape["title"] += c
    shape, c = by_shape.most_common(1)[0] if by_shape else (None, 0)
    if c < share * total:
        return None
    if shape == "lower":
        return word
    if shape == "upper":
        return max((f for f in counts if f == f.upper()), key=counts.get)
    return max((f for f in counts if f != word and lower(f[1:]) == f[1:]), key=counts.get)


def edits1(word: str, alphabet: str) -> set:
    splits = [(word[:i], word[i:]) for i in range(len(word) + 1)]
    out = {a + b[1:] for a, b in splits if b}
    out |= {a + b[1] + b[0] + b[2:] for a, b in splits if len(b) > 1}
    out |= {a + c + b[1:] for a, b in splits if b for c in alphabet}
    out |= {a + c + b for a, b in splits for c in alphabet}
    out.discard(word)
    return out


_TRIPLE = re.compile(r"(.)\1\1")
# `по-польски`, `по-походному`: an adverb, not `по-поводу`.
_ADVERB = ("ски", "цки", "ому", "ему", "ьи")


def is_stammer(word: str, share) -> bool:
    """Whether [word] (lower case) is a way of writing how something was *said* rather than a word:
    `нееет`, `в-все`, `о-откуда`, `да-а`, `э-э`, `ни-ког-да`. Subtitles are full of them and a
    spelling dictionary accepts most, since each half is a word. [share] is word → share of the
    corpus; a word that is a far commoner one with hyphens put in is that word, drawn out."""
    if _TRIPLE.search(word):
        return True
    if "-" not in word:
        return False
    parts = word.split("-")
    if share.get(word.replace("-", ""), 0) >= 5 * share.get(word, 0):
        return True
    for a, b in zip(parts, parts[1:]):
        # `в-все`, `по-пожалуйста`; but not `да-да`, and not `во-вторых`.
        if a != b and len(a) <= 3 and b.startswith(a) and not (a == "по" and b.endswith(_ADVERB)):
            return True
    if all(len(part) == 1 for part in parts):
        return len(set(parts)) == 1                 # `э-э`, `а-а-а`; but `г-н`, `д-р`
    return len(parts[-1]) == 1                      # `да-а`, `ну-у`; but `рок-н-ролл`, `т-образный`
