package panko.app.ui.components

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.annotation.DrawableRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import panko.app.R
import panko.app.ui.theme.Panko

/** Spacing scale. Everything is a multiple of 4. */
object Space {
    val xs = 4.dp
    val s = 8.dp
    val m = 12.dp
    val l = 16.dp
    val xl = 20.dp
    val xxl = 28.dp
    /** Screen side margins. */
    val gutter = 20.dp
}

/**
 * One section of a page: a hairline, air, then the content on the page itself. No box, so what belongs together is
 * said by distance. A section that has to stand off the page (a console, a warning) passes a [color] and is filled,
 * and so is one that is pressed as a whole ([onClick]).
 */
@Composable
fun PankoCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    onClickLabel: String? = null,
    padding: PaddingValues = PaddingValues(Space.xl),
    color: Color = Color.Unspecified,
    content: @Composable ColumnScope.() -> Unit,
) {
    // a section you can press (a ring to choose in the setup steps) is always filled, so it reads as a button
    if (onClick != null) {
        Column(modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(if (color != Color.Unspecified) color else Panko.colors.surfaceRaised)
            .clickable(role = Role.Button, onClickLabel = onClickLabel, onClick = onClick).padding(padding), content = content)
        return
    }
    if (color != Color.Unspecified) {
        Column(modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(color).padding(padding), content = content)
        return
    }
    Column(modifier.fillMaxWidth()) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(Panko.colors.outline))
        Column(Modifier.fillMaxWidth().padding(top = padding.calculateTopPadding(), bottom = (padding.calculateBottomPadding() - Space.s).coerceAtLeast(0.dp)),
            content = content)
    }
}

/** How sure a number is. Drawn the same way everywhere: a crisp mark, a soft one, a hollow one. */
enum class Kind(val label: String) { MEASURED("Measured"), ESTIMATED("Estimated"), OURS("Our own score") }

@Composable
fun KindTag(kind: Kind, modifier: Modifier = Modifier) {
    val c = Panko.colors
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        androidx.compose.foundation.Canvas(Modifier.size(14.dp)) {
            when (kind) {
                Kind.MEASURED -> drawCircle(c.text, 5.dp.toPx())
                Kind.ESTIMATED -> drawCircle(androidx.compose.ui.graphics.Brush.radialGradient(0f to c.text, 0.35f to c.text.copy(alpha = 0.75f), 1f to c.text.copy(alpha = 0f),
                    radius = 7.dp.toPx()), 7.dp.toPx())
                Kind.OURS -> drawCircle(c.text, 4.5.dp.toPx(), style = androidx.compose.ui.graphics.drawscope.Stroke(1.75.dp.toPx()))
            }
        }
        Spacer(Modifier.width(6.dp))
        Text(kind.label, style = Panko.type.caption, color = c.textMuted, maxLines = 1)
    }
}

/**
 * How a number came to be, always in view: the sum itself, then what it was checked against and what it can't tell.
 */
@Composable
fun HowWeKnow(formula: String?, vararg rows: Pair<String, String>) {
    val c = Panko.colors
    Column(Modifier.fillMaxWidth().padding(top = Space.l).clip(RoundedCornerShape(14.dp)).background(c.surfaceRaised).padding(horizontal = Space.l, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(Space.s)) {
        Text("How we know", style = Panko.type.bodyStrong, color = c.text)
        if (formula != null) Text(formula, style = Panko.type.formula, color = c.text)
        for ((what, text) in rows) Row(Modifier.fillMaxWidth()) {
            Text(what, style = Panko.type.caption, color = c.textMuted, modifier = Modifier.width(76.dp).padding(end = Space.s))
            Text(text, style = Panko.type.caption, color = c.text, modifier = Modifier.weight(1f))
        }
    }
}

/** Tappable words: ink, underlined, with a full-height touch target. */
@Composable
fun LinkText(text: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Text(text, style = Panko.type.label.copy(textDecoration = androidx.compose.ui.text.style.TextDecoration.Underline), color = Panko.colors.text,
        modifier = modifier.minimumInteractiveComponentSize().clickable(role = Role.Button, onClick = onClick).padding(vertical = Space.xs))
}

/** Small label above a value, e.g. "Asleep" over "7 h 05 m". */
@Composable
fun Overline(text: String, modifier: Modifier = Modifier, color: Color = Panko.colors.textMuted) {
    Text(text, modifier = modifier, style = Panko.type.label, color = color)
}

/** The heading of a card. */
@Composable
fun CardTitle(text: String, modifier: Modifier = Modifier, trailing: String? = null, kind: Kind? = null) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(text, style = Panko.type.title, color = Panko.colors.text, modifier = Modifier.weight(1f))
        if (trailing != null) Text(trailing, style = Panko.type.caption, color = Panko.colors.textMuted)
        if (kind != null) KindTag(kind, Modifier.padding(start = Space.m))
    }
}

@Composable
fun PankoIcon(@DrawableRes id: Int, contentDescription: String?, modifier: Modifier = Modifier, tint: Color = Panko.colors.text, size: Dp = 22.dp) {
    Icon(painterResource(id), contentDescription, modifier.size(size), tint = tint)
}

/** Title row of a screen with optional trailing content (status pill, buttons). */
@Composable
fun ScreenHeader(title: String, subtitle: String? = null, trailing: @Composable RowScope.() -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(top = Space.s, bottom = Space.xs), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            if (subtitle != null) Text(subtitle, style = Panko.type.label, color = Panko.colors.textMuted)
            Text(title, style = Panko.type.headline, color = Panko.colors.text)
        }
        trailing()
    }
}

/** Title row of a full-screen page: back button, title, optional trailing control. */
@Composable
fun PageHeader(title: String, back: () -> Unit, trailing: @Composable RowScope.() -> Unit = {}) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        RoundIconButton(R.drawable.ic_arrow_back, "Back", onClick = back)
        Spacer(Modifier.width(Space.l))
        Text(title, style = Panko.type.headline, color = Panko.colors.text, modifier = Modifier.weight(1f))
        trailing()
    }
}

/** A round 48 dp icon button on a tinted background. */
@Composable
fun RoundIconButton(@DrawableRes icon: Int, label: String, enabled: Boolean = true, onClick: () -> Unit) {
    val c = Panko.colors
    Box(
        // disabled: no filled circle, so it doesn't look tappable
        Modifier.size(48.dp).clip(CircleShape).background(if (enabled) c.surfaceRaised else Color.Transparent)
            .clickable(enabled = enabled, onClickLabel = label, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) { PankoIcon(icon, null, tint = if (enabled) c.text else c.textFaint, size = 22.dp) }
}

/** "‹  Last night  ›" — steps through days. */
@Composable
fun DayStepper(title: String, subtitle: String?, canGoForward: Boolean, onPrevious: () -> Unit, onNext: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = Space.xs), verticalAlignment = Alignment.CenterVertically) {
        RoundIconButton(R.drawable.ic_chevron_left, "Previous day", onClick = onPrevious)
        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(title, style = Panko.type.title, color = Panko.colors.text)
            if (subtitle != null) Text(subtitle, style = Panko.type.caption, color = Panko.colors.textMuted)
        }
        RoundIconButton(R.drawable.ic_chevron_right, "Next day", enabled = canGoForward, onClick = onNext)
    }
}

/** A tinted chip with an optional dot or icon, for status ("Connected · 87%") and labels ("Estimated"). */
@Composable
fun Pill(text: String, color: Color = Panko.colors.textMuted, background: Color = Panko.colors.surfaceRaised,
         @DrawableRes icon: Int? = null, dot: Boolean = false, dotColor: Color = color, onClick: (() -> Unit)? = null) {
    Row(
        // tappable pills get a full 48 dp touch target around the visible chip
        (if (onClick != null) Modifier.minimumInteractiveComponentSize() else Modifier)
            .clip(RoundedCornerShape(50)).background(background)
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .heightIn(min = 34.dp).padding(horizontal = Space.m),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (dot) { Box(Modifier.size(8.dp).clip(CircleShape).background(dotColor)); Spacer(Modifier.width(Space.s)) }
        if (icon != null) { PankoIcon(icon, null, tint = color, size = 16.dp); Spacer(Modifier.width(6.dp)) }
        Text(text, style = Panko.type.label, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Number over label. The metric's [color] is a short bar above the number, which itself stays ink. */
@Composable
fun Stat(value: String, label: String, modifier: Modifier = Modifier, color: Color? = null) {
    Column(modifier) {
        if (color != null) { Box(Modifier.width(22.dp).height(4.dp).clip(RoundedCornerShape(2.dp)).background(color)); Spacer(Modifier.height(6.dp)) }
        Text(value, style = Panko.type.numberSmall, color = Panko.colors.text, maxLines = 1)
        Text(label, style = Panko.type.caption, color = Panko.colors.textMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
fun StatRow(vararg stats: Triple<String, String, Color?>) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.s), verticalAlignment = Alignment.Bottom) {
        for ((v, l, col) in stats) Stat(v, l, Modifier.weight(1f), col)
    }
}

@Composable
fun PrimaryButton(text: String, modifier: Modifier = Modifier, @DrawableRes icon: Int? = null, enabled: Boolean = true, onClick: () -> Unit) {
    Button(onClick, modifier.heightIn(min = 52.dp), enabled = enabled, shape = RoundedCornerShape(14.dp),
        colors = ButtonDefaults.buttonColors(containerColor = Panko.colors.primary, contentColor = Panko.colors.onPrimary),
        contentPadding = PaddingValues(horizontal = Space.xl)) {
        if (icon != null) { PankoIcon(icon, null, tint = Panko.colors.onPrimary, size = 20.dp); Spacer(Modifier.width(Space.s)) }
        Text(text, style = Panko.type.bodyStrong)
    }
}

@Composable
fun SecondaryButton(text: String, modifier: Modifier = Modifier, @DrawableRes icon: Int? = null, tint: Color = Panko.colors.text,
                    enabled: Boolean = true, onClick: () -> Unit) {
    OutlinedButton(onClick, modifier.heightIn(min = 52.dp), enabled = enabled, shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, Panko.colors.outline),
        colors = ButtonDefaults.outlinedButtonColors(containerColor = Panko.colors.surfaceRaised, contentColor = tint),
        contentPadding = PaddingValues(horizontal = Space.l)) {
        if (icon != null) { PankoIcon(icon, null, tint = tint, size = 20.dp); Spacer(Modifier.width(Space.s)) }
        Text(text, style = Panko.type.bodyStrong, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** A tappable settings row: title, optional description, value on the right. */
@Composable
fun SettingRow(title: String, value: String? = null, description: String? = null, @DrawableRes icon: Int? = null,
               valueColor: Color = Panko.colors.text, @DrawableRes valueIcon: Int? = null, chevron: Boolean = true,
               /** Tapping explains how the value is worked out (an ⓘ by the title instead of a chevron). */
               explains: Boolean = false, onClick: (() -> Unit)? = null) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp)
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .padding(vertical = Space.s),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) { PankoIcon(icon, null, tint = Panko.colors.textMuted); Spacer(Modifier.width(Space.l)) }
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, style = Panko.type.body, color = Panko.colors.text)
                if (explains) { Spacer(Modifier.width(6.dp)); PankoIcon(R.drawable.ic_info, "How is this worked out?", tint = Panko.colors.textFaint, size = 16.dp) }
            }
            if (description != null) Text(description, style = Panko.type.caption, color = Panko.colors.textMuted)
        }
        if (value != null) {
            Spacer(Modifier.width(Space.m))
            // a warning value also gets an icon, so it isn't carried by colour alone
            if (valueIcon != null) { PankoIcon(valueIcon, null, tint = valueColor, size = 18.dp); Spacer(Modifier.width(Space.xs)) }
            Text(value, style = Panko.type.body, color = valueColor, maxLines = 1)
        }
        if (onClick != null && chevron && !explains) { Spacer(Modifier.width(Space.xs)); PankoIcon(R.drawable.ic_chevron_right, null, tint = Panko.colors.textFaint, size = 20.dp) }
    }
}

@Composable
fun SwitchRow(title: String, checked: Boolean, description: String? = null, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp)
            .clickable(enabled = enabled, role = Role.Switch) { onChange(!checked) }
            .padding(vertical = Space.s),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = Panko.type.body, color = if (enabled) Panko.colors.text else Panko.colors.textFaint)
            if (description != null) Text(description, style = Panko.type.caption, color = Panko.colors.textMuted)
        }
        Spacer(Modifier.width(Space.m))
        PankoSwitch(checked, enabled)
    }
}

@Composable
fun PankoSwitch(checked: Boolean, enabled: Boolean = true, onChange: ((Boolean) -> Unit)? = null, modifier: Modifier = Modifier) {
    Switch(checked, onChange, modifier, enabled = enabled, colors = SwitchDefaults.colors(
            checkedTrackColor = Panko.colors.primary, checkedThumbColor = Panko.colors.onPrimary, checkedBorderColor = Panko.colors.primary,
            uncheckedTrackColor = Panko.colors.surfaceRaised, uncheckedBorderColor = Panko.colors.outline,
            uncheckedThumbColor = Panko.colors.textMuted))
}

/** Thin divider between rows inside a card. */
@Composable
fun Hairline(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().padding(vertical = 2.dp).height(1.dp).background(Panko.colors.outline))
}

/** Centred message with an icon, for "nothing here yet" states. Always says why and what to do. */
@Composable
fun EmptyState(@DrawableRes icon: Int, title: String, body: String, action: (@Composable () -> Unit)? = null) {
    Column(Modifier.fillMaxWidth().padding(vertical = Space.s), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(56.dp).clip(CircleShape).background(Panko.colors.surfaceRaised), contentAlignment = Alignment.Center) {
            PankoIcon(icon, null, tint = Panko.colors.textMuted, size = 26.dp)
        }
        Spacer(Modifier.height(Space.m))
        Text(title, style = Panko.type.title, color = Panko.colors.text)
        Spacer(Modifier.height(Space.xs))
        Text(body, style = Panko.type.body, color = Panko.colors.textMuted, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        if (action != null) { Spacer(Modifier.height(Space.l)); action() }
    }
}

/** A coloured note (warning or tip) with an icon. */
@Composable
fun Callout(text: String, title: String? = null, @DrawableRes icon: Int = R.drawable.ic_info, color: Color = Panko.colors.warn) {
    val c = Panko.colors
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(color.copy(alpha = if (c.isDark) 0.12f else 0.10f)).padding(Space.l)) {
        PankoIcon(icon, null, tint = color, size = 20.dp)
        Spacer(Modifier.width(Space.m))
        Column {
            if (title != null) Text(title, style = Panko.type.bodyStrong, color = c.text)
            Text(text, style = Panko.type.label, color = c.textMuted)
        }
    }
}


/**
 * A tab's title with its day stepper beside it, in one row: "Sleep            ‹ Last night ›". The tabs fit one
 * screen, so the stepper doesn't get a row of its own.
 */
@androidx.compose.runtime.Composable
fun TabHeader(title: String, day: String?, daySub: String?, canGoForward: Boolean, onPrevious: () -> Unit, onNext: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = Space.s), verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = Panko.type.headline, color = Panko.colors.text,
            modifier = Modifier.weight(1f).pointerInput(Unit) { detectTapGestures(onLongPress = { panko.app.ui.Festive.start() }) })
        if (day != null) {
            RoundIconButton(R.drawable.ic_chevron_left, "Previous day", onClick = onPrevious)
            Column(Modifier.widthIn(min = 92.dp).padding(horizontal = Space.xs), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(day, style = Panko.type.bodyStrong, color = Panko.colors.text, maxLines = 1)
                if (daySub != null) Text(daySub, style = Panko.type.caption, color = Panko.colors.textMuted, maxLines = 1)
            }
            RoundIconButton(R.drawable.ic_chevron_right, "Next day", enabled = canGoForward, onClick = onNext)
        }
    }
}
