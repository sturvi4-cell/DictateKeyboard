# Bundled dictionaries: Russian and Azerbaijani

`build_ru.py` and `build_az.py` write the word lists and context tables that ship inside the APK of this
personal build, into `app/src/main/assets/ime/dict/`:

| File | Entries | Bytes |
|---|---|---|
| `ru.json` | 300,017 word forms | 7,684,908 |
| `ru_bigrams.txt` | 400,000 pairs (seen ≥ 22 times) | 10,586,874 |
| `ru_trigrams.txt` | 250,000 triples (seen ≥ 21 times) | 7,761,696 |
| `az.json` | 180,331 word forms | 3,243,225 |
| `az_bigrams.txt` | 300,000 pairs | 5,934,827 |
| `az_trigrams.txt` | 150,000 triples | 3,852,108 |

The downloadable Russian list (`tools/glide-dict`, the upstream pipeline) has 82,188 word forms and
150,000 / 100,000 context rows; Azerbaijani has none. The formats are the upstream ones, and the stored
frequencies stay on the upstream scale — 128..255 over the commonest 82,000 words — with the rarer words
continuing below 128 (`common.scale`).

## Running

Downloads are untrusted data: one empty directory per download, outside the repository, and Python
started with `-I` so nothing in them can be imported.

```sh
W=/some/scratch/dir
get() { mkdir -p "$W/$1" && (cd "$W/$1" && curl -sSLO "$2"); }
OPUS=https://object.pouta.csc.fi/OPUS-OpenSubtitles
LEIPZIG=https://downloads.wortschatz-leipzig.de/corpora
RAW=https://raw.githubusercontent.com/wooorm/dictionaries/main/dictionaries/ru
get opus-ru     $OPUS/v2018/freq/ru.freq.gz
get os-ru-mono  $OPUS/v2018/mono/ru.txt.gz          # 655 MB
get os-az-mono  $OPUS/v2024/mono/az.txt.gz
get lz-rus-news $LEIPZIG/rus_news_2024_1M.tar.gz
get lz-rus-web  $LEIPZIG/rus-ru_web-public_2019_1M.tar.gz
get lz-aze-news $LEIPZIG/aze_newscrawl_2013_1M.tar.gz
get lz-aze-wiki $LEIPZIG/aze_wikipedia_2021_1M.tar.gz
get hunspell-ru $RAW/index.dic && get hunspell-ru $RAW/index.aff

python3 -I tools/dicts/build_ru.py --work "$W"      # needs the `hunspell` binary; --hunspell PATH
python3 -I tools/dicts/build_az.py --work "$W"
```

Russian takes about ten minutes and 6 GB of memory (the context tables are counted from 14 million
subtitle lines and two million sentences), Azerbaijani two minutes. Intermediate results are cached in
`$W` as `*.pkl` and `*.runs`; delete them after changing a rule.

## The typing samples

`make_eval.py` writes `app/src/test/resources/typing-eval/<lang>.txt`, the running text the glide and
autocorrect stands (`GlideEvalTest`, `AutocorrectEvalTest`) are measured on: 4,000 words per language,
each with the two words before it, from text the dictionaries were **not** built from — the odd lines of
the Russian subtitles (the build counts the even ones), and two further Leipzig packages:

```sh
get eval-aze_news_2020_30K $LEIPZIG/aze_news_2020_30K.tar.gz
get eval-eng_news_2020_30K $LEIPZIG/eng_news_2020_30K.tar.gz
python3 -I tools/dicts/make_eval.py --work "$W"
```

## Sources and licences

Each list is a set of words with a frequency rank, and each table a set of word sequences with a count —
aggregate data; no source text is redistributed.

- **OPUS OpenSubtitles** (<https://opus.nlpl.eu/OpenSubtitles.php>, from <https://www.opensubtitles.org>):
  the v2018 Russian frequency list and monolingual text, the v2024 Azerbaijani monolingual text.
  P. Lison & J. Tiedemann, *OpenSubtitles2016: Extracting Large Parallel Corpora from Movie and TV
  Subtitles* (LREC 2016); J. Tiedemann, *Parallel Data, Tools and Interfaces in OPUS* (LREC 2012). Freely
  available for use, with the request to cite and link the source.
- **Leipzig Corpora Collection** (<https://wortschatz-leipzig.de>), **CC BY** — © Universität Leipzig /
  Sächsische Akademie der Wissenschaften / InfAI; D. Goldhahn, T. Eckart & U. Quasthoff, *Building Large
  Monolingual Dictionaries at the Leipzig Corpora Collection: From 100 to 200 Languages* (LREC 2012).
  Packages: `rus_news_2024_1M`, `rus-ru_web-public_2019_1M`, `aze_newscrawl_2013_1M`,
  `aze_wikipedia_2021_1M`.
- **Russian Hunspell dictionary** (`wooorm/dictionaries`, `ru`; © 1997–2008 Alexander I. Lebedev,
  BSD-style licence) — consulted at build time only, to decide which forms are words and which take a
  capital. Its word list is not redistributed.
- `ru_extra.txt` — colloquial spellings, written for this repository.

Azerbaijani has no Hunspell dictionary under a usable licence, so its list is filtered by the corpora
alone (see `build_az.py`); misspellings the newspapers make often are in it.
