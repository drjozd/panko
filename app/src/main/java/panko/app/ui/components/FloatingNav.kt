package panko.app.ui.components

import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.Spring
import androidx.compose.animation.scaleOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.zIndex
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import panko.app.R
import panko.app.ui.theme.Panko

/** One destination in [FloatingNav]. */
data class NavItem(val label: String, @DrawableRes val icon: Int, @DrawableRes val iconSelected: Int)

/** How much room the floating bar takes at the bottom (bar + its margin), not counting the gesture inset. */
val FloatingNavHeight: Dp = 60.dp + 12.dp + Space.m

/** Bottom padding a scrolling page needs so its last item clears the floating bar. */
@Composable
fun floatingNavClearance(): Dp = FloatingNavHeight + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

/**
 * The bottom navigation as a dark pill that floats over the page: the current tab widens to show its name, the
 * others are icons. An optional round button sits beside it (Today's "add a tag"). Light pages get an ink-dark
 * bar; in the dark theme it's a raised surface with a hairline, so it still stands off the background.
 */
@Composable
fun FloatingNav(items: List<NavItem>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier,
                action: NavItem? = null, onAction: () -> Unit = {}) {
    val c = Panko.colors
    val bar = if (c.isDark) Color(0xFF2E2629) else c.text
    val ink = if (c.isDark) c.text else c.background
    val shape = RoundedCornerShape(30.dp)
    BoxWithConstraints(modifier.fillMaxWidth().padding(horizontal = Space.m)
        .padding(bottom = Space.m + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding())) {
    // a narrow phone or large text: the current tab keeps its highlight but drops its name, so nothing gets squeezed
    val fontScale = androidx.compose.ui.platform.LocalDensity.current.fontScale
    // the current tab's name is roughly 7.5 dp a letter at this size
    val labelW = (items.getOrNull(selected)?.label?.length ?: 8) * 7.5f * fontScale
    val needed = 12.dp + 48.dp * items.size + 8.dp + labelW.dp + (if (action != null) 68.dp else 0.dp)
    val labels = maxWidth >= needed && fontScale <= 1.3f
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier.shadow(12.dp, shape, ambientColor = Color.Black.copy(alpha = 0.25f), spotColor = Color.Black.copy(alpha = 0.25f))
                .clip(shape).background(bar)
                .then(if (c.isDark) Modifier.border(1.dp, c.outline, shape) else Modifier)
                .height(60.dp).padding(horizontal = 6.dp).selectableGroup(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            items.forEachIndexed { i, item -> NavButton(item, i == selected, ink, labels) { onSelect(i) } }
        }
        // the + grows out of the bar's edge: its slot widens (so the bar glides aside instead of jumping) while the
        // button slides out from behind the bar and scales up; leaving Today runs it in reverse
        var last by remember { mutableStateOf(action) }
        if (action != null) last = action
        val grow = spring<androidx.compose.ui.unit.IntSize>(dampingRatio = 0.85f, stiffness = Spring.StiffnessMediumLow)
        val glide = spring<androidx.compose.ui.unit.IntOffset>(dampingRatio = 0.85f, stiffness = Spring.StiffnessMediumLow)
        AnimatedVisibility(
            visible = action != null,
            // under the pill (zIndex), unclipped, so the button slides out from behind its rounded end, shadow intact
            modifier = Modifier.zIndex(-1f),
            enter = expandHorizontally(grow, expandFrom = Alignment.Start, clip = false) +
                slideInHorizontally(glide) { -it } +
                scaleIn(spring(dampingRatio = 0.9f, stiffness = Spring.StiffnessMediumLow), initialScale = 0.4f) + fadeIn(tween(160)),
            exit = shrinkHorizontally(spring(stiffness = Spring.StiffnessMedium), shrinkTowards = Alignment.Start, clip = false) +
                slideOutHorizontally(spring(stiffness = Spring.StiffnessMedium)) { -it } +
                scaleOut(spring(stiffness = Spring.StiffnessMedium), targetScale = 0.4f) + fadeOut(tween(120)),
        ) {
            val a = last ?: return@AnimatedVisibility
            // the gap travels with the button, so nothing is left behind while it grows or shrinks
            Row {
                Spacer(Modifier.width(Space.s))
                Box(
                    Modifier.shadow(12.dp, CircleShape, ambientColor = Color.Black.copy(alpha = 0.25f), spotColor = Color.Black.copy(alpha = 0.25f))
                        .size(60.dp).clip(CircleShape).background(c.primary)
                        // a tap on the button while it leaves Today does nothing
                        .clickable(role = Role.Button, onClickLabel = a.label, onClick = { if (action != null) onAction() })
                        .semantics { contentDescription = a.label },
                    contentAlignment = Alignment.Center,
                ) { PankoIcon(a.icon, null, tint = c.onPrimary, size = 26.dp) }
            }
        }
    }
    }
}

@Composable
private fun NavButton(item: NavItem, on: Boolean, ink: Color, labels: Boolean, onClick: () -> Unit) {
    val bg by animateColorAsState(if (on) ink.copy(alpha = 0.16f) else Color.Transparent, label = "navBg")
    val showLabel = on && labels
    Row(
        Modifier.height(48.dp).widthIn(min = 48.dp).clip(RoundedCornerShape(24.dp)).background(bg)
            .selectable(selected = on, role = Role.Tab, onClick = onClick)
            // the name is read once: from the visible label when shown, otherwise from here
            .semantics(mergeDescendants = true) { if (!showLabel) contentDescription = item.label }
            .padding(horizontal = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        PankoIcon(if (on) item.iconSelected else item.icon, null, tint = if (on) ink else ink.copy(alpha = 0.62f), size = 22.dp)
        AnimatedVisibility(showLabel, enter = expandHorizontally(spring()) + fadeIn(), exit = shrinkHorizontally(spring()) + fadeOut()) {
            Row {
                Spacer(Modifier.width(8.dp))
                Text(item.label, style = Panko.type.label.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Bold), color = ink, maxLines = 1)
            }
        }
    }
}
