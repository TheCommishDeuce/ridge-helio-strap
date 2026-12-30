package app.strap.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.strap.ui.theme.LocalRidgeColors
import app.strap.ui.theme.RidgeType
import kotlinx.coroutines.launch

/** The copy behind an info action: a title, optional two-column rows, then paragraphs. */
data class Info(val title: String, val paras: List<String>, val rows: List<Pair<String, String>> = emptyList())

/** Opens an info sheet; provided by the app shell. */
val LocalInfo = staticCompositionLocalOf<(Info) -> Unit> { {} }

/** Shows a snackbar (message, optional action label and its handler); provided by the app shell. */
val LocalSnackbar = staticCompositionLocalOf<(String, String?, (() -> Unit)?) -> Unit> { { _, _, _ -> } }

/** The app's existing explanatory copy, moved off the screens into sheets (verbatim). */
object Infos {
    val today = Info("Today", listOf(
        "Energy is your body battery: sleep fills it; movement, stress and the waking day drain it.",
        "Strain is today's load on your own scale: 21 is your hardest day of the last 90.",
        "Sleep is the strap's own 0–100 score. Ridge computes no composite sleep score of its own.",
    ))
    val stress = Info("Stress", listOf("The strap's own 0–100 index."))
    val health = Info(
        "Sleep health",
        listOf(
            "No single sleep score is validated, so each dimension stands on its own (no_validated_sleep_score).",
            "Stages come from the strap's own staging; wrist sleep staging agrees with lab sleep studies only moderately (wearable_sleep_stage_validity).",
        ),
        listOf("Duration 7–9 h" to "NSF 2015", "Efficiency ≥ 85%" to "AASM", "Midpoint 02:00–04:00" to "Buysse 2014", "Regularity SRI ≥ 70" to "Phillips 2017"),
    )
    fun debt(nights: Int) = Info("Sleep debt", listOf(
        "Over the last $nights nights: shortfall against your need, with extra sleep repaying it at half value.",
        "Your need comes from NSF 2015, by age.",
    ))
    val recovery = Info("Recovery", listOf(
        "The recovery score is an evidence-weighted estimate, not a validated formula, so it is always shown with its parts.",
        "Parts are compared with your own last 42 days. The weights reflect how strong the evidence is for each marker; no study fits them (recovery_readiness).",
    ))
    fun energy(threshold: Int?, personal: Boolean) = Info(
        "Energy",
        listOf(
            "A body battery from 0 to 100, worked out minute by minute. Sleep fills it, more in deep sleep and with a calm heart and a good HRV night. Moving drains it by its load (the same TRIMP as strain); a raised heart rate while you sit still is not activity. Stress drains it once it stays over your threshold for three minutes, except during a workout and the 20 minutes after, when the strap's stress reading reflects the exercise.",
            "An ordinary waking minute drains a little, less the lower it already is; a calm, still minute holds it. On a night the illness check flags high, sleep refills half as much and the next day drains half as much again.",
            "With the strap off it drifts down slowly and, after 6.4 hours or over your usual sleep, stops: the chart shows a gap. After a night off, the morning starts from your usual wake value.",
            "No study validates a body-battery formula: the constants are design choices, written down in the science spec, and the model follows OpenStrap's.",
        ),
        listOfNotNull(threshold?.let { "Stress threshold" to "$it" + if (personal) " (from your calm readings)" else " (default)" }),
    )
    val pai = Info("PAI", listOf(
        "The strap's own Personal Activity Intelligence: points for raising your heart rate, summed over the last 7 days.",
        "Keeping it at 100 or more was linked with lower cardiovascular risk in a large Norwegian study (Nes et al. 2017, HUNT). Ridge shows the strap's number as it is.",
    ))
    val breathing = Info("Breathing disturbances", listOf(
        "How often your blood oxygen dipped during the night, per hour the strap measured (the strap's own count, ODI).",
        "Under 5 an hour is the usual range. This is not a sleep-apnea test and says nothing about a diagnosis; if you are worried about your breathing at night, talk to a doctor.",
    ))
    val active = Info("Active minutes", listOf("Moderate + 2 × vigorous minutes from step cadence (WHO counts a vigorous minute double); guideline 150 a week."))
    val load = Info("Load", listOf("Daily cardio load (Banister TRIMP over waking minutes) — the number strain is scaled from."))
    fun strain(hrmax: Int?, rhr: Int?) = Info(
        "Strain",
        listOf(
            "Today's load on your own scale: 21 is your hardest day of the last 90 (their 95th percentile).",
            "Zones are shares of your max heart rate.",
        ),
        listOfNotNull(hrmax?.let { "Max HR" to "$it bpm (Tanaka 208 − 0.7 × age)" }, rhr?.let { "Resting" to "$it bpm" }),
    )
    val bioAge = Info(
        "Biological age",
        listOf(
            "How old your habits look: your age, plus or minus the years your habits add or take off, over the last six months.",
            "Each habit is scored against the typical person your age and sex, by how much it moves the risk of dying in large studies, turned into years and shrunk by 40 %, because most of those studies don't allow for the other habits. " +
                "Strength only ever takes years off, short sleep only ever adds them, and the whole moves by 5 years at most.",
            "The last 4 weeks go through the same formula. They are a short stretch, so their range is wider: read them as the direction you are heading in.",
            "It is an estimate for insight, not a medical measurement, so it is shown as a range in whole years.",
        ),
        listOf("Resting heart rate" to "Zhang 2016", "Steps" to "Paluch 2022", "Sleep regularity" to "Windred 2024", "Time asleep" to "Yuan 2024", "Strength" to "Zhang 2026"),
    )
    val vo2 = Info("VO₂max", listOf("Estimated from your profile, activity answer and resting heart rate (Jurca 2005)."))
    val detailSteps = Info("Reading the chart", listOf("Press and drag on the chart to read any bar. Day shows steps per hour; Week and Month show each day's total."))
    val detail = Info("Reading the chart", listOf(
        "Press and drag on the chart to read any point. Bars show each period's lowest to highest reading; the dot is its average.",
        "Shaded: asleep.",
    ))
    val journal = Info("Journal", listOf("Caffeine and alcohol times feed your personal cut-off analysis once there are enough nights. Weight updates calories and VO₂max from the day it was logged."))
    val alarms = Info("Alarms", listOf(
        "These alarms live on the strap and vibrate it. Changes are written to the strap straight away.",
        "The strap holds up to 10 alarms.",
        "Each alarm has a time zone (your phone's unless you pick another). The strap only knows its own clock, so an alarm in another zone is written to the strap shifted, and shows the strap's time under it. Daylight saving changes are caught on every sync.",
    ))
    val strapSettings = Info("Strap settings", listOf(
        "Read from the strap each time this page opens.",
        "A switch turns something on or off, a row of buttons picks one of a few values, and a row with arrows opens a list. Whatever you change goes to the strap at once and is read back, so what you see is what the strap holds.",
        "Every value offered is one the strap itself accepts.",
    ))
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InfoSheet(info: Info, onDismiss: () -> Unit) {
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = state,
        containerColor = LocalRidgeColors.current.surface1,
        scrimColor = Color.Black.copy(alpha = 0.42f),
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        dragHandle = {
            Box(Modifier.padding(vertical = 16.dp).size(32.dp, 4.dp).clip(RoundedCornerShape(2.dp)).background(muted.copy(alpha = 0.5f)))
        },
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 16.dp).navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(info.title, style = RidgeType.sheetTitle, modifier = Modifier.padding(bottom = 4.dp))
            info.rows.forEach { (a, b) ->
                Row(Modifier.fillMaxWidth()) {
                    Text(a, style = RidgeType.paragraph.copy(fontWeight = RidgeType.label.fontWeight), modifier = Modifier.weight(1f))
                    Text(b, style = RidgeType.paragraph, color = muted, textAlign = TextAlign.End, modifier = Modifier.padding(start = 12.dp))
                }
            }
            info.paras.forEach { Text(it, style = RidgeType.paragraph, color = muted) }
            Button(
                onClick = { scope.launch { state.hide() }.invokeOnCompletion { onDismiss() } },
                modifier = Modifier.align(Alignment.End).padding(top = 8.dp).height(48.dp),
            ) { Text("Got it", style = RidgeType.label) }
        }
    }
}
