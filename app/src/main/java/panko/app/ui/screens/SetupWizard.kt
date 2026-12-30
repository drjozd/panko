package panko.app.ui.screens

import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import panko.app.R
import panko.app.data.UserSettings
import panko.app.ring.RingScanner
import panko.app.ui.components.Callout
import panko.app.ui.components.Hairline
import panko.app.ui.components.PankoCard
import panko.app.ui.components.PankoIcon
import panko.app.ui.components.Pill
import panko.app.ui.components.PrimaryButton
import panko.app.ui.components.SecondaryButton
import panko.app.ui.components.Space
import panko.app.ui.components.SwitchRow
import panko.app.ui.theme.Panko
import kotlin.math.sin
import kotlin.random.Random

/** The setup wizard's pages, in order. */
enum class SetupStep { WELCOME, PERMISSIONS, RING, PROFILE, EXTRAS, DONE }

/** A permission's state: granted, can be asked for, or refused for good (only Android's settings can grant it now). */
enum class Grant { ALLOWED, ASK, BLOCKED }

enum class RingLink { NONE, CONNECTING, CONNECTED }

/** Everything the wizard shows; [panko.app.ui.FirstRun] fills it from the phone. */
data class SetupState(
    val step: SetupStep = SetupStep.WELCOME,
    val bluetooth: Grant = Grant.ASK,
    /** Android 11 and older ask for Location to scan for Bluetooth devices, not Nearby devices. */
    val bluetoothIsLocation: Boolean = false,
    /** Null where Android doesn't ask (12 and older). */
    val notifications: Grant? = Grant.ASK,
    val scan: RingScanner.State = RingScanner.State(),
    val chosen: RingScanner.Found? = null,
    val link: RingLink = RingLink.NONE,
    val battery: Int? = null,
    val simulated: Boolean = false,
    val user: UserSettings = UserSettings(),
    val healthConnect: Boolean = false,
    val healthConnectAvailable: Boolean = true,
    val backgroundAllowed: Boolean = false,
)

data class SetupActions(
    val next: () -> Unit = {},
    val back: () -> Unit = {},
    /** Skip the rest of setup: Panko opens as it is. */
    val skip: () -> Unit = {},
    val allowPermissions: () -> Unit = {},
    val scan: () -> Unit = {},
    val choose: (RingScanner.Found) -> Unit = {},
    val setSimulated: (Boolean) -> Unit = {},
    val saveProfile: (name: String?, age: Int?, male: Boolean, heightCm: Int?, weightKg: Int?) -> Unit = { _, _, _, _, _ -> },
    val setHealthConnect: (Boolean) -> Unit = {},
    val allowBackground: () -> Unit = {},
    val finish: () -> Unit = {},
)

/**
 * First-run setup, one short page at a time: welcome, permissions, find your ring, about you, extras, all set. Every
 * page can be skipped, and everything here can be changed later in Settings.
 */
@Composable
fun SetupWizard(s: SetupState, a: SetupActions, confettiAt: Float? = null) {
    val c = Panko.colors
    BackHandler(enabled = s.step != SetupStep.WELCOME && s.step != SetupStep.DONE, onBack = a.back)
    Column(Modifier.fillMaxSize().background(c.background).statusBarsPadding().navigationBarsPadding().imePadding()) {
        TopBar(s.step, a)
        val moving = panko.app.ui.components.animationsOn()
        AnimatedContent(s.step, Modifier.weight(1f), label = "setup", transitionSpec = {
            val forward = targetState.ordinal > initialState.ordinal
            if (!moving) androidx.compose.animation.EnterTransition.None togetherWith androidx.compose.animation.ExitTransition.None
            else (slideInHorizontally { if (forward) it / 4 else -it / 4 } + fadeIn()) togetherWith
                (slideOutHorizontally { if (forward) -it / 4 else it / 4 } + fadeOut())
        }) { step ->
            when (step) {
                SetupStep.WELCOME -> Welcome(a)
                SetupStep.PERMISSIONS -> Permissions(s, a)
                SetupStep.RING -> FindRing(s, a)
                SetupStep.PROFILE -> AboutYou(s.user, a)
                SetupStep.EXTRAS -> Extras(s, a)
                SetupStep.DONE -> AllSet(s, a, confettiAt, moving)
            }
        }
    }
}

@Composable
private fun TopBar(step: SetupStep, a: SetupActions) {
    val c = Panko.colors
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = Space.s), verticalAlignment = Alignment.CenterVertically) {
        val showBack = step != SetupStep.WELCOME && step != SetupStep.DONE
        Box(Modifier.size(48.dp).clip(CircleShape).then(if (showBack) Modifier.clickable(onClick = a.back) else Modifier), contentAlignment = Alignment.Center) {
            if (showBack) PankoIcon(R.drawable.ic_arrow_back, "Back", tint = c.text)
        }
        // progress: one segment per page between welcome and done
        Row(Modifier.weight(1f).padding(horizontal = Space.s), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (step != SetupStep.WELCOME && step != SetupStep.DONE) for (i in 1..4) {
                val on by animateFloatAsState(if (step.ordinal >= i) 1f else 0f, panko.app.ui.components.motion(tween(350)), label = "seg")
                Box(Modifier.weight(1f).height(5.dp).clip(RoundedCornerShape(3.dp)).background(c.surfaceRaised)) {
                    Box(Modifier.fillMaxWidth(on).height(5.dp).clip(RoundedCornerShape(3.dp)).background(c.primary))
                }
            }
        }
        Box(Modifier.width(72.dp), contentAlignment = Alignment.CenterEnd) {
            if (step != SetupStep.DONE) Text("Skip", Modifier.clip(RoundedCornerShape(12.dp)).clickable(onClick = a.skip).padding(horizontal = Space.m, vertical = Space.s),
                style = Panko.type.bodyStrong, color = c.textMuted)
        }
    }
}

/** A page: scrolling content, and the buttons pinned to the bottom. */
@Composable
private fun Page(buttons: @Composable ColumnScope.() -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = Space.gutter), content = content)
        Column(Modifier.fillMaxWidth().padding(horizontal = Space.gutter).padding(top = Space.m, bottom = Space.l),
            verticalArrangement = Arrangement.spacedBy(Space.s), content = buttons)
    }
}

@Composable
private fun Hero(@DrawableRes icon: Int, color: Color, title: String, body: String) {
    val c = Panko.colors
    Spacer(Modifier.height(Space.l))
    Box(Modifier.size(72.dp).clip(CircleShape).background(color.copy(alpha = if (c.isDark) 0.16f else 0.12f)), contentAlignment = Alignment.Center) {
        PankoIcon(icon, null, tint = color, size = 34.dp)
    }
    Spacer(Modifier.height(Space.xl))
    Text(title, style = Panko.type.headline, color = c.text, modifier = Modifier.semantics { heading() })
    Spacer(Modifier.height(Space.s))
    Text(body, style = Panko.type.body, color = c.textMuted)
    Spacer(Modifier.height(Space.xl))
}

@Composable
private fun TextLink(text: String, onClick: () -> Unit) {
    Text(text, Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable(onClick = onClick).padding(vertical = Space.m),
        style = Panko.type.bodyStrong, color = Panko.colors.textMuted, textAlign = TextAlign.Center)
}

// ---- pages ---------------------------------------------------------------------------------------

@Composable
private fun Welcome(a: SetupActions) {
    val c = Panko.colors
    Page(buttons = {
        LegalLine()
        PrimaryButton("Let's go", Modifier.fillMaxWidth(), onClick = a.next)
    }) {
        // the ring floats gently over a pink halo
        val y = if (panko.app.ui.components.animationsOn()) {
            val float = rememberInfiniteTransition(label = "float")
            float.animateFloat(0f, 1f, infiniteRepeatable(tween(2600, easing = LinearEasing), RepeatMode.Restart), label = "y").value
        } else 0f
        Box(Modifier.fillMaxWidth().height(230.dp), contentAlignment = Alignment.Center) {
            Box(Modifier.size(190.dp).clip(CircleShape).background(androidx.compose.ui.graphics.Brush.radialGradient(
                listOf(c.primary.copy(alpha = 0.22f), Color.Transparent))))
            Image(painterResource(ringPicture(panko.core.RingCatalog.Colour.BLACK)), "A Panko-compatible smart ring", Modifier.height(170.dp)
                .graphicsLayer { translationY = sin(y * 2 * Math.PI).toFloat() * 6.dp.toPx(); rotationZ = sin(y * 2 * Math.PI).toFloat() * 2f })
        }
        Logo(Modifier.height(44.dp))
        Spacer(Modifier.height(Space.l))
        Text("Hi! Let's get your ring set up.", style = Panko.type.headline, color = c.text, modifier = Modifier.semantics { heading() })
        Spacer(Modifier.height(Space.s))
        Text("It takes about a minute. Panko turns your ring into sleep, heart and activity insights, and a remote for your phone.",
            style = Panko.type.body, color = c.textMuted)
        Spacer(Modifier.height(Space.xl))
        Feature(R.drawable.ic_bedtime, c.sleep, "Sleep and readiness", "A score every morning, with the why behind it")
        Feature(R.drawable.ic_favorite, c.heart, "Heart, oxygen and more", "Resting heart rate, SpO2, trends that learn your normal")
        Feature(R.drawable.ic_back_hand, c.accent, "Gestures", "Knock to play music, take photos and more")
        Feature(R.drawable.ic_lock, c.ready, "Private by design", "No account, no cloud. Your data stays on this phone.")
    }
}

/** Panko's terms and privacy policy, on its public site (they open in the browser: Panko itself has no internet access). */
const val PRIVACY_URL = "https://drjozd.github.io/panko/privacy.html"
const val TERMS_URL = "https://drjozd.github.io/panko/agreement.html"
/** No tips: Panko points at a charity instead (Google Play allows in-app donation links only to tax-exempt charities). */
const val GIVE_URL = "https://usucap.io/give/panko"
const val GIVE_LINE = "If this usucapio saved you some trouble (and some money) consider supporting a cause"

@Composable
private fun LegalLine() {
    val c = Panko.colors
    val link = androidx.compose.ui.text.TextLinkStyles(androidx.compose.ui.text.SpanStyle(color = c.text,
        textDecoration = androidx.compose.ui.text.style.TextDecoration.Underline))
    val text = androidx.compose.ui.text.buildAnnotatedString {
        append("By continuing you agree to the ")
        pushLink(androidx.compose.ui.text.LinkAnnotation.Url(TERMS_URL, link)); append("terms"); pop()
        append(" and ")
        pushLink(androidx.compose.ui.text.LinkAnnotation.Url(PRIVACY_URL, link)); append("privacy policy"); pop()
        append(". Made by UsuCap.io.")
    }
    Text(text, Modifier.fillMaxWidth().padding(bottom = Space.xs), style = Panko.type.caption, color = c.textMuted, textAlign = TextAlign.Center)
}

@Composable
private fun Feature(@DrawableRes icon: Int, color: Color, title: String, body: String) {
    val c = Panko.colors
    Row(Modifier.fillMaxWidth().padding(vertical = Space.s), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(color.copy(alpha = if (c.isDark) 0.16f else 0.12f)), contentAlignment = Alignment.Center) {
            PankoIcon(icon, null, tint = color, size = 22.dp)
        }
        Spacer(Modifier.width(Space.l))
        Column {
            Text(title, style = Panko.type.bodyStrong, color = c.text)
            Text(body, style = Panko.type.caption, color = c.textMuted)
        }
    }
}

@Composable
private fun Permissions(s: SetupState, a: SetupActions) {
    val c = Panko.colors
    val needsAsk = s.bluetooth != Grant.ALLOWED || s.notifications == Grant.ASK
    Page(buttons = {
        when {
            s.bluetooth == Grant.BLOCKED -> PrimaryButton("Open Android settings", Modifier.fillMaxWidth(), onClick = a.allowPermissions)
            needsAsk -> PrimaryButton("Allow", Modifier.fillMaxWidth(), onClick = a.allowPermissions)
            else -> PrimaryButton("Continue", Modifier.fillMaxWidth(), onClick = a.next)
        }
        if (needsAsk) TextLink("Not now", a.next)
    }) {
        Hero(R.drawable.ic_bluetooth, c.oxygen, "Two quick permissions", "Android asks you to allow these. Panko only uses them for what's written here.")
        PankoCard(padding = androidx.compose.foundation.layout.PaddingValues(horizontal = Space.xl, vertical = Space.s)) {
            PermissionRow(R.drawable.ic_bluetooth, if (s.bluetoothIsLocation) "Location (for Bluetooth)" else "Nearby devices", s.bluetooth,
                if (s.bluetoothIsLocation) "Older Android versions need this to see Bluetooth devices. Panko never reads where you are."
                else "To find your ring and talk to it over Bluetooth. Panko never uses it to see where you are.", needed = true)
            if (s.notifications != null) {
                Hairline()
                PermissionRow(R.drawable.ic_notifications, "Notifications", s.notifications,
                    "The ring's status, your morning brief and the smart alarm. Pick which ones in Settings.", needed = false)
            }
        }
        if (s.bluetooth == Grant.BLOCKED) {
            Spacer(Modifier.height(Space.l))
            Callout("Android won't ask again. Open Android settings › Permissions and allow ${if (s.bluetoothIsLocation) "Location" else "Nearby devices"}.",
                "Bluetooth is switched off for Panko", icon = R.drawable.ic_warning)
        }
    }
}

@Composable
private fun PermissionRow(@DrawableRes icon: Int, title: String, grant: Grant, body: String, needed: Boolean) {
    val c = Panko.colors
    Row(Modifier.fillMaxWidth().padding(vertical = Space.m), verticalAlignment = Alignment.Top) {
        PankoIcon(icon, null, tint = c.textMuted, size = 22.dp, modifier = Modifier.padding(top = 2.dp))
        Spacer(Modifier.width(Space.l))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, style = Panko.type.bodyStrong, color = c.text, modifier = Modifier.weight(1f, fill = false))
                if (needed && grant != Grant.ALLOWED) { Spacer(Modifier.width(Space.s)); Pill("Needed", color = c.primary, background = c.primary.copy(alpha = 0.12f)) }
            }
            Text(body, style = Panko.type.caption, color = c.textMuted)
        }
        Spacer(Modifier.width(Space.m))
        if (grant == Grant.ALLOWED) Box(Modifier.size(28.dp).clip(CircleShape).background(c.good), contentAlignment = Alignment.Center) {
            PankoIcon(R.drawable.ic_check, "Allowed", tint = c.onPrimary, size = 18.dp)
        }
    }
}

@Composable
private fun FindRing(s: SetupState, a: SetupActions) {
    val c = Panko.colors
    val ready = s.link == RingLink.CONNECTED || s.simulated
    Page(buttons = {
        PrimaryButton(if (ready || s.chosen != null) "Continue" else "Skip for now", Modifier.fillMaxWidth(), onClick = a.next)
        if (!ready && s.chosen == null) TextLink("No ring yet? Try a simulated one") { a.setSimulated(true) }
        else if (s.simulated) TextLink("Use a real ring instead") { a.setSimulated(false) }
    }) {
        Hero(R.drawable.ic_trip_origin, c.primary, "Find your ring",
            "Put the ring next to the phone. If it's flat, pop it on its charger for a minute. Close any other ring app first: the ring talks to one app at a time.")
        when {
            s.simulated -> Callout("Panko will run on a made-up person's week, kept apart from your own data. Switch back any time in Settings.",
                "Simulated ring", icon = R.drawable.ic_info, color = c.sleep)
            s.chosen != null -> RingStatus(s)
            s.bluetooth != Grant.ALLOWED -> {
                Callout("Panko needs the ${if (s.bluetoothIsLocation) "Location" else "Nearby devices"} permission to look for your ring.",
                    icon = R.drawable.ic_bluetooth, color = c.warn)
                Spacer(Modifier.height(Space.m))
                SecondaryButton("Allow", Modifier.fillMaxWidth(), onClick = a.allowPermissions)
            }
            else -> ScanList(s.scan, a)
        }
    }
}

@Composable
private fun RingStatus(s: SetupState) {
    val c = Panko.colors
    val name = s.chosen?.let { it.model?.label ?: it.name } ?: "your ring"
    PankoCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            // the ring in its own colour, when it said which it is
            Image(painterResource(ringPicture(s.chosen?.model?.colour ?: panko.core.RingCatalog.Colour.BLACK)), null, Modifier.height(56.dp))
            Spacer(Modifier.width(Space.l))
            Column(Modifier.weight(1f)) {
                Text(name, style = Panko.type.title, color = c.text)
                Text(when (s.link) {
                    RingLink.CONNECTED -> "Connected" + (s.battery?.let { " · battery $it%" } ?: "")
                    else -> "Connecting… keep it close"
                }, style = Panko.type.label, color = if (s.link == RingLink.CONNECTED) c.good else c.textMuted)
            }
            if (s.link == RingLink.CONNECTED) Box(Modifier.size(32.dp).clip(CircleShape).background(c.good), contentAlignment = Alignment.Center) {
                PankoIcon(R.drawable.ic_check, null, tint = c.onPrimary, size = 20.dp)
            }
        }
        if (s.link != RingLink.CONNECTED) {
            Spacer(Modifier.height(Space.m))
            LinearProgressIndicator(Modifier.fillMaxWidth(), color = c.primary, trackColor = c.surfaceRaised)
        }
    }
    if (s.link != RingLink.CONNECTED) {
        Spacer(Modifier.height(Space.m))
        Text("You can carry on: Panko keeps connecting in the background.", style = Panko.type.caption, color = c.textMuted)
    }
}

/** The colours Kmart's rings come in, for the dot beside a ring in a list. The pale backdrop keeps a black ring visible in the dark theme. */
internal object RingSwatch {
    val BACKDROP = Color(0xFFECEDF0)
    fun of(colour: panko.core.RingCatalog.Colour): Color = when (colour) {
        panko.core.RingCatalog.Colour.BLACK -> Color(0xFF25262B)
        panko.core.RingCatalog.Colour.SILVER -> Color(0xFF9EA4AE)
        panko.core.RingCatalog.Colour.ROSE_GOLD -> Color(0xFFD4957F)
    }
}

@Composable
private fun ScanList(scan: RingScanner.State, a: SetupActions) {
    val c = Panko.colors
    val rings = scan.found.filter { it.likelyRing }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(when {
            scan.error != null -> scan.error
            rings.size > 1 -> "Tap your ring. Not sure which? Hold it against the phone."
            rings.isNotEmpty() -> "Tap your ring"
            scan.scanning -> "Looking for rings…"
            else -> "No ring found yet"
        }, style = Panko.type.bodyStrong, color = if (scan.error != null) c.bad else c.text, modifier = Modifier.weight(1f))
        if (!scan.scanning) Text("Scan again", Modifier.clip(RoundedCornerShape(12.dp)).clickable(onClick = a.scan).padding(Space.s),
            style = Panko.type.bodyStrong, color = c.primary)
    }
    Spacer(Modifier.height(Space.s))
    if (scan.scanning) LinearProgressIndicator(Modifier.fillMaxWidth().clip(RoundedCornerShape(2.dp)), color = c.primary, trackColor = c.surfaceRaised)
    Spacer(Modifier.height(Space.m))
    rings.forEach { f ->
        // a ring on factory firmware says its size and colour: that is the title, drawn in the ring's own colour
        val model = f.model
        PankoCard(Modifier.padding(bottom = Space.s), onClick = { a.choose(f) }, onClickLabel = "Connect to ${model?.label ?: f.name}",
            padding = androidx.compose.foundation.layout.PaddingValues(Space.l)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(44.dp).clip(CircleShape).background(if (model != null) RingSwatch.BACKDROP else c.primary.copy(alpha = 0.12f)),
                    contentAlignment = Alignment.Center) {
                    PankoIcon(R.drawable.ic_trip_origin, null, tint = model?.let { RingSwatch.of(it.colour) } ?: c.primary,
                        size = if (model != null) 28.dp else 22.dp)
                }
                Spacer(Modifier.width(Space.l))
                Column(Modifier.weight(1f)) {
                    Text(model?.label ?: f.name, style = Panko.type.bodyStrong, color = c.text)
                    Text(if (model != null) "${f.name} · ${f.detail}" else f.detail, style = Panko.type.caption, color = c.textMuted)
                }
                Text("Connect", style = Panko.type.bodyStrong, color = c.primary)
            }
        }
    }
    if (rings.isEmpty() && !scan.scanning && scan.error == null) Callout(
        if (scan.seenTotal == 0) "Nothing nearby. Check that Bluetooth is on; some phones also need Location switched on to see Bluetooth devices."
        else "Saw ${scan.seenTotal} Bluetooth devices, but no ring. If it's paired in the phone's Bluetooth settings, unpair it, close other ring apps and scan again.",
        icon = R.drawable.ic_info, color = c.textMuted)
}

@Composable
private fun AboutYou(u: UserSettings, a: SetupActions) {
    val c = Panko.colors
    var name by rememberSaveable { mutableStateOf(u.name ?: "") }
    var age by rememberSaveable { mutableStateOf(u.age?.toString() ?: "") }
    var male by rememberSaveable { mutableStateOf(u.male) }
    var height by rememberSaveable { mutableStateOf(u.heightCm?.toString() ?: "") }
    var weight by rememberSaveable { mutableStateOf(u.weightKg?.toString() ?: "") }
    val av = age.toIntOrNull()?.takeIf { it in 5..110 }
    val hv = height.toIntOrNull()?.takeIf { it in 100..230 }
    val wv = weight.toIntOrNull()?.takeIf { it in 30..250 }
    Page(buttons = {
        PrimaryButton("Continue", Modifier.fillMaxWidth()) { a.saveProfile(name.trim().ifBlank { null }, av, male, hv, wv); a.next() }
    }) {
        Hero(R.drawable.ic_person, c.sleep, "A little about you",
            "For calories, distance and heart-rate zones. All optional, and it never leaves this phone.")
        @Composable fun field(label: String, value: String, unit: String?, ok: Boolean, number: Boolean, set: (String) -> Unit) =
            OutlinedTextField(value, { set(if (number) it.filter(Char::isDigit).take(3) else it.take(30)) }, Modifier.fillMaxWidth().padding(bottom = Space.m),
                singleLine = true, label = { Text(label) }, suffix = unit?.let { { Text(it) } }, isError = value.isNotEmpty() && !ok,
                keyboardOptions = KeyboardOptions(keyboardType = if (number) KeyboardType.Number else KeyboardType.Text,
                    capitalization = if (number) KeyboardCapitalization.None else KeyboardCapitalization.Words, imeAction = ImeAction.Next),
                shape = RoundedCornerShape(16.dp),
                colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = c.primary, cursorColor = c.primary, focusedLabelColor = c.primary,
                    unfocusedBorderColor = c.outline))
        field("What should Panko call you?", name, null, true, false) { name = it }
        field("Age", age, "years", av != null, true) { age = it }
        Text("For the ring's calorie maths", style = Panko.type.caption, color = c.textMuted)
        Spacer(Modifier.height(Space.s))
        Row(Modifier.padding(bottom = Space.l), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            Pill("Male", color = if (male) c.onPrimary else c.text, background = if (male) c.primary else c.surfaceRaised) { male = true }
            Pill("Female", color = if (!male) c.onPrimary else c.text, background = if (!male) c.primary else c.surfaceRaised) { male = false }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(Space.m)) {
            Box(Modifier.weight(1f)) { field("Height", height, "cm", hv != null, true) { height = it } }
            Box(Modifier.weight(1f)) { field("Weight", weight, "kg", wv != null, true) { weight = it } }
        }
    }
}

@Composable
private fun Extras(s: SetupState, a: SetupActions) {
    val c = Panko.colors
    Page(buttons = { PrimaryButton("Continue", Modifier.fillMaxWidth(), onClick = a.next) }) {
        Hero(R.drawable.ic_tune, c.accent, "A couple of extras", "Both optional. You'll find them later in Settings too.")
        PankoCard(padding = androidx.compose.foundation.layout.PaddingValues(horizontal = Space.xl, vertical = Space.s)) {
            SwitchRow("Share with Health Connect", s.healthConnect,
                if (s.healthConnectAvailable) "Send sleep, heart rate, steps and more to Android's Health Connect, so your other health apps can use them. Panko only writes, never reads."
                else "Needs the Health Connect app. Switching this on opens the Play Store.",
                onChange = a.setHealthConnect)
            Hairline()
            Row(Modifier.fillMaxWidth().padding(vertical = Space.m), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Keep Panko running", style = Panko.type.body, color = c.text)
                    Text("So the ring syncs overnight and gestures work with the screen off. Uses very little battery.",
                        style = Panko.type.caption, color = c.textMuted)
                }
                Spacer(Modifier.width(Space.m))
                if (s.backgroundAllowed) Box(Modifier.size(28.dp).clip(CircleShape).background(c.good), contentAlignment = Alignment.Center) {
                    PankoIcon(R.drawable.ic_check, "Allowed", tint = c.onPrimary, size = 18.dp)
                } else Pill("Allow", color = c.onPrimary, background = c.primary, onClick = a.allowBackground)
            }
        }
    }
}

@Composable
private fun AllSet(s: SetupState, a: SetupActions, frozenAt: Float?, moving: Boolean) {
    val c = Panko.colors
    val name = s.user.name
    Box(Modifier.fillMaxSize()) {
        Page(buttons = { PrimaryButton("Start using Panko", Modifier.fillMaxWidth(), onClick = a.finish) }) {
            Spacer(Modifier.height(Space.xxl))
            val pop = remember { Animatable(if (frozenAt != null || !moving) 1f else 0f) }
            LaunchedEffect(Unit) { pop.animateTo(1f, androidx.compose.animation.core.spring(dampingRatio = 0.45f, stiffness = 300f)) }
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                Box(Modifier.size(96.dp).graphicsLayer { scaleX = pop.value; scaleY = pop.value }.clip(CircleShape).background(c.primary),
                    contentAlignment = Alignment.Center) { PankoIcon(R.drawable.ic_check, null, tint = c.onPrimary, size = 52.dp) }
            }
            Spacer(Modifier.height(Space.xxl))
            Text(if (name != null) "You're all set, $name!" else "You're all set!", style = Panko.type.headline, color = c.text,
                textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().semantics { heading() })
            Spacer(Modifier.height(Space.s))
            Text(if (s.simulated) "Panko restarts with the simulated ring. Have a look around." else "Here's what happens next.",
                style = Panko.type.body, color = c.textMuted, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(Space.xl))
            Tip(R.drawable.ic_bedtime, c.sleep, "Wear it tonight", "Your first sleep score is ready tomorrow morning.")
            Tip(R.drawable.ic_trip_origin, c.ready, "Ready learns you", "Readiness finds your normal over the first week of nights.")
            Tip(R.drawable.ic_back_hand, c.accent, "Gestures when you want them", "Calibrate them on the Gestures tab: it takes a minute.")
            if (s.chosen == null && !s.simulated)
                Tip(R.drawable.ic_bluetooth, c.oxygen, "No ring yet", "Find it any time from Today or Settings › Your ring.")
            Spacer(Modifier.height(Space.l))
            val uri = androidx.compose.ui.platform.LocalUriHandler.current
            PankoCard(onClick = { runCatching { uri.openUri(GIVE_URL) } }, onClickLabel = "Support a cause",
                padding = androidx.compose.foundation.layout.PaddingValues(Space.l), color = c.surfaceRaised) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    PankoIcon(R.drawable.ic_favorite, null, tint = c.heart, size = 22.dp)
                    Spacer(Modifier.width(Space.m))
                    Text(GIVE_LINE, style = Panko.type.label, color = c.textMuted, modifier = Modifier.weight(1f))
                    Spacer(Modifier.width(Space.s))
                    PankoIcon(R.drawable.ic_chevron_right, null, tint = c.textMuted, size = 20.dp)
                }
            }
        }
        if (moving || frozenAt != null) Confetti(frozenAt, Modifier.fillMaxSize())
    }
}

@Composable
private fun Tip(@DrawableRes icon: Int, color: Color, title: String, body: String) = Feature(icon, color, title, body)

/** A one-off burst of confetti in Panko's colours, falling and spinning, then gone. */
@Composable
private fun Confetti(frozenAt: Float?, modifier: Modifier) {
    val c = Panko.colors
    val colors = listOf(c.primary, c.sleep, c.ready, c.accent, c.oxygen, c.awake)
    val clock = remember { Animatable(frozenAt ?: 0f) }
    if (frozenAt == null) LaunchedEffect(Unit) { clock.animateTo(2.6f, tween(2600, easing = LinearEasing)) }
    val bits = remember {
        val r = Random(5)
        List(70) { floatArrayOf(r.nextFloat(), r.nextFloat() * 0.3f, (r.nextFloat() - 0.5f) * 0.6f, 0.9f + r.nextFloat() * 0.8f,
            r.nextFloat() * 360f, (r.nextFloat() - 0.5f) * 900f, r.nextFloat()) }
    }
    val t = clock.value
    if (t >= 2.6f) return
    Canvas(modifier) {
        bits.forEachIndexed { i, b ->
            // starts high and to the side, thrown up a little, then falls under gravity with drag
            val x = size.width * (0.5f + (b[0] - 0.5f) * 0.2f + b[2] * t)
            val y = size.height * (0.28f - b[1] - 0.5f * b[3] * t + 0.55f * t * t)
            val alpha = (1f - ((t - 1.8f) / 0.8f)).coerceIn(0f, 1f)
            val w = 7.dp.toPx(); val h = if (b[6] > 0.5f) 12.dp.toPx() else 7.dp.toPx()
            rotate(b[4] + b[5] * t, Offset(x, y)) {
                drawRect(colors[i % colors.size].copy(alpha = alpha), Offset(x - w / 2, y - h / 2), Size(w, h * (0.6f + 0.4f * kotlin.math.abs(sin(t * 6 + i)))))
            }
        }
    }
}

