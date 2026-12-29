package panko.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import panko.app.ui.components.CardTitle
import panko.app.ui.components.Hairline
import panko.app.ui.components.PankoCard
import panko.app.ui.components.Space
import panko.app.ui.theme.Panko

/** Why the ring is yours, what is inside it, and how to take it further: the last thing on the Ring page. */
@Composable
fun YoursSection() {
    val c = Panko.colors
    PankoCard {
        Text("Use it long enough and it's yours.", style = Panko.type.headline, color = c.text)
        Text("Roman law called this usucapio: keep a thing in good faith, without a break, and in time you own it. For something you can carry, it took a year. " +
            "We won't make you wait. Here is what is in your ring and how to go further than we did.",
            style = Panko.type.body, color = c.text, modifier = Modifier.padding(top = Space.s))
        Spacer(Modifier.height(Space.xl))
        CardTitle("What's inside")
        Spacer(Modifier.height(Space.xs))
        INSIDE.forEachIndexed { i, (what, value) ->
            if (i > 0) Hairline()
            Row(Modifier.fillMaxWidth().padding(vertical = Space.s)) {
                Text(what, style = Panko.type.body, color = c.textMuted, modifier = Modifier.weight(1f))
                Text(value, style = Panko.type.bodyStrong, color = c.text, modifier = Modifier.padding(start = Space.m))
            }
        }
        Spacer(Modifier.height(Space.xl))
        CardTitle("Now you")
        Text("Each step goes deeper than the last. Stop wherever you like.", style = Panko.type.body, color = c.textMuted, modifier = Modifier.padding(top = Space.xs))
        STEPS.forEachIndexed { i, s ->
            Row(Modifier.fillMaxWidth().padding(top = Space.l)) {
                Text("${i + 1}", style = Panko.type.number, color = c.text, modifier = Modifier.width(32.dp))
                Column(Modifier.weight(1f)) {
                    Text(s.title, style = Panko.type.bodyStrong, color = c.text)
                    Text(s.needs, style = Panko.type.caption, color = c.textMuted)
                    Text(s.text, style = Panko.type.body, color = c.text, modifier = Modifier.padding(top = Space.xs))
                    if (s.code != null) Code(s.code)
                }
            }
        }
        Spacer(Modifier.height(Space.xl))
        CardTitle("Not a programmer?")
        Text("Neither is the person who started Panko. Give this file to a coding assistant and tell it what you want changed. It explains the whole project.",
            style = Panko.type.body, color = c.text, modifier = Modifier.padding(top = Space.xs))
        Code("github.com/drjozd/panko/blob/main/AGENTS.md")
        Text("The code is Apache 2.0: use it, change it, sell it, under your own name and logo. Only open what you own.",
            style = Panko.type.caption, color = c.textMuted, modifier = Modifier.padding(top = Space.l))
    }
}

/** Commands and addresses to copy. */
@Composable
private fun Code(text: String) {
    val c = Panko.colors
    SelectionContainer {
        Text(text, style = Panko.type.formula, color = c.text, modifier = Modifier.padding(top = Space.s).fillMaxWidth()
            .clip(RoundedCornerShape(10.dp)).background(c.surfaceRaised).padding(horizontal = Space.m, vertical = 10.dp))
    }
}

private val INSIDE = listOf("Processor and Bluetooth" to "DA14535", "Memory" to "64 KB", "Storage" to "512 KB", "Motion sensor" to "SC7A20",
    "Light sensor" to "green, red, infrared", "Battery" to "about 16 mAh")

private class DeeperStep(val title: String, val needs: String, val text: String, val code: String? = null)

private val STEPS = listOf(
    DeeperStep("Take your data", "Needs nothing", "Export, in Settings, gives you every reading as a plain table, plus the database itself."),
    DeeperStep("Check our maths", "Needs a computer with Java 17", "The scores and estimates on these pages live in one folder, core, with their tests. Change a weight and see what breaks. No ring needed.",
        "git clone https://github.com/drjozd/panko\ngradle :core:test"),
    DeeperStep("Change the app", "Needs the Android tools", "Panko has a simulated ring and a made-up person inside, so you can build a new screen without owning a ring.", "gradle :app:assembleUsb"),
    DeeperStep("Change the ring", "Needs patience, and a spare ring", "The firmware is plain C and its tests run on your computer. Building one for a real ring also needs the chip maker's free kit. " +
        "A ring has no reset button and a bad build kills it for good, so read the safety rules first.", "make -C firmware test"),
    DeeperStep("Free something else", "Needs a cheap gadget you own", "Pick one that works but is stuck with a bad app. Listen, decode, rebuild, share."),
)
