package app.strap.integrations

import strap.science.BioAge
import strap.science.Workout
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * One activity, one row (D44): a strap workout that overlaps something the owner recorded
 * elsewhere (an openGym session, a Dawarich walk, run or ride) is shown as that activity, which
 * lists the strap's pieces inside it. Only what is shown changes: load, strain and calories
 * still come from the strap's workouts.
 */
object Covering {
    /** Overlapping at all, as D41 already folded openGym sessions. */
    fun overlaps(w: Workout, start: Instant, end: Instant): Boolean = w.start.isBefore(end) && w.end.isAfter(start)

    fun inside(workouts: List<Workout>, start: Instant, end: Instant): List<Workout> = workouts.filter { overlaps(it, start, end) }

    /** The workouts no window covers: the ones still shown as the strap's own. */
    fun uncovered(workouts: List<Workout>, windows: List<Pair<Instant, Instant>>): List<Workout> =
        workouts.filter { w -> windows.none { (a, b) -> overlaps(w, a, b) } }

    fun gymWindows(sessions: List<GymSession>): List<Pair<Instant, Instant>> = sessions.map { it.start to it.end }

    fun trackWindows(tracks: List<Track>): List<Pair<Instant, Instant>> = tracks.map { it.start to it.end }

    /** Something that counts as strength training: an openGym session or a strap workout, one of the two. */
    data class Strength(val start: Instant, val minutes: Double, val gym: GymSession? = null, val workout: Workout? = null)

    /**
     * What counts as strength training for biological age (spec/02 §2.11), newest first: the openGym
     * sessions, and the strap's strength and core workouts outside them. Whatever sport the strap
     * filed a session's pieces under, the session counts once, as openGym has it.
     */
    fun strength(workouts: List<Workout>, sessions: List<GymSession>): List<Strength> =
        (uncovered(workouts.filter { it.sport in BioAge.STRENGTH_SPORTS }, gymWindows(sessions)).map { Strength(it.start, it.durationS / 60.0, workout = it) } +
            sessions.map { Strength(it.start, it.strengthMin, gym = it) }).filter { it.minutes > 0 }.sortedByDescending { it.start }

    /** [strength]'s minutes by day. */
    fun byDay(strength: List<Strength>, zone: ZoneId): Map<LocalDate, Double> =
        strength.groupBy({ it.start.atZone(zone).toLocalDate() }, { it.minutes }).mapValues { it.value.sum() }

    /** The tracks holding at least one strap workout: a walk or ride the strap saw as training. */
    fun trained(tracks: List<Track>, workouts: List<Workout>): List<Track> = tracks.filter { t -> inside(workouts, t.start, t.end).isNotEmpty() }
}
