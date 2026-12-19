/*
 * Personal fork addition.
 */

package dev.patrickgold.florisboard.dictate.data.prompts

/** Keys of the icons a prompt can carry in its ICON column; resolved to glyphs by `dictatePromptIcon`. */
object PromptIcon {
    const val SPELLCHECK = "spellcheck"
    const val IMPROVE = "improve"
    const val TRANSLATE = "translate"

    /** Not just a glyph: a prompt carrying it is a voice button that records and runs the prompt on the result. */
    const val VOICE_TRANSLATE = "voice_translate"
}
