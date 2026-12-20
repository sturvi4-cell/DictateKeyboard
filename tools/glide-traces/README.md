# Glide traces

The keyboard keeps every swipe that wrote a word, together with what became of that word, so that a
better recogniser can be trained later on one person's own hand. This directory describes what is
kept, how to get it off the phone, and has a small script that reads it.

## What is kept, and what is not

A swipe is written down once, at the moment it is known what became of its word:

| `out`      | what happened                                                              | `meant` |
|------------|----------------------------------------------------------------------------|---------|
| `kept`     | the word was left standing                                                 | –       |
| `picked`   | another word was tapped in the suggestion strip over it                    | that word |
| `reswiped` | it was deleted whole and swiped again within 5 s; that attempt stood (or was itself put right) | the word that stood |
| `retyped`  | it was deleted whole and typed out instead within 15 s                     | the typed word |
| `deleted`  | it was deleted whole and nothing took its place, or the same word again    | –       |
| `edited`   | it was changed by hand, a character at a time — into what is not known     | –       |

Nothing is kept

- in a password field, in incognito mode, or in a field that asks for no suggestions;
- while "Learn words as you type" is off, or "Keep my swipes for training" is off
  (Settings → Dictionary);
- of anything that is not a word: the words in front (`prev`), the candidates and `meant` are left
  out when they contain digits or symbols, and a swipe whose own word is not one is not kept at all.

All of that is decided in one place, `LearningGate`, the same one the learned words go through.

**Nothing is ever deleted automatically.** There is no limit and no rotation. The only thing that
removes swipes is "Delete collected swipes" (Settings → Dictionary → Collected swipes, and on the
Learned words screen), which asks first and also removes the exported files. "Forget everything" on
the Learned words screen forgets what the keyboard *learned* from swipes and leaves the swipes
themselves alone, and says so. Nothing is sent over the network, and neither the database nor the
exports are part of Android's cloud backup or device transfer.

## Where it is

- On the phone, in the app's private storage and nowhere else: the database `dictate_glide_traces`
  (one squeezed line per swipe, about 0.3–0.5 KB; 1,000 swipes a day is some 10–15 MB a month).
- An export, when one is asked for:
  `Android/data/net.devemperor.dictate/files/glide-traces/traces-<first id>-<last id>.jsonl.gz`.
  It holds only the swipes that no earlier export held, so the files never overlap; put side by
  side they are the whole history. The swipes stay in the database as well.

An export is **only** written on request — never by itself:

- from Settings → Dictionary → Collected swipes → Export new;
- from a computer, without touching the phone (below).

An exported file is a copy outside the app's private storage, so it should not lie there longer than
it takes to fetch it: pull, then delete (step 3 below, or "Delete exported files" in the same
dialog). Deleting the files does not make the swipes export again — the next export starts after
the last one.

**Uninstalling the app deletes both the database and the exports.** Updating it in place
(`adb install -r`) keeps both. Export and pull before anything that might uninstall.

## Getting it off the phone

```sh
# 1. Write everything not exported yet into a new file. Prints the number of swipes (result) and the file (data).
adb shell am broadcast --user 0 \
    -n net.devemperor.dictate/dev.patrickgold.florisboard.ime.text.gestures.GlideTraceExportReceiver

# 2. Copy the files to the computer.
adb pull /sdcard/Android/data/net.devemperor.dictate/files/glide-traces ./glide-traces

# 3. Remove the copied files from the phone; the swipes stay in the keyboard's database.
#    Prints the number of files removed (result).
adb shell am broadcast --user 0 \
    -n net.devemperor.dictate/dev.patrickgold.florisboard.ime.text.gestures.GlideTraceExportReceiver \
    -a net.devemperor.dictate.DELETE_EXPORTED_GLIDE_TRACES
```

Both broadcasts are accepted only from a sender holding `android.permission.DUMP`, which the adb
shell has and an installed app cannot get. `result=0, data="nothing new to export"` means every
swipe is already in a file. A debug build is `net.devemperor.dictate.debug` in all three commands.

## Format

Gzipped JSON lines, UTF-8. Two kinds of line.

A **board** — the keyboard swipes were made on — comes first in every file, once per keyboard:

```json
{"type":"board","board":1,"layout":"9c2f41aa","keys":[[1081,0.54,0.5,1.0,1.0], ...]}
```

- `board` — the number swipes refer to.
- `layout` — names the arrangement of the letters; the same in portrait and landscape.
- `keys` — `[code point, centre x, centre y, width, height]` per key, in **key units**: x and widths
  in widths of a letter key, y and heights in its heights. A different keyboard height or
  orientation is a different board with the same `layout`.

A **swipe**:

```json
{"id":4711,"type":"swipe","v":1,"t":1766236800,"lang":"ru","board":1,"kw":98.2,"kh":131.0,
 "x":[212,14,15,...],"y":[96,0,-1,...],"ms":[0,9,8,...],
 "prev":["как","у"],
 "cands":[{"w":"тебя","s":-0.41,"sh":0.52,"lo":0.61,"en":0.18,"f":214.0,"a1":37,"a2":5,"u":12.4,"fo":3,"co":0.0}, ...],
 "word":"тебя","out":"kept"}
```

| field | meaning |
|-------|---------|
| `id` | row number; never reused, also after "Delete all" |
| `v` | format version, 1 |
| `t` | when the verdict fell, epoch seconds |
| `lang` | language of the keyboard |
| `board` | the board line this was swiped on |
| `kw`, `kh` | size of a letter key in pixels at the time |
| `x`, `y` | the finger's path in 1/64 of a key unit, **delta-coded**: the first number is the position, each next one the step from the point before (`numpy.cumsum(x) / 64`). The path is thinned the way the classifier sees it: a point is kept once the finger is a quarter of a key from the last kept one, so the very end of a swipe can be up to that much short |
| `ms` | milliseconds, delta-coded the same way; the first is 0 |
| `prev` | up to two words in front of the swiped word, nearest last; empty at the start of a sentence |
| `cands` | the classifier's candidates, likeliest first, at most 8 |
| `word` | the word the swipe wrote (the first candidate, with the case the keyboard gave it) |
| `out`, `meant` | see the table at the top; `meant` is absent when not known |

A candidate:

| field | meaning |
|-------|---------|
| `w` | the word |
| `s` | total score in nats, higher is likelier — what the candidates are ordered by |
| `sh` | shape distance between the swipe and the word's path, in standard deviations |
| `lo` | location distance, in standard deviations |
| `en` | squared distance of the swipe's two ends from the word's, in key widths, summed |
| `f` | the word's dictionary frequency, 0–255 |
| `a1`, `a2` | times the word follows the previous word / the previous two words in the bundled context tables |
| `u` | this user's uses of the word (decayed count) |
| `fo` | times this user wrote the word after the previous word |
| `co` | strength of this user's earlier corrections *into* this word from another candidate, 0–1 |

`s = -0.5·(sh² + lo² + en/σ²) + 0.07·ln(e^((f-128)·11/127) + 300·a1 + 900·a2 + 30·min(u,40) + 1500·min(fo,12)) + 0.8·min(co,1)`
at the time of writing; the weights live in `StatisticalGlideTypingClassifier.Model`. The parts are
stored so that the weights can be refitted without the classifier.

The label for training is `meant` when present, otherwise `word` when `out` is `kept`. `deleted` and
`edited` say the word was wrong without saying what was right.

## Reading it

```sh
python3 tools/glide-traces/stats.py ./glide-traces            # a directory of exports, or files
```

prints how many swipes there are, what became of them, the classifier's accuracy on the swipes whose
intended word is known, and the commonest confusions. `load()` in the same file returns the boards and
the swipes with paths decoded, for use from a notebook. No dependencies beyond the standard library.

## How much is enough

Rough guide, from what each use needs: a few thousand swipes to refit the weights above (a handful of
numbers); 10–20 thousand, with a few hundred corrections among them, for a small model that reorders
the candidates; more for anything that replaces the shape matching itself.
