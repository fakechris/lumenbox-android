package com.lumenopen.lumenbox.app.ui

import android.Manifest
import android.content.ContentResolver
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.lumenopen.lumenbox.app.R
import com.lumenopen.lumenbox.app.words.text
import com.lumenopen.lumenbox.pairing.PairingQrDecoder
import com.lumenopen.lumenbox.pairing.QrScanOutcome
import com.lumenopen.lumenbox.pairing.ScanConfirmation
import com.lumenopen.lumenbox.pairing.ScanFlow
import com.lumenopen.lumenbox.pairing.ScanProblem
import kotlin.math.max
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the camera part of the scanner is given: where to say what it read, and that it cannot read at all. */
internal typealias ScanCamera = @Composable (onRead: (QrScanOutcome) -> Unit, onUnavailable: () -> Unit) -> Unit

/** The names this phone's Macs already have, so that a new one gets a name of its own. */
internal class MacNames(val taken: Set<String> = emptySet(), val paired: (ByteArray) -> String? = { null })

/**
 * The one way in by QR code: the scanner, and the page the code it read leads to. Everything it shows is the
 * flow's phase.
 *
 * It is a window of its own, over whatever the app had open. The app lock's cover has to stay above it, so nothing
 * of it is shown while the app is [covered]; a photo chosen meanwhile is still read.
 */
@Composable
internal fun ScanScreen(
    flow: ScanFlow,
    macNames: MacNames = MacNames(),
    covered: Boolean = false,
    camera: ScanCamera = { onRead, onUnavailable -> ScanCameraPreview(onRead, onUnavailable) },
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val phase by flow.phase.collectAsState()
    var reading by remember { mutableStateOf<Job?>(null) }
    val photos = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { photo ->
        if (photo != null && flow.phase.value == ScanFlow.Phase.Scanning) reading = scope.launch {
            flow.open(withContext(Dispatchers.Default) { codeIn(context.contentResolver, photo) })
        }
    }
    // A photo belongs to the scanner it was chosen in: once that one is left, nothing comes of it any more.
    DisposableEffect(phase == ScanFlow.Phase.Scanning) { onDispose { reading?.cancel() } }
    if (phase == ScanFlow.Phase.Closed || covered) return
    // A timer does not run while the phone sleeps: what ran out meanwhile goes as the app comes back.
    LifecycleEventEffect(Lifecycle.Event.ON_START) { flow.checkTime() }
    val names = phase is ScanFlow.Phase.Confirming
    if (names) KeepOutOfRecents()
    Dialog(
        onDismissRequest = flow::close,
        properties = DialogProperties(
            dismissOnClickOutside = false,
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
            // Before Android 13 this is what keeps a window out of the recent apps, and it stops screenshots too.
            securePolicy = if (names && Build.VERSION.SDK_INT < 33) SecureFlagPolicy.SecureOn else SecureFlagPolicy.Inherit,
        ),
    ) {
        Surface(modifier = Modifier.fillMaxSize().testTag("scan")) {
            when (val now = phase) {
                ScanFlow.Phase.Closed -> Unit
                ScanFlow.Phase.Scanning -> Scanner(flow, camera) {
                    // A phone can have nothing to choose a photo with; the other ways are still there.
                    runCatching { photos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
                }
                ScanFlow.Phase.Checking -> ScanWaiting(R.string.scan_checking, onCancel = flow::close)
                is ScanFlow.Phase.Confirming -> when (val confirmation = now.confirmation) {
                    is ScanConfirmation.Organisation -> ConfirmOrganisation(confirmation, flow::confirm, flow::close)
                    is ScanConfirmation.Mac -> ConfirmMac(confirmation, macNames, flow::confirm, flow::close)
                }
                // The caller leaves the last three at once.
                ScanFlow.Phase.Connecting, ScanFlow.Phase.Arrived, ScanFlow.Phase.WaitingForAdmins, is ScanFlow.Phase.AtAddress ->
                    ScanWaiting(R.string.scan_connecting, onCancel = null)
                is ScanFlow.Phase.Problem -> ScanProblemPage(now.problem, flow::scanAgain, flow::close)
            }
        }
    }
}

/**
 * What follows from a scan outside its own pages: signed in, or at an organisation's address — and the next [link]
 * the app was opened with, which goes the way a scanned code goes. One after the other, so that a link that came
 * while a confirmed code was under way is read once that one has ended, and is not closed with it.
 */
@Composable
internal fun ScanSteps(
    flow: ScanFlow,
    link: String?,
    onLinkTaken: (String) -> Unit,
    onArrived: () -> Unit,
    onAddress: (String) -> Unit,
    onWaiting: () -> Unit,
) {
    val phase by flow.phase.collectAsState()
    LaunchedEffect(phase, link) {
        when (val now = phase) {
            ScanFlow.Phase.Connecting -> Unit
            ScanFlow.Phase.Arrived -> {
                onArrived()
                flow.close()
            }
            is ScanFlow.Phase.AtAddress -> {
                onAddress(now.serverUrl)
                flow.close()
            }
            ScanFlow.Phase.WaitingForAdmins -> {
                onWaiting()
                flow.close()
            }
            else -> if (link != null) {
                flow.open(PairingQrDecoder.evaluateDecodedText(link))
                onLinkTaken(link)
            }
        }
    }
}

/**
 * The system's picture of the app would keep a code's names for as long as the app stays among the recent
 * ones, which is longer than the code works.
 */
@Composable
private fun KeepOutOfRecents() {
    val activity = LocalActivity.current
    if (Build.VERSION.SDK_INT < 33 || activity == null) return
    DisposableEffect(activity) {
        activity.setRecentsScreenshotEnabled(false)
        onDispose { activity.setRecentsScreenshotEnabled(true) }
    }
}

// The scanner.

private enum class CameraState { LOOKING, DENIED, UNAVAILABLE }

@Composable
private fun Scanner(flow: ScanFlow, camera: ScanCamera, onChoosePhoto: () -> Unit) {
    var unavailable by remember { mutableStateOf(false) }
    var typing by remember { mutableStateOf(false) }
    val allowed = cameraAllowed()
    val state = when {
        unavailable -> CameraState.UNAVAILABLE
        allowed == false -> CameraState.DENIED
        else -> CameraState.LOOKING
    }
    val title = stringResource(R.string.scan_title)
    Box(Modifier.fillMaxSize().background(Color.Black).semantics { paneTitle = title }) {
        if (state == CameraState.LOOKING) {
            // What it shows is for the eye only; the hint below says what to do.
            Box(Modifier.fillMaxSize().clearAndSetSemantics { }) {
                // While the person types, a code in the camera's sight does not take the page away from them.
                if (allowed == true) camera({ if (!typing) flow.seen(it) }) { unavailable = true }
                ScannerFrame(Modifier.align(Alignment.Center).size(250.dp))
            }
        }
        Column(
            modifier = Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                modifier = Modifier
                    .align(Alignment.Start)
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(SCRIM)
                    .clickable(role = Role.Button, onClick = flow::close)
                    .testTag("scan-close"),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.shell_close), tint = Color.White)
            }
            Box(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentAlignment = if (state == CameraState.LOOKING) Alignment.BottomCenter else Alignment.Center,
            ) {
                if (state == CameraState.LOOKING) {
                    Text(
                        stringResource(R.string.scan_hint),
                        color = Color.White,
                        textAlign = TextAlign.Center,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier
                            .background(SCRIM, RoundedCornerShape(20.dp))
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                    )
                } else {
                    WithoutCamera(denied = state == CameraState.DENIED)
                }
            }
            Spacer(Modifier.height(28.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                ScannerAction(R.string.scan_photo, R.drawable.ic_scan_photo, "scan-photo", onChoosePhoto)
                ScannerAction(R.string.scan_enter, R.drawable.ic_scan_keyboard, "scan-enter") { typing = true }
            }
        }
    }
    if (typing) {
        ScanEntry(onDismiss = { typing = false }) { text ->
            typing = false
            flow.enter(text)
        }
    }
}

/** Whether the app may use the camera; null while the person is being asked, which the scanner does once. */
@Composable
private fun cameraAllowed(): Boolean? {
    val context = LocalContext.current
    fun granted() = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
    var asked by rememberSaveable { mutableStateOf(false) }
    // Made anew with no answer to come: the person is told how to turn it on, and a late answer still counts.
    var answered by remember { mutableStateOf(asked) }
    var allowed by remember { mutableStateOf(granted()) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        answered = true
        allowed = it
    }
    LaunchedEffect(Unit) {
        if (!allowed && !asked) {
            asked = true
            ask.launch(Manifest.permission.CAMERA)
        }
    }
    // Turned on in the system's settings meanwhile.
    LifecycleEventEffect(Lifecycle.Event.ON_START) { allowed = granted() }
    return if (allowed) true else if (answered) false else null
}

@Composable
private fun WithoutCamera(denied: Boolean) {
    val context = LocalContext.current
    Column(
        modifier = Modifier.widthIn(max = 480.dp).verticalScroll(rememberScrollState()).padding(horizontal = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(painterResource(R.drawable.ic_scan_camera_off), contentDescription = null, tint = Color.White, modifier = Modifier.size(40.dp))
        Text(
            stringResource(if (denied) R.string.scan_camera_off else R.string.scan_camera_none),
            color = Color.White,
            textAlign = TextAlign.Center,
            style = MaterialTheme.typography.titleMedium,
        )
        Text(
            stringResource(if (denied) R.string.scan_camera_off_message else R.string.scan_camera_none_message),
            color = Color.White,
            textAlign = TextAlign.Center,
            style = MaterialTheme.typography.bodyMedium,
        )
        if (denied) {
            OutlinedButton(onClick = {
                val settings = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                runCatching { context.startActivity(settings) }
            }) {
                Text(stringResource(R.string.scan_open_settings), color = Color.White)
            }
        }
    }
}

@Composable
private fun ScannerAction(@StringRes words: Int, @DrawableRes image: Int, tag: String, onClick: () -> Unit) {
    Column(
        modifier = Modifier
            .clip(RoundedCornerShape(16.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .testTag(tag),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.size(56.dp).background(SCRIM, CircleShape), contentAlignment = Alignment.Center) {
            Icon(painterResource(image), contentDescription = null, tint = Color.White)
        }
        Text(stringResource(words), color = Color.White, style = MaterialTheme.typography.labelLarge)
    }
}

/** Where the code goes: the corners of a square, with the camera all around it. */
@Composable
private fun ScannerFrame(modifier: Modifier) {
    Canvas(modifier) {
        val radius = 22.dp.toPx()
        val arm = 20.dp.toPx()
        val corner = Path().apply {
            moveTo(0f, radius + arm)
            lineTo(0f, radius)
            arcTo(Rect(0f, 0f, 2 * radius, 2 * radius), 180f, 90f, forceMoveTo = false)
            lineTo(radius + arm, 0f)
        }
        for (quarter in 0 until 4) {
            rotate(quarter * 90f) { drawPath(corner, Color.White, style = Stroke(4.dp.toPx(), cap = StrokeCap.Round)) }
        }
    }
}

/** For a phone whose camera cannot be used: the link, or the organisation's address. */
@Composable
private fun ScanEntry(onDismiss: () -> Unit, onGo: (String) -> Unit) {
    // A link carries its code, so what is typed here is not saved with the screen.
    var text by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.scan_enter)) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                placeholder = { Text(stringResource(R.string.organisation_sign_in_server_placeholder)) },
                supportingText = { Text(stringResource(R.string.scan_enter_hint)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { if (text.isNotBlank()) onGo(text) }),
                modifier = Modifier.fillMaxWidth().testTag("scan-text"),
            )
        },
        confirmButton = {
            Button(onClick = { onGo(text) }, enabled = text.isNotBlank(), modifier = Modifier.testTag("scan-go")) {
                Text(stringResource(R.string.scan_continue))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.pairing_cancel)) } },
    )
}

/** The code in a photo. Read again smaller where nothing was found: a code that fills a large, noisy picture. */
internal fun codeIn(resolver: ContentResolver, photo: Uri): QrScanOutcome {
    for (side in listOf(2_048, 1_024)) {
        val read = runCatching {
            val picture = ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, photo)) { decoder, info, _ ->
                // In memory the app can read, whatever the picture's own format.
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val scale = side.toFloat() / max(info.size.width, info.size.height)
                if (scale < 1f) {
                    decoder.setTargetSize(max(1, (info.size.width * scale).toInt()), max(1, (info.size.height * scale).toInt()))
                }
            }
            val pixels = IntArray(picture.width * picture.height)
            picture.getPixels(pixels, 0, picture.width, 0, 0, picture.width, picture.height)
            PairingQrDecoder.decodePixels(pixels, picture.width, picture.height)
        }.getOrDefault(QrScanOutcome.NoQrFound)
        if (read != QrScanOutcome.NoQrFound) return read
    }
    return QrScanOutcome.NoQrFound
}

// The pages.

/**
 * What the pages after the scanner share: a mark, a title and what belongs under it, and the buttons at the
 * bottom, within a thumb's reach.
 */
@Composable
private fun ScanPage(
    title: String,
    mark: @Composable () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
    actions: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxSize().safeDrawingPadding().semantics { paneTitle = title },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .widthIn(max = 480.dp)
                .fillMaxWidth()
                .padding(start = 24.dp, end = 24.dp, top = 56.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(Modifier.clearAndSetSemantics { }) { mark() }
            Text(
                title,
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
                modifier = Modifier.semantics { heading() }.testTag("scan-title"),
            )
            content()
        }
        Column(
            modifier = Modifier.widthIn(max = 480.dp).fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            content = actions,
        )
    }
}

@Composable
private fun ScanButtons(words: String, tag: String, onGo: () -> Unit, onCancel: () -> Unit) {
    Button(onClick = onGo, contentPadding = PaddingValues(14.dp), modifier = Modifier.fillMaxWidth().testTag(tag)) {
        Text(words, textAlign = TextAlign.Center)
    }
    ScanCancel(onCancel)
}

@Composable
private fun ScanCancel(onCancel: () -> Unit) {
    TextButton(onClick = onCancel, modifier = Modifier.fillMaxWidth().testTag("scan-cancel")) {
        Text(stringResource(R.string.pairing_cancel))
    }
}

@Composable
private fun ScanWaiting(@StringRes words: Int, onCancel: (() -> Unit)?) {
    val title = stringResource(words)
    Column(
        modifier = Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp).semantics { paneTitle = title },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            CircularProgressIndicator()
            Text(title, style = MaterialTheme.typography.bodyLarge)
        }
        onCancel?.let { ScanCancel(it) }
    }
}

/** A name's first letter, where there is no picture of whom or what it names. */
@Composable
private fun ScanInitial(name: String, size: Dp, shape: Shape) {
    Box(Modifier.size(size).background(MaterialTheme.colorScheme.primary, shape), contentAlignment = Alignment.Center) {
        Text(
            name.trim().let { it.take(if (it.isNotEmpty() && it[0].isHighSurrogate()) 2 else 1) }.uppercase(),
            color = MaterialTheme.colorScheme.onPrimary,
            fontSize = (size.value * 0.45f).sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
private fun Trusted() {
    Text(
        stringResource(R.string.scan_own_code),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
    )
}

@Composable
private fun ConfirmOrganisation(confirmation: ScanConfirmation.Organisation, onConfirm: () -> Unit, onCancel: () -> Unit) {
    val name = confirmation.name ?: confirmation.server
    val account = confirmation.account
    ScanPage(
        title = stringResource(R.string.scan_sign_in_to, name),
        mark = { ScanInitial(name, 72.dp, RoundedCornerShape(18.dp)) },
        content = {
            if (confirmation.name != null) {
                Text(
                    confirmation.server,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.testTag("scan-server"),
                )
            }
            if (account != null) {
                Card(Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.clearAndSetSemantics { }) { ScanInitial(account, 40.dp, CircleShape) }
                        Text(account, modifier = Modifier.weight(1f).testTag("scan-account"))
                    }
                }
            }
            Trusted()
        },
        actions = {
            ScanButtons(
                words = account?.let { stringResource(R.string.scan_sign_in_as, it) } ?: stringResource(R.string.scan_sign_in),
                tag = "scan-confirm", onGo = onConfirm, onCancel = onCancel,
            )
        },
    )
}

@Composable
private fun ConfirmMac(confirmation: ScanConfirmation.Mac, names: MacNames, onConfirm: (String) -> Unit, onCancel: () -> Unit) {
    val paired = names.paired(confirmation.hostPublicKey)
    val known = paired ?: confirmation.name
    var typed by rememberSaveable { mutableStateOf("") }
    var details by rememberSaveable { mutableStateOf(false) }
    val wanted = (confirmation.name ?: typed).trim().ifBlank { stringResource(R.string.pairing_mac_default) }
    val name = paired ?: availableMacName(wanted, names.taken)
    ScanPage(
        title = stringResource(R.string.scan_connect_title),
        mark = {
            Icon(
                painterResource(R.drawable.ic_scan_computer), contentDescription = null,
                tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(72.dp),
            )
        },
        content = {
            if (known != null) {
                Text(
                    known,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.testTag("scan-mac"),
                )
                if (name != known) Text(stringResource(R.string.pairing_mac_saved_as, name), style = MaterialTheme.typography.bodySmall)
            } else {
                // A Mac from before it could say its name: the person may give it one.
                OutlinedTextField(
                    value = typed,
                    onValueChange = { typed = it },
                    label = { Text(stringResource(R.string.pairing_mac_name)) },
                    supportingText = { Text(stringResource(R.string.pairing_mac_saved_as, name)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("scan-mac-name"),
                )
            }
            Card(Modifier.fillMaxWidth()) {
                Text(
                    stringResource(R.string.scan_connect_message),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(14.dp),
                )
            }
            Trusted()
            TextButton(onClick = { details = !details }, modifier = Modifier.testTag("scan-details")) {
                Text(stringResource(R.string.scan_details))
            }
            if (details) {
                SelectionContainer {
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(stringResource(R.string.scan_through, confirmation.relay), style = MaterialTheme.typography.bodySmall)
                        Text(
                            stringResource(R.string.pairing_fingerprint, confirmation.fingerprint),
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                        )
                    }
                }
            }
        },
        actions = {
            ScanButtons(
                words = stringResource(R.string.pairing_connect), tag = "scan-confirm",
                onGo = { onConfirm(name) }, onCancel = onCancel,
            )
        },
    )
}

@Composable
private fun ScanProblemPage(problem: ScanProblem, onAgain: () -> Unit, onCancel: () -> Unit) {
    ScanPage(
        title = stringResource(problem.title()),
        mark = {
            Icon(
                painterResource(problem.image()), contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(64.dp),
            )
        },
        content = {
            Text(
                problem.message(),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.testTag("scan-message"),
            )
        },
        actions = {
            ScanButtons(words = stringResource(R.string.scan_again), tag = "scan-again", onGo = onAgain, onCancel = onCancel)
        },
    )
}

@StringRes
internal fun ScanProblem.title(): Int = when (this) {
    ScanProblem.NotOurs -> R.string.scan_not_ours
    ScanProblem.NothingInPhoto -> R.string.scan_photo_none
    ScanProblem.Expired -> R.string.scan_expired
    ScanProblem.Used -> R.string.scan_used
    ScanProblem.Unknown, ScanProblem.UnsafeAddress, ScanProblem.LocalAddress -> R.string.scan_unknown
    is ScanProblem.WaitingForAdmins -> R.string.scan_waiting
    is ScanProblem.Organisation -> R.string.scan_sign_in_failed
    ScanProblem.Mac -> R.string.scan_connect_failed
}

/** One sentence on what to do. Nothing here names what the code was for. */
@Composable
private fun ScanProblem.message(): String = when (this) {
    ScanProblem.NotOurs, ScanProblem.NothingInPhoto -> stringResource(R.string.scan_where)
    ScanProblem.Expired -> stringResource(R.string.scan_expired_message)
    ScanProblem.Used -> stringResource(R.string.scan_used_message)
    ScanProblem.Unknown -> stringResource(R.string.scan_unknown_message)
    ScanProblem.UnsafeAddress -> stringResource(R.string.organisation_external_link_invalid)
    ScanProblem.LocalAddress -> stringResource(R.string.organisation_scan_loopback)
    is ScanProblem.WaitingForAdmins -> message ?: stringResource(R.string.sign_in_asked_to_join_default)
    is ScanProblem.Organisation -> error.text()
    ScanProblem.Mac -> stringResource(R.string.pairing_failed)
}

@DrawableRes
private fun ScanProblem.image(): Int = when (this) {
    ScanProblem.Expired, is ScanProblem.WaitingForAdmins -> R.drawable.ic_scan_clock
    ScanProblem.Mac -> R.drawable.ic_scan_computer
    else -> R.drawable.ic_scan_code
}

internal fun availableMacName(requested: String, existingNames: Set<String>): String {
    val existing = existingNames.mapTo(mutableSetOf()) { it.trim() }
    if (requested !in existing) return requested
    return generateSequence(2) { it + 1 }.map { "$requested ($it)" }.first { it !in existing }
}

private val SCRIM = Color.Black.copy(alpha = 0.45f)
