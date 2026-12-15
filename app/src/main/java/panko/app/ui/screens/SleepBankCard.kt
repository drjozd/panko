package panko.app.ui.screens

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import panko.app.data.SleepState
import panko.app.ui.Format
import panko.app.ui.components.CardTitle
import panko.app.ui.components.ChoiceDialog
import panko.app.ui.components.Hairline
import panko.app.ui.components.InfoDialog
import panko.app.ui.components.PankoCard
import panko.app.ui.components.SettingRow
import panko.app.ui.components.Space
import panko.app.ui.components.Sparkline
import panko.app.ui.theme.Panko
import panko.core.PaybackPlan
import panko.core.SleepBank
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import java.time.format.TextStyle
import java.util.Locale

/** "+1h 20m banked" / "2h owed" / "Even". */
fun bankLine(min: Int): String = when {
    min >= 10 -> "+${Format.duration(min)} banked"
    min <= -10 -> "${Format.duration(-min)} owed"
    else -> "Even"
}

/**
 * Sleep bank: two weeks of sleep against your need as one signed number with a small line of how it moved, and the
 * bank-ahead option that moves the bedtime window earlier for a few nights before a short one.
 */
@Composable
fun SleepBankCard(state: SleepState, today: LocalDate, setBankUntil: ((Long) -> Unit)?) {
    val c = Panko.colors
    var explain by remember { mutableStateOf(false) }
    var choose by remember { mutableStateOf(false) }
    var explainPlan by remember { mutableStateOf(false) }
    val b = state.bank
    PankoCard(padding = PaddingValues(horizontal = Space.xl, vertical = Space.m)) {
        CardTitle("Sleep bank", Modifier.padding(top = Space.s))
        SettingRow("Balance", b?.let { bankLine(it.minutes) } ?: "Needs ${SleepBank.MIN_NIGHTS} nights",
            b?.let { "Last ${SleepBank.DAYS} nights against your ${Format.duration(state.needMin)}" } ?: "Sleep owed or banked over two weeks",
            explains = true, onClick = { explain = true })
        val points = b?.history?.mapNotNull { (d, v) -> v?.let { d.toEpochDay() to it } }.orEmpty()
        if (points.size >= 2) Sparkline(points, if ((b?.minutes ?: 0) >= 0) c.sleep else c.warn, Modifier.padding(bottom = Space.s))
        state.payback?.let { p ->
            Hairline()
            SettingRow("Payback plan", p.clearInNights?.let { "Clear in $it ${if (it == 1) "night" else "nights"}" } ?: "Over a week",
                (p.bedtimeMin?.let { "In bed by ${Format.clock(it)} tonight" } ?: "${Format.duration(p.tonightExtraMin)} earlier tonight") +
                    (state.bedtime?.let { ", up at your usual ${Format.clock(it.typicalWakeMin)}" } ?: ""),
                explains = true, onClick = { explainPlan = true })
            panko.app.ui.components.TrendBars(p.nights.map { it.extraMin.toFloat() }, p.nights.map { Format.weekday2(it.date) }, c.sleep,
                highlightLast = false, height = 72.dp, description = "Minutes earlier to bed, next seven nights",
                modifier = Modifier.padding(bottom = Space.s))
        }
        if (setBankUntil != null) {
            Hairline()
            val p = state.bankPlan
            SettingRow("Bank before a short night", p?.let { dayName(it.until) } ?: "Off",
                when {
                    p == null -> "Go to bed a little earlier for a few nights first"
                    p.alreadyBanked -> "Already ${bankLine(b?.minutes ?: 0)}: keep your usual window"
                    else -> "${Format.duration(p.extraMin)} earlier for ${p.nights} ${if (p.nights == 1) "night" else "nights"}; the bedtime window shows it"
                }, onClick = { choose = true })
        }
    }
    if (explainPlan) InfoDialog("Payback plan", "Bars show how much earlier to go to bed each of the next ${PaybackPlan.NIGHTS} nights, " +
        "at most ${Format.duration(PaybackPlan.MAX_EXTRA_MIN)} a night, keeping your usual wake time. Panko runs the sleep bank forward " +
        "as if you slept your ${Format.duration(state.needMin)} plus that extra, so older short nights also fade out of the two weeks. " +
        "It's worked out again every morning from the nights you actually had, and the bedtime window follows it. An estimate, not a rule.") { explainPlan = false }
    if (explain) InfoDialog("Sleep bank", "Each of the last ${SleepBank.DAYS} nights adds what you slept beyond your ${Format.duration(state.needMin)} " +
        "or takes what you fell short; recent nights count most. Extra sleep banks only up to ${Format.duration(SleepBank.CAP_MIN)}, and " +
        "nights Panko couldn't score count as nothing. It's an estimate from Panko's sleep times, a nudge rather than a measure.") { explain = false }
    if (choose && setBankUntil != null) {
        val days = (1L..SleepBank.MAX_PLAN_NIGHTS.toLong()).map { today.plusDays(it) }
        ChoiceDialog("Bank sleep before", listOf("Off") + days.map(::dayName),
            days.indexOfFirst { it.toEpochDay() == state.bankPlan?.until?.toEpochDay() } + 1,
            onPick = { i -> choose = false; setBankUntil(if (i == 0) 0L else days[i - 1].toEpochDay()) }, onDismiss = { choose = false })
    }
}

private fun dayName(d: LocalDate): String = d.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.getDefault()) + " " + d.dayOfMonth
