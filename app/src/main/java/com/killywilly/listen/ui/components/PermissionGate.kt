package com.killywilly.listen.ui.components

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.killywilly.listen.ui.Permissions

/**
 * Gates a screen behind a runtime permission.
 *
 * Deliberately re-checks on every launch rather than caching: the user can
 * revoke from Settings while the app is backgrounded, and a stale `true` here
 * means an empty library with no explanation.
 */
@Composable
fun PermissionGate(
    permission: String,
    title: String,
    rationale: String,
    icon: @Composable () -> Unit,
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    var granted by remember(permission) {
        mutableStateOf(Permissions.granted(context, permission))
    }
    var asked by remember(permission) { mutableStateOf(false) }

    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { result ->
        granted = result
        asked = true
    }

    LaunchedEffect(permission) {
        if (!granted && !asked) launcher.launch(permission)
    }

    if (granted) {
        content()
        return
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(32.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
            modifier = Modifier.widthIn(max = 380.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(72.dp)
                    .background(MaterialTheme.colorScheme.surfaceVariant, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                icon()
            }
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onBackground,
                textAlign = TextAlign.Center
            )
            Text(
                text = rationale,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
            Button(onClick = { launcher.launch(permission) }) {
                Text("Grant access")
            }
        }
    }
}

@Composable
fun AudioPermissionGate(content: @Composable () -> Unit) {
    PermissionGate(
        permission = Permissions.audioRead(),
        title = "Your library is behind a door",
        rationale = "ListEn reads audio files the system already indexed. " +
            "Nothing leaves the device.",
        icon = {
            Icon(
                Icons.Rounded.LibraryMusic,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(34.dp)
            )
        },
        content = content
    )
}

/**
 * POST_NOTIFICATIONS is only a hard requirement on API 33+. On older builds the
 * download notification just works, so the gate is a pass-through.
 */
@Composable
fun NotificationPermissionGate(content: @Composable () -> Unit) {
    if (!Permissions.isNotificationRuntimePermission()) {
        content()
        return
    }
    PermissionGate(
        permission = Manifest.permission.POST_NOTIFICATIONS,
        title = "Progress needs a notification",
        rationale = "Downloads run in the background. The notification is how " +
            "you see progress and cancel a job.",
        icon = {
            Icon(
                Icons.Rounded.Notifications,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(34.dp)
            )
        },
        content = content
    )
}

/**
 * Everything the downloader tab needs before it can write a finished file.
 *
 * On API 26-28 that includes WRITE_EXTERNAL_STORAGE, which is a separate grant
 * from the read permission the player asks for. Missing it is a silent failure
 * deep inside the worker, so it is asked for up front.
 */
@Composable
fun DownloadPermissionGate(content: @Composable () -> Unit) {
    if (!Permissions.needsLegacyWrite()) {
        NotificationPermissionGate(content)
        return
    }
    PermissionGate(
        permission = Permissions.legacyWrite(),
        title = "Saving needs storage access",
        rationale = "Finished tracks are written straight into the public Music " +
            "folder. Android 8 and 9 need permission for that.",
        icon = {
            Icon(
                Icons.Rounded.Download,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(34.dp)
            )
        },
        content = { NotificationPermissionGate(content) }
    )
}
