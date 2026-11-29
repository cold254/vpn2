@file:OptIn(ExperimentalMaterial3Api::class)
package com.coldplay.sshtunnel

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Flat, outlined surface used for every grouped block in the app. */
@Composable
fun Panel(modifier: Modifier = Modifier, onClick: (() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    val shape = MaterialTheme.shapes.medium
    val colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    val border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    if (onClick == null) {
        Card(modifier = modifier, shape = shape, colors = colors, border = border) {
            Column(Modifier.padding(16.dp), content = content)
        }
    } else {
        Card(onClick = onClick, modifier = modifier, shape = shape, colors = colors, border = border) {
            Column(Modifier.padding(16.dp), content = content)
        }
    }
}

@Composable
fun NavRow(title: String, summary: String, onClick: () -> Unit) {
    Panel(Modifier.fillMaxWidth(), onClick) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(
                    summary, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis
                )
            }
            Text("›", style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
fun SectionLabel(text: String) {
    Text(
        text, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 8.dp)
    )
}

@Composable
fun Field(
    key: String, label: String, kb: KeyboardType = KeyboardType.Text, secret: Boolean = false,
    single: Boolean = true, mono: Boolean = false, hint: String? = null
) {
    val ctx = LocalContext.current
    val style = if (mono) LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace, fontSize = 12.sp) else LocalTextStyle.current
    OutlinedTextField(
        value = Store.p[key] ?: "",
        onValueChange = { Store.p[key] = it; Store.save(ctx) },
        label = { Text(label) },
        singleLine = single,
        minLines = if (single) 1 else 4,
        textStyle = style,
        shape = MaterialTheme.shapes.small,
        supportingText = if (hint == null) null else { { Text(hint) } },
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = kb),
        modifier = Modifier.fillMaxWidth()
    )
}

@Composable
fun SwitchRow(key: String, title: String, subtitle: String? = null) {
    val ctx = LocalContext.current
    Panel(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                if (subtitle != null) {
                    Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Switch(checked = Store.p[key] == "true", onCheckedChange = { Store.p[key] = it.toString(); Store.save(ctx) })
        }
    }
}

@Composable
fun PowerGlyph(color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val s = size.minDimension
        val stroke = s * 0.11f
        val r = s * 0.34f
        drawArc(
            color = color, startAngle = -58f, sweepAngle = 296f, useCenter = false,
            topLeft = Offset(center.x - r, center.y - r + s * 0.04f), size = Size(2 * r, 2 * r),
            style = Stroke(width = stroke, cap = StrokeCap.Round)
        )
        drawLine(
            color = color, start = Offset(center.x, center.y - r * 1.15f),
            end = Offset(center.x, center.y - r * 0.05f), strokeWidth = stroke, cap = StrokeCap.Round
        )
    }
}

@Composable
fun LogGlyph() {
    val c = LocalContentColor.current
    Canvas(Modifier.size(24.dp)) {
        val w = size.width; val h = size.height
        listOf(0.28f to 0.8f, 0.5f to 0.62f, 0.72f to 0.8f).forEach { (y, x2) ->
            drawLine(c, Offset(w * 0.2f, h * y), Offset(w * x2, h * y), strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
        }
    }
}
