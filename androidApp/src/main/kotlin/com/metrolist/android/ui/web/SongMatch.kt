/*
 * Ondelya (version modifiée de Metrolist, 2026)
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.android.ui.web

import com.metrolist.shared.model.SongItem
import java.text.Normalizer

private val MARKS = Regex("""\p{M}+""")
private val SEPARATORS = Regex("""[^\p{L}\p{N}]+""")
private val BRACKETS = Regex("""\(.*?\)|\[.*?]""")

/** Le texte sans accents, sans ponctuation et en minuscules : « Déjà Vu » et « deja vu » deviennent égaux. */
internal fun plainText(text: String): String =
    SEPARATORS.replace(MARKS.replace(Normalizer.normalize(text, Normalizer.Form.NFD), "").lowercase(), " ").trim()

/** Le titre sans « (feat. …) », « [Live] » ni « - Remastered ». Un titre fait seulement de cela est gardé entier. */
internal fun coreTitle(title: String): String =
    BRACKETS
        .replace(title, " ")
        .substringBefore(" - ")
        .replace(Regex("""\s+"""), " ")
        .trim()
        .ifBlank { title.trim() }

/** Vrai si [words] apparaît dans [text] en mots entiers : « Red » n'est pas dans « Redbone ». */
private fun holds(
    text: String,
    words: String,
): Boolean = words.isNotEmpty() && " $text ".contains(" $words ")

/**
 * Le résultat de recherche qui correspond au titre voulu, ou null.
 *
 * On préfère le même titre par le même artiste. L'artiste seul ne suffit pas, et le titre seul ne
 * passe que si aucun artiste n'est connu ou avec [titleOnly], quand toutes les recherches ont échoué.
 */
internal fun bestMatch(
    songs: List<SongItem>,
    title: String,
    artist: String,
    titleOnly: Boolean = false,
): SongItem? {
    val core = plainText(coreTitle(title))
    val by = plainText(artist)
    val named =
        songs.filter {
            holds(plainText(it.title), core) || (core.isEmpty() && it.title.contains(title.trim(), ignoreCase = true))
        }
    val exact = named.sortedByDescending { plainText(coreTitle(it.title)) == core }
    val same = exact.firstOrNull { song -> song.artists.any { holds(plainText(it.name), by) || holds(by, plainText(it.name)) } }
    return same ?: exact.firstOrNull().takeIf { by.isEmpty() || titleOnly }
}
