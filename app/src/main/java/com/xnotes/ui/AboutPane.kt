package com.xnotes.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xnotes.R
import com.xnotes.platform.AppIcons
import com.xnotes.ui.icons.XnotesIcons
import com.xnotes.ui.theme.LocalPalette
import com.xnotes.ui.theme.toComposeColor

private const val MOAAZ_FACEBOOK = "https://www.facebook.com/share/1Com8he5Mr/?mibextid=wwXIfr"
private const val ABDELRAHMAN_FACEBOOK = "https://www.facebook.com/share/1GdrpJzaA6/?mibextid=wwXIfr"

/**
 * The About backstage pane: app identity plus the people behind it. It carries the app icon
 * picker, version copy and the developers' Facebook contact links; there is no account,
 * telemetry or feedback form involved. Back from here returns to Home.
 */
@Composable
fun AboutPane() {
    val palette = LocalPalette.current
    val ctx = LocalContext.current

    var icon by remember { mutableStateOf(AppIcons.current(ctx)) }
    var picking by remember { mutableStateOf(false) }
    val openPicker = remember { { picking = true } }
    val version = remember {
        runCatching {
            val pi = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
            val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) pi.longVersionCode else pi.versionCode.toLong()
            "${pi.versionName} ($code)"
        }.getOrDefault("")
    }

    fun open(url: String) {
        runCatching {
            ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(
            Modifier.widthIn(max = 420.dp).fillMaxWidth().padding(top = 16.dp, bottom = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            AppIconImage(icon, 72.dp, "Pixora", Modifier.holdForIconPicker(openPicker))
            Spacer(Modifier.height(16.dp))
            Text("Pixora", color = palette.text.toComposeColor(), fontWeight = FontWeight.Bold, fontSize = 24.sp)
            Spacer(Modifier.height(5.dp))
            Text(
                stringResource(R.string.app_tagline),
                color = palette.textDim.toComposeColor(), fontSize = 13.sp, textAlign = TextAlign.Center,
            )
            if (version.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                // Tap to copy, so a version string is easy to paste into a report.
                Tooltip(stringResource(R.string.copy_version)) {
                    Row(
                        Modifier.clickable { copyVersion(ctx, version) }.padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(stringResource(R.string.version_n, version), color = palette.textDim.toComposeColor(), fontSize = 12.sp)
                        Spacer(Modifier.width(6.dp))
                        Icon(XnotesIcons.copy, stringResource(R.string.copy_version), tint = palette.textDim.toComposeColor(), modifier = Modifier.size(12.dp))
                    }
                }
            }

            Spacer(Modifier.height(28.dp))
            Text(
                stringResource(R.string.about_developers),
                color = palette.text.toComposeColor(), fontWeight = FontWeight.Bold, fontSize = 16.sp,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                stringResource(R.string.about_us),
                color = palette.textDim.toComposeColor(), fontSize = 12.5.sp,
                lineHeight = 18.sp, textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(16.dp))

            DeveloperCard(
                initials = "MM",
                name = stringResource(R.string.developer_moaaz),
                role = stringResource(R.string.developer_role),
                url = MOAAZ_FACEBOOK,
                onOpen = ::open,
            )
            Spacer(Modifier.height(8.dp))
            DeveloperCard(
                initials = "AB",
                name = stringResource(R.string.developer_abdelrahman),
                role = stringResource(R.string.developer_role),
                url = ABDELRAHMAN_FACEBOOK,
                onOpen = ::open,
            )
            Spacer(Modifier.height(10.dp))
            Text(
                stringResource(R.string.about_contact),
                color = palette.textDim.toComposeColor(), fontSize = 11.5.sp, textAlign = TextAlign.Center,
            )
        }
    }
    if (picking) IconPicker(icon, onPick = { AppIcons.apply(ctx, it); icon = it }, onDismiss = { picking = false })
}

/** One developer card: name, role and a direct Facebook contact link. */
@Composable
private fun DeveloperCard(initials: String, name: String, role: String, url: String, onOpen: (String) -> Unit) {
    val palette = LocalPalette.current
    val shape = MaterialTheme.shapes.extraLarge
    val accentWash = Brush.linearGradient(
        listOf(palette.accent.toComposeColor(), palette.materialColors.tertiary.toComposeColor()),
    )
    Row(
        Modifier.fillMaxWidth()
            .clip(shape)
            .background(palette.paper.toComposeColor())
            .border(1.dp, palette.accentAlpha(55).toComposeColor(), shape)
            .clickable { onOpen(url) }
            .padding(horizontal = 14.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(42.dp).clip(CircleShape).background(accentWash),
            contentAlignment = Alignment.Center,
        ) {
            Text(initials, color = palette.onAccent.toComposeColor(), fontSize = 13.sp, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(name, color = palette.text.toComposeColor(), fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(2.dp))
            Text(role, color = palette.textDim.toComposeColor(), fontSize = 11.sp, lineHeight = 14.sp)
        }
        Spacer(Modifier.width(8.dp))
        Row(
            Modifier.clip(CircleShape).background(accentWash).padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                XnotesIcons.link,
                stringResource(R.string.about_open_facebook),
                tint = palette.onAccent.toComposeColor(),
                modifier = Modifier.size(13.dp),
            )
            Spacer(Modifier.width(4.dp))
            Text(
                stringResource(R.string.about_facebook),
                color = palette.onAccent.toComposeColor(),
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

private fun copyVersion(ctx: Context, version: String) {
    runCatching {
        val clip = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clip.setPrimaryClip(ClipData.newPlainText("Pixora version", "Pixora $version"))
        Toast.makeText(ctx, ctx.getString(R.string.version_copied), Toast.LENGTH_SHORT).show()
    }
}
