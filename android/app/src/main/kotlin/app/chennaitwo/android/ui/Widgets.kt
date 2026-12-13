package app.chennaitwo.android.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** The website's rounded 10px bordered card with a bold 15px title. */
@Composable
fun Section(title: String?, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val t = LocalTokens.current
    Column(
        modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(t.surface).border(1.dp, t.line, RoundedCornerShape(10.dp)).padding(start = 14.dp, end = 14.dp, top = 13.dp, bottom = 14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (title != null) Text(title, style = MaterialTheme.typography.titleMedium)
        content()
    }
}

@Composable
fun Hint(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier, style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.5.sp), color = LocalTokens.current.muted)

/** A bold small label above a bordered input, like the website's `label > input`. */
@Composable
fun Field(
    label: String?,
    value: String,
    onChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "",
    prefix: String? = null,
    keyboard: KeyboardOptions = KeyboardOptions.Default,
    actions: KeyboardActions = KeyboardActions.Default,
    enabled: Boolean = true,
) {
    val t = LocalTokens.current
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (label != null) Text(label, style = MaterialTheme.typography.labelMedium.copy(fontSize = 13.sp), color = t.inkSoft)
        Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).clip(RoundedCornerShape(8.dp)).border(1.dp, t.border, RoundedCornerShape(8.dp)).background(t.surface)) {
            if (prefix != null) {
                Box(Modifier.heightIn(min = 44.dp).background(MaterialTheme.colorScheme.surfaceVariant).padding(horizontal = 12.dp), Alignment.Center) {
                    Text(prefix, style = MaterialTheme.typography.labelMedium.copy(fontSize = 15.sp), color = t.inkSoft)
                }
            }
            BasicTextField(
                value = value,
                onValueChange = onChange,
                enabled = enabled,
                singleLine = true,
                textStyle = TextStyle(color = MaterialTheme.colorScheme.onSurface, fontSize = 16.sp),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                keyboardOptions = keyboard,
                keyboardActions = actions,
                visualTransformation = VisualTransformation.None,
                modifier = Modifier.weight(1f),
                decorationBox = { inner ->
                    Box(Modifier.padding(horizontal = 10.dp, vertical = 10.dp), Alignment.CenterStart) {
                        if (value.isEmpty() && placeholder.isNotEmpty()) Text(placeholder, fontSize = 16.sp, color = t.muted.copy(alpha = 0.8f), maxLines = 1)
                        inner()
                    }
                },
            )
        }
    }
}

/** A floating list under a field (the website's `.suggestions`). */
@Composable
fun Suggestions(items: List<String>, onPick: (Int) -> Unit, modifier: Modifier = Modifier) {
    if (items.isEmpty()) return
    val t = LocalTokens.current
    Column(
        modifier.fillMaxWidth().heightIn(max = 220.dp).clip(RoundedCornerShape(8.dp)).border(1.dp, t.border, RoundedCornerShape(8.dp)).background(t.surface).verticalScroll(rememberScrollState()),
    ) {
        items.forEachIndexed { i, s ->
            Text(s, Modifier.fillMaxWidth().clickable { onPick(i) }.padding(horizontal = 10.dp, vertical = 11.dp), fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** A select: a bordered box that unfolds its options in place, pushing the content below it down. */
@Composable
fun Select(label: String?, value: String, options: List<Pair<String, String>>, onPick: (String) -> Unit, modifier: Modifier = Modifier) {
    val t = LocalTokens.current
    var open by remember { mutableStateOf(false) }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (label != null) Text(label, style = MaterialTheme.typography.labelMedium.copy(fontSize = 13.sp), color = t.inkSoft)
        Row(
            Modifier.fillMaxWidth().heightIn(min = 44.dp).clip(RoundedCornerShape(8.dp)).border(1.dp, t.border, RoundedCornerShape(8.dp)).background(t.surface)
                .clickable { open = !open }.padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(options.firstOrNull { it.first == value }?.second ?: value, Modifier.weight(1f), fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(if (open) "▴" else "▾", color = t.muted)
        }
        AnimatedVisibility(open) {
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).border(1.dp, t.border, RoundedCornerShape(8.dp)).background(t.surface)) {
                options.forEach { (k, v) ->
                    Text(
                        v,
                        Modifier.fillMaxWidth().clickable { open = false; onPick(k) }.padding(horizontal = 10.dp, vertical = 12.dp),
                        fontSize = 14.sp,
                        fontWeight = if (k == value) FontWeight.Bold else FontWeight.Normal,
                        color = if (k == value) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }
    }
}

private val ButtonShape = RoundedCornerShape(8.dp)

@Composable
fun PrimaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val c = MaterialTheme.colorScheme
    Box(
        modifier.heightIn(min = 44.dp).clip(ButtonShape).background(c.primary.copy(alpha = if (enabled) 1f else 0.5f)).clickable(enabled = enabled, onClick = onClick).padding(horizontal = 14.dp),
        Alignment.Center,
    ) { Text(text, color = c.onPrimary.copy(alpha = if (enabled) 1f else 0.7f), fontWeight = FontWeight.SemiBold, fontSize = 14.sp, maxLines = 1) }
}

@Composable
fun PlainButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val t = LocalTokens.current
    Box(
        modifier.heightIn(min = 44.dp).clip(ButtonShape).background(t.surface).border(BorderStroke(1.dp, t.border), ButtonShape).clickable(enabled = enabled, onClick = onClick).padding(horizontal = 14.dp),
        Alignment.Center,
    ) { Text(text, color = MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled) 1f else 0.5f), fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
}

/** Underlined link-style button (the website's `button.link`). */
@Composable
fun LinkButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    Box(modifier.heightIn(min = 36.dp).clickable(enabled = enabled, onClick = onClick).padding(horizontal = 4.dp), Alignment.Center) {
        Text(text, color = MaterialTheme.colorScheme.primary, fontSize = 13.sp, style = TextStyle(textDecoration = androidx.compose.ui.text.style.TextDecoration.Underline))
    }
}

/** A small book/activate button next to a list row. */
@Composable
fun SmallButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val t = LocalTokens.current
    Box(
        modifier.heightIn(min = 36.dp).clip(RoundedCornerShape(8.dp)).background(t.surface).border(1.dp, t.border, RoundedCornerShape(8.dp)).clickable(onClick = onClick).padding(horizontal = 12.dp),
        Alignment.Center,
    ) { Text(text, fontSize = 12.sp) }
}

@Composable
fun Swatch(color: Color, modifier: Modifier = Modifier) = Box(modifier.size(10.dp).clip(RoundedCornerShape(50)).background(color))

/** The website's logo (favicon.svg): a rounded gradient square with the white mark. */
@Composable
fun BrandMark(size: androidx.compose.ui.unit.Dp = 30.dp, modifier: Modifier = Modifier) {
    val paths = remember {
        listOf(
            PathParser().parsePathString("M240 260.7 H262.3 A44.7 44.7 0 0 0 307 216 A91 91 0 1 0 261.5 294.8").toPath(),
            PathParser().parsePathString("M181 193 A37 37 0 1 1 240 217 L180 271 H254").toPath(),
        )
    }
    Canvas(modifier.size(size).clip(RoundedCornerShape(7.dp))) {
        val s = this.size.width / 288f
        withTransform({ scale(s, s, Offset.Zero); translate(-72f, -72f) }) {
            drawRoundRect(
                Brush.linearGradient(
                    0f to Color(0xFFD648BD), 0.3f to Color(0xFFE5195B), 0.72f to Color(0xFFE3164A), 1f to Color(0xFFEF5E22),
                    start = Offset(72f, 360f), end = Offset(360f, 72f),
                ),
                Offset(72f, 72f), androidx.compose.ui.geometry.Size(288f, 288f), CornerRadius(64f),
            )
            drawPath(paths[0], Color.White, style = Stroke(17f, cap = StrokeCap.Butt, join = StrokeJoin.Miter))
            withTransform({ translate(217f, 214f); scale(.82f, .82f, Offset.Zero); translate(-217f, -214f) }) {
                drawPath(paths[1], Color.White, style = Stroke(22f, join = StrokeJoin.Miter))
            }
        }
    }
}

val DefaultPad = PaddingValues(12.dp)
