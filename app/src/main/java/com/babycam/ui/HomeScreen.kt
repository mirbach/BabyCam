package com.babycam.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.DrawableRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.babycam.AppIcons
import com.babycam.AppLanguage
import com.babycam.R
import com.babycam.pairing.PairingStore
import com.babycam.service.CameraStreamService
import com.babycam.service.ViewerService
import com.babycam.update.CheckResult
import com.babycam.update.UpdateCheck
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    onCamera: () -> Unit,
    onViewer: () -> Unit,
    onOpenWatch: () -> Unit,
    onSettings: () -> Unit,
    onLibrary: () -> Unit,
) {
    val cam by CameraStreamService.state.collectAsStateWithLifecycle()
    val viewer by ViewerService.state.collectAsStateWithLifecycle()
    val c = MaterialTheme.colorScheme
    NotificationPermissionRequest()
    val landscape = isLandscape()
    val ctx = LocalContext.current
    // Read again whenever Home comes back into view, e.g. after picking another icon in Settings.
    var appIcon by remember { mutableStateOf(AppIcons.current(ctx)) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { appIcon = AppIcons.current(ctx) }
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val pullState = rememberPullToRefreshState()
    var checking by remember { mutableStateOf(false) }
    val installed = remember { UpdateCheck.installedVersion(ctx).orEmpty() }
    val upToDateText = stringResource(R.string.update_up_to_date, installed)
    val failedText = stringResource(R.string.update_check_failed)

    Scaffold(containerColor = c.background, snackbarHost = { SnackbarHost(snackbar) }) { pad ->
        // Pull down to ask GitHub for a newer release right now.
        PullToRefreshBox(
            isRefreshing = checking,
            onRefresh = {
                checking = true
                scope.launch {
                    val result = try { UpdateCheck.refresh(ctx, force = true) } finally { checking = false }
                    when (result) {
                        CheckResult.UP_TO_DATE -> snackbar.showSnackbar(upToDateText)
                        CheckResult.FAILED -> snackbar.showSnackbar(failedText)
                        CheckResult.UPDATE_AVAILABLE -> Unit // The update card appears at the top.
                    }
                }
            },
            state = pullState,
            modifier = Modifier.scaffoldBody(pad).fillMaxSize(),
            indicator = {
                PullToRefreshDefaults.Indicator(
                    state = pullState,
                    isRefreshing = checking,
                    color = c.primary,
                    modifier = Modifier.align(Alignment.TopCenter),
                )
            },
        ) {
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                    .padding(horizontal = readableSidePadding(22.dp, maxContent = 900.dp), vertical = if (landscape) 16.dp else 24.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    // The launcher icon chosen in Settings > App icon, drawn the way the launcher shows it.
                    AppIconTile(appIcon, Modifier.size(44.dp), RoundedCornerShape(16.dp))
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.app_name), style = MaterialTheme.typography.titleLarge)
                        Text(
                            stringResource(R.string.home_this_phone, PairingStore.deviceName),
                            style = MaterialTheme.typography.bodySmall,
                            color = c.onSurfaceVariant,
                        )
                    }
                    Surface(
                        onClick = onSettings,
                        shape = CircleShape,
                        color = c.surfaceContainerHigh,
                        contentColor = c.primary,
                        modifier = Modifier.size(44.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(Icons.Filled.Settings, stringResource(R.string.settings_title), Modifier.size(20.dp))
                        }
                    }
                    LanguageButton()
                }
                RePairNotice()
                UpdateBanner()
                Text(
                    stringResource(R.string.home_question),
                    style = MaterialTheme.typography.headlineSmall,
                    modifier = Modifier.padding(top = 8.dp),
                )
                val cameraCard = @Composable { modifier: Modifier ->
                    RoleCard(
                        icon = R.drawable.ic_videocam,
                        title = stringResource(R.string.role_camera),
                        description = stringResource(R.string.role_camera_desc),
                        badge = if (cam.running) stringResource(R.string.badge_running) else null,
                        highlighted = true,
                        onClick = onCamera,
                        modifier = modifier,
                    )
                }
                val viewerCard = @Composable { modifier: Modifier ->
                    RoleCard(
                        icon = R.drawable.ic_smartphone,
                        title = stringResource(R.string.role_viewer),
                        description = stringResource(R.string.role_viewer_desc),
                        badge = if (viewer.active) stringResource(R.string.badge_watching) else null,
                        highlighted = false,
                        onClick = if (viewer.active) onOpenWatch else onViewer,
                        modifier = modifier,
                    )
                }
                if (landscape) {
                    // Side by side, the same height, so both roles fit on screen without scrolling.
                    Row(Modifier.height(IntrinsicSize.Max), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                        cameraCard(Modifier.weight(1f).fillMaxHeight())
                        viewerCard(Modifier.weight(1f).fillMaxHeight())
                    }
                } else {
                    cameraCard(Modifier.fillMaxWidth())
                    viewerCard(Modifier.fillMaxWidth())
                }
                LibraryTile(onOpen = onLibrary)
                Spacer(Modifier.size(4.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Icon(painterResource(R.drawable.ic_lock), null, tint = c.onSurfaceVariant, modifier = Modifier.size(18.dp))
                    Text(
                        stringResource(R.string.home_privacy),
                        style = MaterialTheme.typography.bodySmall,
                        color = c.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/** Round pill in the header showing the app language; opens the language picker. */
@Composable
private fun LanguageButton() {
    val c = MaterialTheme.colorScheme
    var open by remember { mutableStateOf(false) }
    // Changing the language recreates the screen, so reading it once is enough.
    val current = remember { AppLanguage.current() }
    Surface(
        onClick = { open = true },
        shape = CircleShape,
        color = c.surfaceContainerHigh,
        contentColor = c.onSurface,
        modifier = Modifier.height(44.dp),
    ) {
        Row(
            Modifier.padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                painterResource(R.drawable.ic_language), stringResource(R.string.language_change),
                tint = c.primary, modifier = Modifier.size(18.dp),
            )
            Text(
                stringResource(if (current == AppLanguage.SYSTEM) R.string.language_system_short else current.label),
                style = MaterialTheme.typography.labelLarge,
            )
        }
    }
    if (open) {
        LanguageDialog(
            current = current,
            onPick = {
                open = false
                if (it != current) AppLanguage.set(it)
            },
            onDismiss = { open = false },
        )
    }
}

@Composable
private fun LanguageDialog(current: AppLanguage, onPick: (AppLanguage) -> Unit, onDismiss: () -> Unit) {
    val c = MaterialTheme.colorScheme
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = c.surfaceContainerHigh,
        shape = MaterialTheme.shapes.extraLarge,
        icon = { Icon(painterResource(R.drawable.ic_language), null, tint = c.primary) },
        title = { Text(stringResource(R.string.language)) },
        text = {
            Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                AppLanguage.entries.forEach { lang ->
                    val selected = lang == current
                    Row(
                        Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium)
                            .background(if (selected) c.secondaryContainer else Color.Transparent)
                            .selectable(selected = selected, role = Role.RadioButton, onClick = { onPick(lang) })
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        RadioButton(
                            selected = selected,
                            onClick = null,
                            colors = RadioButtonDefaults.colors(selectedColor = c.primary, unselectedColor = c.outline),
                        )
                        Text(stringResource(lang.label), style = MaterialTheme.typography.titleMedium, color = c.onSurface)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun RoleCard(
    @DrawableRes icon: Int,
    title: String,
    description: String,
    badge: String?,
    highlighted: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = MaterialTheme.colorScheme
    Card(
        onClick = onClick,
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(
            containerColor = if (highlighted) c.surfaceContainerHigh else c.surfaceContainerLow,
            contentColor = c.onSurface,
        ),
        border = if (highlighted) null else BorderStroke(1.dp, c.outlineVariant),
        modifier = modifier,
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(52.dp).background(
                        if (highlighted) c.primary else c.secondaryContainer,
                        RoundedCornerShape(18.dp),
                    ),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painterResource(icon), null,
                        tint = if (highlighted) c.onPrimary else c.onSecondaryContainer,
                        modifier = Modifier.size(26.dp),
                    )
                }
                Spacer(Modifier.weight(1f))
                if (badge != null) {
                    Text(
                        badge,
                        style = MaterialTheme.typography.labelLarge,
                        color = c.onPrimary,
                        modifier = Modifier.background(c.primary, CircleShape).padding(horizontal = 12.dp, vertical = 5.dp),
                    )
                }
            }
            Text(title, style = MaterialTheme.typography.titleLarge)
            Text(description, style = MaterialTheme.typography.bodyMedium, color = c.onSurfaceVariant)
        }
    }
}

@Composable
private fun NotificationPermissionRequest() {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
    val ctx = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    LaunchedEffect(Unit) {
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
}

/** After the security update, older pairings are gone; tell the user once why and what to do. */
@Composable
private fun RePairNotice() {
    val show by PairingStore.rePairNotice.collectAsStateWithLifecycle()
    if (!show) return
    val c = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxWidth().background(c.surfaceContainerHigh, MaterialTheme.shapes.large).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(stringResource(R.string.repair_title), style = MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.repair_text), style = MaterialTheme.typography.bodyMedium, color = c.onSurfaceVariant)
        LineButton(stringResource(R.string.repair_ok), { PairingStore.dismissRePairNotice() }, Modifier.fillMaxWidth())
    }
}
