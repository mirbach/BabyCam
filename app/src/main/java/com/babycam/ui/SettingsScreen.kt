package com.babycam.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.babycam.R
import com.babycam.motion.ClipStore
import com.babycam.motion.MotionConfig
import com.babycam.motion.MotionPrefs
import com.babycam.service.ViewerService
import com.babycam.update.UpdateCheck

/**
 * Movement detection and recordings. The settings belong to the camera phone: they are changed here for this phone,
 * and, while watching, for the connected camera.
 */
@Composable
fun SettingsScreen(onBack: () -> Unit, onLocalRecordings: () -> Unit, onRemoteRecordings: () -> Unit) {
    val local by MotionPrefs.config.collectAsStateWithLifecycle()
    val viewer by ViewerService.state.collectAsStateWithLifecycle()
    val localClips by ClipStore.clips.collectAsStateWithLifecycle()
    val c = MaterialTheme.colorScheme

    Scaffold(
        containerColor = c.background,
        topBar = { BabyTopBar(stringResource(R.string.settings_title), onBack) },
    ) { pad ->
        Column(
            Modifier.scaffoldBody(pad).fillMaxSize().verticalScroll(rememberScrollState())
                .padding(horizontal = readableSidePadding()).padding(bottom = 16.dp).navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(stringResource(R.string.settings_motion_intro), style = MaterialTheme.typography.bodyMedium, color = c.onSurfaceVariant)

            if (viewer.active) {
                val name = viewer.cameraName ?: stringResource(R.string.role_camera)
                SettingsCard(stringResource(R.string.settings_remote_title, name)) {
                    val remote = viewer.cameraMotion
                    when {
                        remote != null -> {
                            MotionControls(remote) { ViewerService.setCameraMotion(it) }
                            LineButton(stringResource(R.string.settings_browse_recordings), onRemoteRecordings, Modifier.fillMaxWidth())
                        }
                        viewer.status == ViewerService.Status.STREAMING -> Hint(stringResource(R.string.settings_camera_outdated))
                        else -> Hint(stringResource(R.string.settings_remote_waiting))
                    }
                }
            }

            SettingsCard(stringResource(R.string.settings_this_phone_title)) {
                Hint(stringResource(R.string.settings_this_phone_hint))
                MotionControls(local) { MotionPrefs.set(it) }
                LineButton(
                    stringResource(R.string.settings_local_recordings, localClips.size),
                    onLocalRecordings,
                    Modifier.fillMaxWidth(),
                )
            }

            SettingsCard(stringResource(R.string.settings_app_icon_title)) {
                Hint(stringResource(R.string.settings_app_icon_hint))
                AppIconPicker()
            }

            Hint(stringResource(R.string.settings_privacy))

            val ctx = LocalContext.current
            val version = remember { UpdateCheck.installedVersion(ctx) }
            if (version != null) Hint(stringResource(R.string.app_version, version))
        }
    }
}

@Composable
private fun SettingsCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    val c = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxWidth().background(c.surfaceContainerHigh, MaterialTheme.shapes.large).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        content()
    }
}

@Composable
private fun Hint(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** Switches for detection, recording and sound, and the sensitivity. */
@Composable
private fun MotionControls(cfg: MotionConfig, onChange: (MotionConfig) -> Unit) {
    SwitchRow(
        stringResource(R.string.motion_detect), stringResource(R.string.motion_detect_desc), cfg.det, enabled = true,
    ) { onChange(cfg.copy(det = it, rec = cfg.rec && it)) }
    SwitchRow(
        stringResource(R.string.motion_record), stringResource(R.string.motion_record_desc), cfg.rec, enabled = cfg.det,
    ) { onChange(cfg.copy(rec = it)) }
    SwitchRow(
        stringResource(R.string.motion_sound), stringResource(R.string.motion_sound_desc), cfg.snd, enabled = cfg.recording,
    ) { onChange(cfg.copy(snd = it)) }
    Text(stringResource(R.string.motion_sensitivity), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(
            MotionConfig.SENS_LOW to R.string.motion_sens_low,
            MotionConfig.SENS_MEDIUM to R.string.motion_sens_medium,
            MotionConfig.SENS_HIGH to R.string.motion_sens_high,
        ).forEach { (value, label) ->
            FilterChip(
                selected = cfg.sens == value,
                onClick = { onChange(cfg.copy(sens = value)) },
                enabled = cfg.det,
                label = { Text(stringResource(label)) },
            )
        }
    }
}

@Composable
private fun SwitchRow(title: String, description: String, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    val c = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp)
            .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = if (enabled) c.onSurface else c.onSurfaceVariant)
            Text(description, style = MaterialTheme.typography.bodySmall, color = c.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}
