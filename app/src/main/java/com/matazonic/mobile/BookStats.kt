package com.matazonic.mobile

import org.json.JSONObject
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

data class ReadBook(val id: String, val title: String, val author: String, val seconds: Double, val on: LocalDate)
data class Listened(val id: String, val title: String, val author: String, val seconds: Double)

/** Everything the server has recorded about your listening, from any app you've used with it. */
class ListeningStats(val days: Map<LocalDate, Double>, val top: List<Listened>, val total: Double, val finished: List<ReadBook>) {
    fun between(from: LocalDate, to: LocalDate) = days.filterKeys { !it.isBefore(from) && !it.isAfter(to) }.values.sum()
    /** Years with anything in them, newest first. This year is always there. */
    fun years(today: LocalDate = LocalDate.now()): List<Int> = (days.keys.map { it.year } + finished.map { it.on.year } + today.year).distinct().sortedDescending()
    fun months(year: Int): List<Double> = (1..12).map { m -> days.filterKeys { it.year == year && it.monthValue == m }.values.sum() }
}

/** Days in a row with some listening, up to today. Not having listened yet today doesn't break it. */
fun streakNow(days: Set<LocalDate>, today: LocalDate): Int {
    var d = if (today in days) today else today.minusDays(1)
    var n = 0
    while (d in days) { n++; d = d.minusDays(1) }
    return n
}

fun streakBest(days: Set<LocalDate>): Int = days.filter { it.minusDays(1) !in days }.maxOfOrNull { s -> var n = 0; while (s.plusDays(n.toLong()) in days) n++; n } ?: 0

/** One year of listening, for the yearly review. */
class YearReview(
    val year: Int, val seconds: Double, val finished: List<ReadBook>, val started: Int, val authors: List<Pair<String, Double>>, val genres: List<Pair<String, Double>>,
    val narrator: Pair<String, Double>?, val month: Pair<Int, Double>?, val busiest: Pair<LocalDate, Double>?, val daysListened: Int, val streak: Int, val weekday: DayOfWeek?, val covers: List<String>,
) {
    val longest get() = finished.maxByOrNull { it.seconds }?.takeIf { it.seconds > 0 }
    val empty get() = seconds < 60 && finished.isEmpty()
}

/** Puts the year together. "server" is Audiobookshelf's own yearly summary, or null on servers too old to have one. */
fun yearReview(year: Int, s: ListeningStats, server: JSONObject?): YearReview {
    val days = s.days.filterKeys { it.year == year }
    val months = s.months(year)
    val best = months.indices.maxByOrNull { months[it] }?.takeIf { months[it] > 0 }
    fun ranked(key: String, name: String) = (server?.optJSONArray(key)?.objects() ?: emptyList()).map { it.optString(name) to it.optDouble("time", 0.0) }.filter { it.first.isNotBlank() && it.second > 0 }
    val done = s.finished.filter { it.on.year == year }.sortedBy { it.on }
    val covers = listOf("finishedBooksWithCovers", "booksWithCovers").flatMap { k -> server?.optJSONArray(k)?.let { a -> (0 until a.length()).map(a::getString) } ?: emptyList() }
    return YearReview(
        year, maxOf(days.values.sum(), server?.optDouble("totalListeningTime", 0.0)?.takeIf { !it.isNaN() } ?: 0.0), done, server?.optInt("numBooksListened") ?: 0,
        ranked("topAuthors", "name"), ranked("topGenres", "genre"),
        server?.optJSONObject("mostListenedNarrator")?.let { it.optString("name") to it.optDouble("time", 0.0) }?.takeIf { it.first.isNotBlank() },
        best?.let { it + 1 to months[it] }, days.maxByOrNull { it.value }?.toPair(), days.size, streakBest(days.keys),
        days.entries.groupBy { it.key.dayOfWeek }.mapValues { e -> e.value.sumOf { it.value } }.maxByOrNull { it.value }?.key,
        (done.map { it.id } + covers).distinct(),
    )
}

fun parseStats(o: JSONObject, finished: List<ReadBook>): ListeningStats {
    val d = o.optJSONObject("days") ?: JSONObject()
    val days = d.keys().asSequence().mapNotNull { k -> runCatching { LocalDate.parse(k) to d.optDouble(k, 0.0) }.getOrNull() }.filter { it.second > 0 }.toMap()
    val items = o.optJSONObject("items") ?: JSONObject()
    val top = items.keys().asSequence().mapNotNull(items::optJSONObject).map { i ->
        val m = i.optJSONObject("mediaMetadata") ?: JSONObject()
        val names = m.optJSONArray("authors")?.objects()?.joinToString(", ") { it.optString("name") }.orEmpty()
        with(BookAuth) { Listened(i.optString("id"), m.text("title"), names.ifBlank { m.text("authorName").ifBlank { m.text("author") } }, i.optDouble("timeListening", 0.0)) }
    }.filter { it.title.isNotBlank() && it.seconds >= 60 }.sortedByDescending { it.seconds }.toList()
    return ListeningStats(days, top, o.optDouble("totalTime", 0.0).takeIf { !it.isNaN() } ?: 0.0, finished)
}

fun dayOf(ms: Long): LocalDate = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toLocalDate()

/** 45000 -> "12.5 hours", 1200 -> "20 minutes" */
fun hours(s: Double): String = when {
    s < 3600 -> (s / 60).toInt().let { if (it == 1) "1 minute" else "$it minutes" }
    s < 36000 -> "%.1f".format(s / 3600).removeSuffix(".0").let { if (it == "1") "1 hour" else "$it hours" }
    else -> "%,d hours".format((s / 3600).toLong())
}
