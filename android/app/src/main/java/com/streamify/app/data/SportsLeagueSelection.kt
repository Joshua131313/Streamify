package com.streamify.app.data

/** Empty/all is unfiltered. Legacy multi-select values collapse to one league. */
internal fun leaguePickerDraft(selected: Set<League>): Set<League> =
    if (selected.containsAll(League.entries)) emptySet() else League.entries.firstOrNull { it in selected }?.let(::setOf).orEmpty()

internal fun effectiveLeagueSelection(draft: Set<League>): Set<League> =
    leaguePickerDraft(draft).ifEmpty { League.entries.toSet() }

/** A different legend replaces the scope; tapping it again restores All. */
internal fun toggleLeagueSelection(selected: Set<League>, league: League): Set<League> =
    if (leaguePickerDraft(selected) == setOf(league)) League.entries.toSet() else setOf(league)
