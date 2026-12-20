/*
 * Copyright (C) 2025 The FlorisBoard Contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package dev.patrickgold.florisboard.ime.text.gestures

import android.content.Context
import androidx.collection.LruCache
import androidx.compose.ui.geometry.Offset
import dev.patrickgold.florisboard.ime.core.Subtype
import dev.patrickgold.florisboard.ime.text.keyboard.TextKey
import dev.patrickgold.florisboard.nlpManager
import java.util.*
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Classifies gestures by comparing them with an "ideal gesture".
 *
 * Check out Étienne Desticourt's excellent write up at https://github.com/AnySoftKeyboard/AnySoftKeyboard/pull/1870
 */
class StatisticalGlideTypingClassifier internal constructor(
    private val vocabulary: Vocabulary,
) : GlideTypingClassifier {
    constructor(context: Context) : this(NlpVocabulary(context))

    /**
     * Where the words to match a gesture against come from, and how common each one is. The app asks the
     * NLP manager; a test hands in a fixed dictionary, so the classifier can be measured without a device.
     */
    interface Vocabulary {
        fun words(subtype: Subtype): List<String>
        fun frequency(subtype: Subtype, word: String): Double
    }

    /**
     * What the text before the cursor says about the word being swiped: how often each word was seen
     * right after the last word there, and after the last two. Counts from the language's context
     * tables; zero for a pair the tables do not have. Two of these that are equal answer alike.
     */
    interface FollowCounts {
        fun afterOne(word: String): Long
        fun afterTwo(word: String): Long

        /** Times this user wrote [word] right after the last word there — the pairs the keyboard learned. */
        fun learnedAfterOne(word: String): Int = 0
    }

    @Volatile
    private var followCounts: FollowCounts? = null

    /**
     * Sets what is known about the words before the one being swiped; null when nothing is — the start
     * of a sentence, or a language without context tables. Stays until set again.
     */
    fun setContext(follow: FollowCounts?) {
        if (follow == followCounts) return
        followCounts = follow
        // The cache answers by the shape of the swipe alone.
        lruSuggestionCache.evictAll()
    }

    @Volatile
    private var personal: GlidePersonal? = null

    /**
     * Sets what this user's earlier swipes have taught, as it applies to the swipe being made; null when
     * nothing has been learned or learning is off. Stays until set again.
     */
    fun setPersonal(personal: GlidePersonal?) {
        if (personal == this.personal) return
        this.personal = personal
        lruSuggestionCache.evictAll()
    }

    @Volatile
    private var keyOffsets: GlideKeyOffsets.Applied? = null

    /** Where this user's finger passes each key instead of its centre, in pixels; null when nothing is known. */
    @Volatile
    private var aim: Map<TextKey, FloatArray>? = null

    /**
     * Sets where this user passes the keys ([GlideKeyOffsets]); null for through their centres. Stays
     * until set again, across layouts: it is in key sizes.
     */
    fun setKeyOffsets(offsets: GlideKeyOffsets.Applied?) {
        if (offsets === keyOffsets) return
        keyOffsets = offsets
        aim = aimFor(offsets)
        lruSuggestionCache.evictAll()
    }

    private fun aimFor(offsets: GlideKeyOffsets.Applied?): Map<TextKey, FloatArray>? {
        offsets ?: return null
        val shifts = java.util.IdentityHashMap<TextKey, FloatArray>()
        for (key in keys) {
            val code = key.glideCode()
            val dx = offsets.dx(code) * key.visibleBounds.width
            val dy = offsets.dy(code) * key.visibleBounds.height
            if (dx != 0f || dy != 0f) shifts[key] = floatArrayOf(dx, dy)
        }
        return shifts.takeIf { it.isNotEmpty() }
    }

    /** The keys as they lie now, for what is recorded about a swipe. */
    @Volatile
    var board: GlideBoard? = null
        private set

    /** When each point of the swipe arrived, in milliseconds from its first. */
    private val pointTimes = IntArray(Gesture.MAX_SIZE)
    private var firstPointAt = 0L

    private class NlpVocabulary(context: Context) : Vocabulary {
        private val nlpManager by context.nlpManager()
        override fun words(subtype: Subtype) = nlpManager.getListOfWords(subtype)
        override fun frequency(subtype: Subtype, word: String) = nlpManager.getFrequencyForWord(subtype, word)
    }

    private val gesture = Gesture()
    private var keyMap = GlideKeyMap(emptyList(), Locale.ROOT)
    private var words: List<String> = emptyList()
    private var keys: ArrayList<TextKey> = arrayListOf()
    private lateinit var pruner: Pruner
    private var wordDataSubtype: Subtype? = null
    private var layoutSubtype: Subtype? = null
    private var currentSubtype: Subtype? = null
    val ready: Boolean
        get() = currentSubtype == layoutSubtype && wordDataSubtype == layoutSubtype && wordDataSubtype != null
    private val prunerCache = LruCache<Subtype, Pruner>(PRUNER_CACHE_SIZE)

    /**
     * The minimum distance between points to be added to a gesture.
     */
    private var distanceThresholdSquared = 0

    companion object {
        /**
         * Describes the allowed length variance in a gesture. If a gesture is too long or too short, it is immediately
         * discarded to save cycles.
         */
        private const val PRUNING_LENGTH_THRESHOLD = 8.42

        /**
         * The number of points a gesture is sampled at, i.e. the resolution. 200 until the sampling was
         * made exact ([Gesture.resampleInto]); a path of a dozen straight strokes is described no better
         * by 200 points than by 64, and every candidate word pays for each of them.
         */
        private const val SAMPLING_POINTS: Int = 64

        /**
         * The number of points [SHAPE_STD] was measured over. The shape distance is a sum over the
         * sample points, so it is scaled back to this many whatever [SAMPLING_POINTS] is.
         */
        private const val SHAPE_POINTS = 200f

        /**
         * Standard deviation of the distribution of distances between the shapes of two gestures
         * representing the same word. It's expressed for normalized gestures and is therefore
         * independent of the keyboard or key size.
         */
        private const val SHAPE_STD = 22.08f

        /**
         * Standard deviation of the distribution of distances between the locations of two gestures
         * representing the same word. It's expressed as a factor of key radius as it's applied to
         * un-normalized gestures and is therefore dependent on the size of the keys/keyboard.
         */
        private const val LOCATION_STD = 0.5109f

        /**
         * Standard deviation, in key widths, of how far a swipe starts and ends from the first and last
         * letter of the word it is meant for.
         *
         * The two distances above are averages over the whole path, and an average hardly notices one
         * letter more or less at the end: `был` fitted a swipe of `было` better than `было` did, because
         * the last stroke is one key long and the rest of the path is where it should be. Where the
         * finger was put down and where it was lifted are the two points of a swipe that are aimed.
         */
        internal const val END_STD = 0.7f

        /**
         * This is a very small cache that caches suggestions, so that they aren't recalculated e.g when releasing
         * a pointer when the suggestions were already calculated. Avoids a lot of micro pauses.
         */
        private const val SUGGESTION_CACHE_SIZE = 5

        /**
         * For multiple subtypes, the pruner is cached.
         */
        private const val PRUNER_CACHE_SIZE = 5
    }

    override fun addGesturePoint(position: GlideTypingGesture.Detector.Position) {
        if (!gesture.isEmpty) {
            val dx = gesture.getLastX() - position.x
            val dy = gesture.getLastY() - position.y

            if (dx * dx + dy * dy > distanceThresholdSquared) {
                if (gesture.pointCount < pointTimes.size) {
                    pointTimes[gesture.pointCount] = ((System.nanoTime() - firstPointAt) / 1_000_000L).toInt()
                }
                gesture.addPoint(position.x, position.y)
            }
        } else {
            firstPointAt = System.nanoTime()
            pointTimes[0] = 0
            gesture.addPoint(position.x, position.y)
        }
    }

    override fun setLayout(keyViews: List<TextKey>, subtype: Subtype) {
        setWordData(subtype)
        // stop duplicate calls
        if (layoutSubtype == subtype && keys == keyViews) {
            return
        }

        // if only layout changed but not subtype
        val layoutChanged = layoutSubtype == subtype

        keys.clear()
        keys.addAll(keyViews)
        keyMap = GlideKeyMap(keyViews, subtype.primaryLocale.base)
        board = GlideBoard(keyViews, keyMap)
        aim = aimFor(keyOffsets)
        layoutSubtype = subtype
        distanceThresholdSquared = (keyViews.first().visibleBounds.width / 4).toInt()
        distanceThresholdSquared *= distanceThresholdSquared

        if (
            (wordDataSubtype == layoutSubtype)
            || layoutChanged // should force a re-initialize
        ) {
            initializePruner(layoutChanged)
        }
    }

    override fun setWordData(subtype: Subtype) {
        // stop duplicate calls..
        if (wordDataSubtype == subtype) {
            return
        }

        this.words = vocabulary.words(subtype)

        this.wordDataSubtype = subtype
        if (wordDataSubtype == layoutSubtype) {
            initializePruner(false)
        }
    }

    override fun invalidateWordData(subtype: Subtype) {
        // Nothing built yet: leave it that way. Building here would load the whole dictionary early for a
        // keyboard that may never be opened, and the first real build reads the new words regardless.
        if (wordDataSubtype == null) return
        // The pruner is keyed by subtype and outlives a rebuild, and the suggestion cache answers by gesture
        // shape — both would keep handing out the vocabulary from before the user's edit.
        prunerCache.evictAll()
        lruSuggestionCache.evictAll()
        wordDataSubtype = null
        setWordData(subtype)
    }

    /**
     * Exists because Pruner requires both word data and layout are initialized,
     * however we don't know what order they're initialized in.
     */
    private fun initializePruner(invalidateCache: Boolean) {
        val currentSubtype = this.layoutSubtype!!
        val cached = when {
            invalidateCache -> null
            else -> prunerCache.get(currentSubtype)
        }
        if (cached == null) {
            this.pruner = Pruner(PRUNING_LENGTH_THRESHOLD, this.words, keyMap)
            prunerCache.put(currentSubtype, this.pruner)
        } else {
            this.pruner = cached
        }
        this.currentSubtype = currentSubtype
    }

    override fun initGestureFromPointerData(pointerData: GlideTypingGesture.Detector.PointerData) {
        for (position in pointerData.positions) {
            addGesturePoint(position)
        }
    }

    private val lruSuggestionCache = LruCache<Pair<Gesture, Int>, List<String>>(SUGGESTION_CACHE_SIZE)
    override fun getSuggestions(maxSuggestionCount: Int, gestureCompleted: Boolean): List<String> {
        return when (val cached = lruSuggestionCache.get(Pair(this.gesture, maxSuggestionCount))) {
            null -> {
                val suggestions = unCachedGetSuggestions(maxSuggestionCount)
                lruSuggestionCache.put(Pair(this.gesture.clone(), maxSuggestionCount), suggestions)

                suggestions
            }
            else -> {
                cached
            }
        }
    }

    private fun unCachedGetSuggestions(maxSuggestionCount: Int): List<String> =
        rank(matchCandidates(), maxSuggestionCount, Model.DEFAULT)

    /**
     * The swipe as it stands, with what it could be and why: [getSuggestions] with its working shown.
     * Null before a layout is set.
     */
    fun recognize(maxSuggestionCount: Int): GlideSwipe? {
        val board = board ?: return null
        val model = Model.DEFAULT
        val count = gesture.pointCount
        return GlideSwipe(
            board = board,
            xs = FloatArray(count) { gesture.getX(it) },
            ys = FloatArray(count) { gesture.getY(it) },
            times = pointTimes.copyOf(count),
            candidates = rankMatches(matchCandidates(), maxSuggestionCount, model).map { match ->
                GlideSwipe.Candidate(
                    word = match.word, score = model.score(match),
                    shape = match.shape, location = match.location, ends = match.ends, frequency = match.frequency,
                    afterOne = match.afterOne, afterTwo = match.afterTwo,
                    usage = match.usage, followed = match.followed, corrected = match.corrected,
                )
            },
        )
    }

    /** A word the swipe could be, with how well its path fits — before anything is known about the word. */
    internal class Match(
        val word: String,
        /**
         * How far the swipe is from the word's path, in standard deviations: by shape, with both scaled
         * to the same size, and by where on the keyboard they lie.
         */
        val shape: Float,
        val location: Float,
        /** How far the swipe starts and ends from where the word's path does, in key widths, squared and summed. */
        val ends: Float,
        /** The word's stored frequency, 0..255. */
        val frequency: Float,
        /** Times the word was seen after the previous word, and after the previous two. */
        val afterOne: Long = 0,
        val afterTwo: Long = 0,
        /** Times this user wrote the word and kept it, decayed ([GlidePersonal.usage]). */
        val usage: Float = 0f,
        /** Times this user wrote the word after the one in front ([FollowCounts.learnedAfterOne]). */
        val followed: Int = 0,
    ) {
        /**
         * How sure it is that the user means this word when the swipe also fits another one they have
         * corrected into it before: [GlidePersonal.Correction.strength], summed over those other words
         * among the candidates. Zero for a word nobody was ever corrected into.
         */
        var corrected: Float = 0f
    }

    /**
     * How the fit of a path and the likelihood of a word are weighed against each other.
     *
     * The stored frequency is a logarithm: [natsPerStep] of log frequency per step, 127 steps between
     * the commonest word and the 82,000th, which are about e¹¹ apart. It used to be multiplied in as it
     * stood, which made the commonest word of the language twice as likely as its rarest and nothing
     * more — `и` hardly ahead of a word met once in a million — so of two words with nearly the same
     * path the one committed was decided by a pixel. It is a prior now, in the same units as the fit.
     *
     * [priorWeight] below 1 because the fit is not a calibrated likelihood: the distance between two
     * paths is summed over sample points that are far from independent.
     */
    internal class Model(
        val priorWeight: Float,
        val pairWeight: Float,
        val tripleWeight: Float,
        val shapeWeight: Float = 1f,
        val locationWeight: Float = 1f,
        val endStd: Float = END_STD,
        val natsPerStep: Float = 11f / 127f,
        val correctionWeight: Float = CORRECTION_NATS,
        val usageWeight: Float = USAGE_WEIGHT,
        val learnedPairWeight: Float = LEARNED_PAIR_WEIGHT,
    ) {
        /** Everything known about [match], as one number to rank by. */
        fun score(match: Match): Float = logMatch(match) + logPrior(match) + logCorrected(match)

        /**
         * What the user's own corrections add, in nats: at most [correctionWeight] for a word they have
         * been corrected into many times, about a quarter of that after the first time.
         *
         * Bounded on purpose. Two words that a swipe confuses are within a fraction of a nat of each
         * other — that is why it confuses them — so this much settles the matter between them; a word
         * whose path fits clearly worse stays behind, whatever was learned.
         */
        fun logCorrected(match: Match): Float = correctionWeight * match.corrected.coerceAtMost(1f)

        /**
         * Log likelihood of the swipe given the word, up to a constant: the logarithm of two Gaussians'
         * product. The product itself underflows to zero for any path more than a few deviations off,
         * and every word it did that for tied at the bottom in dictionary order — which, for a hurried
         * swipe, could be all of them.
         */
        fun logMatch(match: Match): Float =
            -0.5f * (shapeWeight * match.shape * match.shape + locationWeight * match.location * match.location +
                match.ends / (endStd * endStd))

        /**
         * The word's likelihood before the swipe is looked at, in weighted nats.
         *
         * Without context it is the word's frequency. With it, the times the word was seen after the
         * words before the cursor are added to that frequency, each such sighting worth [pairWeight]
         * (or [tripleWeight], after both words) times one of the 82,000th word. That is the usual
         * estimate of a word's probability in context — its count there, plus its overall frequency as
         * the fallback for a pair never seen — with the part that is the same for every candidate left
         * out. A word the context knows nothing about keeps exactly the score it has without context,
         * so context can raise a word over its neighbours but never punishes one.
         */
        fun logPrior(match: Match): Float {
            val unigram = exp((match.frequency - 128f) * natsPerStep)
            return priorWeight * ln(
                unigram + pairWeight * match.afterOne + tripleWeight * match.afterTwo +
                    usageWeight * match.usage.coerceAtMost(USAGE_CAP) +
                    learnedPairWeight * match.followed.coerceAtMost(LEARNED_PAIR_CAP)
            )
        }

        companion object {
            /**
             * What one use of a word by this user is worth, in the units of [logPrior]: that many times
             * the frequency of the 82,000th word. Added to the word's frequency like a sighting in
             * context is, so it lifts a rare word the user writes often — a name, a term of their trade
             * — and a common word, which needs no help, by next to nothing. With [USAGE_CAP] the most it
             * can do is put the rarest word in the dictionary where a fairly common one stands (1.3 nat);
             * for a word of middling frequency it is a few tenths.
             */
            const val USAGE_WEIGHT = 30f

            /** Uses beyond this count for no more: the bonus is bounded however often a word is written. */
            const val USAGE_CAP = 40f

            /**
             * What one time the user wrote this word after the word in front is worth, in the same
             * units. The context tables count a pair over a whole corpus and get [pairWeight] a
             * sighting; one person's own sentence is far stronger evidence about that person, and far
             * scarcer, so it is weighed as several of those.
             */
            const val LEARNED_PAIR_WEIGHT = 1500f

            /** Sightings of a learned pair beyond this count for no more. */
            const val LEARNED_PAIR_CAP = 12

            /** The most a learned correction may add to a word's score; see [logCorrected]. */
            const val CORRECTION_NATS = 0.8f

            val DEFAULT = Model(priorWeight = 0.07f, pairWeight = 300f, tripleWeight = 900f)
        }
    }

    /** Every word left after pruning, with the fit of its best path. The expensive half of a lookup. */
    internal fun matchCandidates(): List<Match> {
        val key = keys.firstOrNull() ?: return listOf()
        val radius = min(key.visibleBounds.height, key.visibleBounds.width)
        val aim = aim
        val remainingWords = pruner.prune(gesture, keyMap, keys, aim)
        val subtype = currentSubtype ?: return listOf()
        val locationStd = LOCATION_STD * radius

        val n = SAMPLING_POINTS
        val userX = FloatArray(n)
        val userY = FloatArray(n)
        gesture.resampleInto(userX, userY)
        val userShapeX = userX.clone()
        val userShapeY = userY.clone()
        normalizeByBoxSide(userShapeX, userShapeY)
        // One pair of buffers for every candidate: a swipe is matched against thousands of words, and a
        // fresh set of arrays for each was megabytes of garbage per swipe.
        val wordX = FloatArray(n)
        val wordY = FloatArray(n)
        val box = FloatArray(3)

        val follow = followCounts
        val personal = personal
        val matches = ArrayList<Match>(remainingWords.size)
        for (word in remainingWords) {
            // A word has one ideal path per way of swiping it (a doubled letter with or without its loop, a
            // long-press letter through each key that offers it); it is as good as the best of them, and is
            // ranked once — ranking every path separately let a worse path of a word stay in the list below
            // its better one.
            var bestMatch = Float.POSITIVE_INFINITY
            var bestShape = 0f
            var bestLocation = 0f
            var bestEnds = 0f
            for (idealGesture in Gesture.generateIdealGestures(word, keyMap, aim)) {
                idealGesture.resampleInto(wordX, wordY)
                boxOf(wordX, wordY, box)
                val scale = 1f / box[2]
                var shapeSum = 0f
                var locationSum = 0f
                for (i in 0 until n) {
                    val x = wordX[i]
                    val y = wordY[i]
                    val sx = (x - box[0]) * scale - userShapeX[i]
                    val sy = (y - box[1]) * scale - userShapeY[i]
                    shapeSum += sqrt(sx * sx + sy * sy)
                    locationSum += abs(x - userX[i]) + abs(y - userY[i])
                }
                val shape = shapeSum * SHAPE_POINTS / n / SHAPE_STD
                val location = locationSum / n / 2 / locationStd
                val startX = (wordX[0] - userX[0]) / radius
                val startY = (wordY[0] - userY[0]) / radius
                val endX = (wordX[n - 1] - userX[n - 1]) / radius
                val endY = (wordY[n - 1] - userY[n - 1]) / radius
                val ends = startX * startX + startY * startY + endX * endX + endY * endY
                val distance = shape * shape + location * location + ends / (END_STD * END_STD)
                if (distance < bestMatch) {
                    bestMatch = distance
                    bestShape = shape
                    bestLocation = location
                    bestEnds = ends
                }
            }
            if (bestMatch == Float.POSITIVE_INFINITY) continue
            matches.add(Match(
                word = word,
                shape = bestShape,
                location = bestLocation,
                ends = bestEnds,
                frequency = 255f * vocabulary.frequency(subtype, word).toFloat(),
                afterOne = follow?.afterOne(word) ?: 0,
                afterTwo = follow?.afterTwo(word) ?: 0,
                usage = personal?.usage(word) ?: 0f,
                followed = follow?.learnedAfterOne(word) ?: 0,
            ))
        }
        personal?.takeIf { it.hasCorrections }?.let { markCorrected(matches, it) }
        return matches
    }

    /**
     * Fills in [Match.corrected]: for every candidate the user has been corrected *away from*, the word
     * they meant gets the credit — if the swipe could be that word too, which is the only case where the
     * correction has anything to say.
     */
    private fun markCorrected(matches: List<Match>, personal: GlidePersonal) {
        var byKey: HashMap<String, Match>? = null
        for (match in matches) {
            val corrections = personal.correctionsOf(match.word)
            if (corrections.isEmpty()) continue
            val index = byKey ?: HashMap<String, Match>(matches.size * 2).also { map ->
                // The first of two spellings with one key is the commoner path; either would do.
                for (other in matches) map.putIfAbsent(personal.keyOf(other.word), other)
                byKey = map
            }
            for (correction in corrections) {
                index[correction.intended]?.let { it.corrected += correction.strength }
            }
        }
    }

    /** The [maxSuggestionCount] likeliest of [matches] under [model], best first. */
    internal fun rank(matches: List<Match>, maxSuggestionCount: Int, model: Model): List<String> =
        rankMatches(matches, maxSuggestionCount, model).map { it.word }

    private fun rankMatches(matches: List<Match>, maxSuggestionCount: Int, model: Model): List<Match> {
        val candidates = arrayListOf<Match>()
        val candidateScores = arrayListOf<Float>()
        for (match in matches) {
            val score = model.score(match)
            var at = 0
            while (at < candidateScores.size && candidateScores[at] >= score) at++
            if (at < maxSuggestionCount) {
                candidateScores.add(at, score)
                candidates.add(at, match)
                if (candidateScores.size > maxSuggestionCount) {
                    candidateScores.removeAt(maxSuggestionCount)
                    candidates.removeAt(maxSuggestionCount)
                }
            }
        }
        return candidates
    }

    override fun clear() {
        gesture.clear()
    }

    /** Centre and longest side of the bounding box of a path, into [out] as x, y, side. */
    private fun boxOf(xs: FloatArray, ys: FloatArray, out: FloatArray) {
        var maxX = Float.NEGATIVE_INFINITY
        var maxY = Float.NEGATIVE_INFINITY
        var minX = Float.POSITIVE_INFINITY
        var minY = Float.POSITIVE_INFINITY
        for (i in xs.indices) {
            maxX = max(xs[i], maxX)
            maxY = max(ys[i], maxY)
            minX = min(xs[i], minX)
            minY = min(ys[i], minY)
        }
        out[0] = (minX + maxX) / 2
        out[1] = (minY + maxY) / 2
        out[2] = max(max(maxX - minX, maxY - minY), 0.00001f)
    }

    /** Scales a path, in place, so the longer side of its bounding box is 1 and the box sits on the origin. */
    private fun normalizeByBoxSide(xs: FloatArray, ys: FloatArray) {
        val box = FloatArray(3)
        boxOf(xs, ys, box)
        for (i in xs.indices) {
            xs[i] = (xs[i] - box[0]) / box[2]
            ys[i] = (ys[i] - box[1]) / box[2]
        }
    }

    class Pruner(
        /**
         * The length difference between a user gesture and a word gesture above which a word will
         * be pruned.
         */
        private val lengthThreshold: Double,
        words: List<String>,
        keyMap: GlideKeyMap,
    ) {

        /**
         * The words that start on one key and end on another, with the shortest and longest of each
         * word's ideal paths. The lengths are filled in the first time the pair of keys is swiped: every
         * swipe asks for them, and working them out afresh for the thousands of words of a pair was
         * most of what a swipe cost — while working them out for the whole dictionary up front would
         * hold up the first swipe instead.
         */
        private class Bucket(val words: ArrayList<String> = ArrayList()) {
            @Volatile var lengths: FloatArray? = null

            fun lengths(keyMap: GlideKeyMap): FloatArray = lengths ?: FloatArray(words.size * 2).also { out ->
                for (i in words.indices) {
                    var shortest = Float.POSITIVE_INFINITY
                    var longest = 0f
                    for (path in Gesture.generateIdealGestures(words[i], keyMap)) {
                        val length = path.getLength()
                        shortest = min(shortest, length)
                        longest = max(longest, length)
                    }
                    out[2 * i] = shortest
                    out[2 * i + 1] = longest
                }
                lengths = out
            }
        }

        /** A tree that provides fast access to words based on their first and last letter.  */
        private val wordTree = HashMap<Pair<Int, Int>, Bucket>()

        /**
         * The words the swipe could be: those that start and end on the keys closest to where it started
         * and ended, and have a path about as long as it is.
         *
         * @param userGesture The current user gesture.
         * @param keys The keys on the keyboard.
         */
        fun prune(
            userGesture: Gesture,
            keyMap: GlideKeyMap,
            keys: List<TextKey>,
            aim: Map<TextKey, FloatArray>? = null,
        ): ArrayList<String> {
            val key = keys.firstOrNull() ?: return arrayListOf()
            val radius = min(key.visibleBounds.height, key.visibleBounds.width)
            val slack = (lengthThreshold * radius).toFloat()
            val userLength = userGesture.getLength()
            // A word whose first or last letter has more than one key is filed under each of them, and two of
            // those keys can both be among the closest — it is still one candidate.
            val remainingWords = LinkedHashSet<String>()
            val startKeys = findNClosestKeys(userGesture.getFirstX(), userGesture.getFirstY(), 2, keys, aim)
            val endKeys = findNClosestKeys(userGesture.getLastX(), userGesture.getLastY(), 2, keys, aim)
            for (startKey in startKeys) {
                for (endKey in endKeys) {
                    val bucket = wordTree[Pair(startKey, endKey)] ?: continue
                    val lengths = bucket.lengths(keyMap)
                    // Kept if any way of swiping it is about as long as the swipe.
                    for (i in bucket.words.indices) {
                        if (userLength > lengths[2 * i] - slack && userLength < lengths[2 * i + 1] + slack) {
                            remainingWords.add(bucket.words[i])
                        }
                    }
                }
            }
            return ArrayList(remainingWords)
        }

        companion object {
            /**
             * Finds a chosen number of keys closest to a given point on the keyboard.
             *
             * @param x X coordinate of the point.
             * @param y Y coordinate of the point.
             * @param n The number of keys to return.
             * @param keys The keys of the keyboard.
             * @return A list of the n closest keys.
             */
            private fun findNClosestKeys(
                x: Float, y: Float, n: Int, keys: Iterable<TextKey>, aim: Map<TextKey, FloatArray>?,
            ): Iterable<Int> {
                val keyDistances = HashMap<TextKey, Float>()
                for (key in keys) {
                    val visibleBoundsCenter = key.visibleBounds.center
                    // Where this user passes the key, when that is known: the same place its path goes through.
                    val shift = aim?.get(key)
                    val distance = Gesture.distance(
                        visibleBoundsCenter.x + (shift?.get(0) ?: 0f),
                        visibleBoundsCenter.y + (shift?.get(1) ?: 0f),
                        x,
                        y
                    )
                    keyDistances[key] = distance
                }

                return keyDistances.entries.sortedWith { c1, c2 -> c1.value.compareTo(c2.value) }.take(n)
                    .map { it.key.glideCode() }
            }
        }

        init {
            for (word in words) {
                if (word.isEmpty()) continue
                // Under every key its first and last letter can be swiped from — the same keys its ideal path
                // starts and ends on (issue #426). This used to strip the accent instead, so `állatkert` sat
                // under `a` while its swipe starts on `á`, and a word ending in `ß` or `ł` sat nowhere.
                // [GlideKeyMap] lower-cases, so a capitalised noun is filed like any other word (issue #127).
                for (first in keyMap.keysFor(word.first())) {
                    for (last in keyMap.keysFor(word.last())) {
                        wordTree.getOrPut(first.glideCode() to last.glideCode()) { Bucket() }.words.add(word)
                    }
                }
            }
        }
    }

    class Gesture(
        private val xs: FloatArray = FloatArray(MAX_SIZE),
        private val ys: FloatArray = FloatArray(MAX_SIZE),
        private var size: Int = 0,
    ) {
        companion object {
            // TODO: Find out optimal max size
            internal const val MAX_SIZE = 500

            /**
             * At most this many ways of swiping one word are scored. Only a letter offered by more than one key
             * multiplies them — Hungarian `ő` through `o` or `ö` (issue #426) — so this bounds the rare word with
             * four of them; such a word is then tried with each letter through its first key, and through its
             * second, rather than every mixture.
             */
            private const val MAX_KEY_PATHS = 8

            /**
             * The ways [word] is swiped: through the centre of each of its keys, or — with [aim] — through
             * where this user passes them instead.
             */
            fun generateIdealGestures(
                word: String,
                keyMap: GlideKeyMap,
                aim: Map<TextKey, FloatArray>? = null,
            ): List<Gesture> {
                // A letter this layout cannot type is left out of the path, as the finger leaves it out.
                val letters = ArrayList<Char>(word.length)
                val options = ArrayList<List<TextKey>>(word.length)
                for (c in word) {
                    val keys = keyMap.keysFor(c)
                    if (keys.isEmpty()) continue
                    letters.add(Character.toLowerCase(c))
                    options.add(keys)
                }
                if (options.all { it.size == 1 }) {
                    return idealGesturesAlong(letters, options.map { it[0] }, aim)
                }
                val combinations = options.fold(1) { n, keys -> (n * keys.size).coerceAtMost(MAX_KEY_PATHS + 1) }
                val paths = if (combinations <= MAX_KEY_PATHS) {
                    options.fold(listOf(emptyList<TextKey>())) { paths, keys ->
                        paths.flatMap { path -> keys.map { path + it } }
                    }
                } else {
                    (0 until options.maxOf { it.size }).map { j -> options.map { it[min(j, it.size - 1)] } }
                }
                return paths.flatMap { idealGesturesAlong(letters, it, aim) }
            }

            /**
             * The path through [keys], the key for each of [letters]; and a second one with a loop on every doubled
             * letter, if the word has any.
             */
            private fun idealGesturesAlong(
                letters: List<Char>,
                keys: List<TextKey>,
                aim: Map<TextKey, FloatArray>?,
            ): List<Gesture> {
                // Sized to the word: the default is room for a whole swipe, and two of those per candidate
                // word was most of what a lookup allocated.
                val idealGesture = Gesture(FloatArray(letters.size), FloatArray(letters.size))
                val idealGestureWithLoops = Gesture(FloatArray(letters.size * 5), FloatArray(letters.size * 5))
                var previousLetter = '\u0000'
                var hasLoops = false

                // Add points for each key
                for (i in letters.indices) {
                    val lc = letters[i]
                    val key = keys[i]
                    val visibleBoundsCenter = key.visibleBounds.center.let { center ->
                        val shift = aim?.get(key)
                        if (shift == null) center else Offset(center.x + shift[0], center.y + shift[1])
                    }

                    // We adda little loop on  the key for duplicate letters
                    // so that we can differentiate words like pool and poll, lull and lul, etc...
                    if (previousLetter == lc) {
                        // bottom right
                        idealGestureWithLoops.addPoint(
                            visibleBoundsCenter.x + key.visibleBounds.width / 4.0f,
                            visibleBoundsCenter.y + key.visibleBounds.height / 4.0f
                        )
                        // top right
                        idealGestureWithLoops.addPoint(
                            visibleBoundsCenter.x + key.visibleBounds.width / 4.0f,
                            visibleBoundsCenter.y - key.visibleBounds.height / 4.0f
                        )
                        // top left
                        idealGestureWithLoops.addPoint(
                            visibleBoundsCenter.x - key.visibleBounds.width / 4.0f,
                            visibleBoundsCenter.y - key.visibleBounds.height / 4.0f
                        )
                        // bottom left
                        idealGestureWithLoops.addPoint(
                            visibleBoundsCenter.x - key.visibleBounds.width / 4.0f,
                            visibleBoundsCenter.y + key.visibleBounds.height / 4.0f
                        )
                        hasLoops = true

                        idealGesture.addPoint(
                            visibleBoundsCenter.x,
                            visibleBoundsCenter.y
                        )
                    } else {
                        idealGesture.addPoint(
                            visibleBoundsCenter.x,
                            visibleBoundsCenter.y
                        )
                        idealGestureWithLoops.addPoint(
                            visibleBoundsCenter.x,
                            visibleBoundsCenter.y
                        )
                    }
                    previousLetter = lc
                }
                return when (hasLoops) {
                    true -> listOf(idealGesture, idealGestureWithLoops)
                    false -> listOf(idealGesture)
                }
            }

            fun distance(x1: Float, y1: Float, x2: Float, y2: Float): Float {
                val dx = x1 - x2
                val dy = y1 - y2
                return sqrt(dx * dx + dy * dy)
            }
        }

        val isEmpty: Boolean
            get() = size == 0

        val pointCount: Int
            get() = size

        fun addPoint(x: Float, y: Float) {
            if (size >= xs.size) {
                return
            }
            xs[size] = x
            ys[size] = y
            size += 1
        }

        /**
         * Writes this gesture into [outX]/[outY] as that many points evenly spaced along its length, the
         * first on its first point and the last on its last.
         *
         * This used to walk the path in steps of a fixed length without ever returning to it: a step
         * that overshot a corner started the next stroke from where it had landed, so the copy drifted
         * off the original a little more at each turn, and it came out a few points short or long of
         * the number asked for — the comparison then read the missing ones as the corner of the screen.
         */
        fun resampleInto(outX: FloatArray, outY: FloatArray) {
            val n = outX.size
            if (size == 0) {
                outX.fill(0f)
                outY.fill(0f)
                return
            }
            val total = getLength()
            if (size == 1 || total <= 0f || n == 1) {
                outX.fill(xs[0])
                outY.fill(ys[0])
                return
            }
            val step = total / (n - 1)
            var segment = 0
            var segmentStart = 0f
            var segmentLength = distance(xs[0], ys[0], xs[1], ys[1])
            for (k in 0 until n) {
                val target = k * step
                while (segment < size - 2 && segmentStart + segmentLength < target) {
                    segmentStart += segmentLength
                    segment++
                    segmentLength = distance(xs[segment], ys[segment], xs[segment + 1], ys[segment + 1])
                }
                val t = if (segmentLength > 0f) ((target - segmentStart) / segmentLength).coerceIn(0f, 1f) else 0f
                outX[k] = xs[segment] + (xs[segment + 1] - xs[segment]) * t
                outY[k] = ys[segment] + (ys[segment + 1] - ys[segment]) * t
            }
        }

        fun getFirstX(): Float = xs.getOrElse(0) { 0f }
        fun getFirstY(): Float = ys.getOrElse(0) { 0f }
        fun getLastX(): Float = xs.getOrElse(size - 1) { 0f }
        fun getLastY(): Float = ys.getOrElse(size - 1) { 0f }

        fun getLength(): Float {
            var length = 0f
            for (i in 1 until size) {
                val previousX = xs[i - 1]
                val previousY = ys[i - 1]
                val currentX = xs[i]
                val currentY = ys[i]
                length += distance(previousX, previousY, currentX, currentY)
            }

            return length
        }

        fun clear() {
            this.size = 0
        }

        fun getX(i: Int): Float = xs.getOrElse(i) { 0f }
        fun getY(i: Int): Float = ys.getOrElse(i) { 0f }

        fun clone(): Gesture {
            return Gesture(xs.clone(), ys.clone(), size)
        }

        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (javaClass != other?.javaClass) return false

            other as Gesture

            if (this.size != other.size) return false

            for (i in 0 until size) {
                if (xs[i] != other.xs[i] || ys[i] != other.ys[i]) return false
            }

            return true
        }

        override fun hashCode(): Int {
            var result = xs.contentHashCode()
            result = 31 * result + ys.contentHashCode()
            result = 31 * result + size
            return result
        }
    }
}
