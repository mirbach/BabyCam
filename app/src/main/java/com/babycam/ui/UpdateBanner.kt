package com.babycam.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.babycam.R
import com.babycam.update.ApkDownload
import com.babycam.update.UpdateCheck

/** Card on the home screen when GitHub has a newer BabyCam release. Shows nothing otherwise. */
@Composable
fun UpdateBanner(modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    LaunchedEffect(Unit) { UpdateCheck.refresh(ctx) }
    val update by UpdateCheck.available.collectAsStateWithLifecycle()
    val u = update ?: return
    val c = MaterialTheme.colorScheme
    var downloading by remember(u.version) { mutableStateOf(false) }

    Card(
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = c.surfaceContainerHigh, contentColor = c.onSurface),
        border = BorderStroke(1.dp, c.primary.copy(alpha = 0.45f)),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            Modifier.padding(start = 20.dp, end = 8.dp, top = 12.dp, bottom = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(
                    Modifier.size(40.dp).background(c.primary, RoundedCornerShape(14.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(painterResource(R.drawable.ic_update), null, tint = c.onPrimary, modifier = Modifier.size(22.dp))
                }
                Text(
                    stringResource(R.string.update_title, u.version),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = { UpdateCheck.dismiss(ctx, u) }) {
                    Icon(Icons.Filled.Close, stringResource(R.string.update_later), tint = c.onSurfaceVariant)
                }
            }
            Text(
                if (downloading) stringResource(R.string.update_downloading_text, u.version)
                else stringResource(R.string.update_text, u.installed),
                style = MaterialTheme.typography.bodyMedium,
                color = c.onSurfaceVariant,
                modifier = Modifier.padding(end = 12.dp),
            )
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = {
                        if (u.apkUrl != null && ApkDownload.start(ctx, u)) downloading = true
                        else openLink(ctx, u.apkUrl ?: u.pageUrl)
                    },
                    enabled = !downloading,
                    shape = MaterialTheme.shapes.small,
                ) {
                    Text(stringResource(
                        when {
                            downloading -> R.string.update_downloading
                            u.apkUrl != null -> R.string.update_download_now
                            else -> R.string.update_download
                        }
                    ))
                }
                TextButton(onClick = { openLink(ctx, u.pageUrl) }) {
                    Text(stringResource(R.string.update_whats_new))
                }
            }
        }
    }
}

private fun openLink(ctx: Context, url: String) {
    try {
        ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: ActivityNotFoundException) {
        // No browser installed: nothing sensible to do.
    }
}
