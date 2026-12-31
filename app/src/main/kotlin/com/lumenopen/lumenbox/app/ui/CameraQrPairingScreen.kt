package com.lumenopen.lumenbox.app.ui

import com.lumenopen.lumenbox.app.health.End
import com.lumenopen.lumenbox.app.health.loginJourney
import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.lumenopen.lumenbox.app.R
import com.lumenopen.lumenbox.pairing.OrganisationDiscoveryConfirmationGate
import com.lumenopen.lumenbox.pairing.PairingQrDecoder
import com.lumenopen.lumenbox.pairing.PairingScanGate
import com.lumenopen.lumenbox.pairing.QrScanOutcome
import java.security.MessageDigest
import java.util.concurrent.Executors

internal fun availableMacName(requested: String, existingNames: Set<String>): String {
    val existing = existingNames.mapTo(mutableSetOf()) { it.trim() }
    if (requested !in existing) return requested
    return generateSequence(2) { it + 1 }.map { "$requested ($it)" }.first { it !in existing }
}

internal val QrScanOutcome.Organisation.confirmationMessage: Int
    get() = when (this) {
        is QrScanOutcome.OrganisationOffer -> R.string.organisation_pair_server_confirm_message
        is QrScanOutcome.OrganisationDiscoveryOffer -> R.string.organisation_discovery_confirm_message
    }

internal fun scanProblem(code: String, fallback: Int): Int = when {
    code == "invalid_organisation_loopback" -> R.string.organisation_scan_loopback
    code.startsWith("invalid_organisation_") -> R.string.organisation_external_link_invalid
    code == "expired_pairing_offer" -> R.string.pairing_expired
    else -> fallback
}

@Composable
private fun OrganisationAddressAction(problem: Int?, onClick: () -> Unit) {
    if (problem == R.string.organisation_scan_loopback || problem == R.string.organisation_external_link_invalid) {
        Button(onClick = onClick) {
            Text(stringResource(R.string.organisation_enter_address))
        }
    }
}

/**
 * CameraX QR screen for personal pairing (`docs/110 §3.2`, INV-2254).
 *
 * Scans `lumenbox://pair#hostPub=...&relay=...&route=...&pairSecret=...` using CameraX `ImageAnalysis`
 * + offline [PairingQrDecoder], rejecting any query-string secret leaks or expired offers before
 * invoking [onPairRequested].
 */
@Composable
fun CameraQrPairingScreen(
    initialPairingUri: String? = null,
    startWithCamera: Boolean = false,
    existingMacNames: Set<String> = emptySet(),
    pairedMacName: (ByteArray) -> String? = { null },
    isBusy: Boolean,
    externalError: String?,
    onPairRequested: (qrUri: String, macDisplayName: String, deviceName: String) -> Unit,
    onOrganisationConfirmed: (String) -> Unit,
    onEnterOrganisationAddress: () -> Unit,
    onCancel: () -> Unit,
) {
    val context = LocalContext.current
    val login = loginJourney()
    val lifecycleOwner = LocalLifecycleOwner.current
    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        )
    }
    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (!granted) login?.finish(End.UNAVAILABLE)
        hasCameraPermission = granted
    }

    val defaultMacName = stringResource(R.string.pairing_mac_default)
    var macDisplayName by remember { mutableStateOf("") }
    var deviceName by remember {
        mutableStateOf(
            listOfNotNull(Build.MANUFACTURER?.takeIf { it.isNotBlank() }, Build.MODEL?.takeIf { it.isNotBlank() })
                .joinToString(" ")
                .ifBlank { "Android Phone" }
        )
    }
    var manualUri by remember(initialPairingUri) { mutableStateOf("") }
    var scanError by remember { mutableStateOf<Int?>(null) }
    var confirmation by remember { mutableStateOf<QrScanOutcome.ValidOffer?>(null) }
    var organisation by remember { mutableStateOf<QrScanOutcome.Organisation?>(null) }
    var attemptedOfferUri by remember { mutableStateOf<String?>(null) }
    val scanGate = remember { PairingScanGate() }
    val organisationDiscoveryConfirmationGate = remember { OrganisationDiscoveryConfirmationGate() }

    LaunchedEffect(isBusy, externalError) {
        if (!isBusy && externalError != null) scanGate.release(attemptedOfferUri)
    }

    var scanMode by remember(startWithCamera) { mutableStateOf(startWithCamera) }
    LaunchedEffect(startWithCamera) {
        if (startWithCamera) login?.begin()
        if (startWithCamera && !hasCameraPermission) permissionLauncher.launch(Manifest.permission.CAMERA)
    }
    fun scanErrorMessage(code: String): Int {
        val expired = code == "expired_pairing_offer"
        login?.finish(if (expired) End.TIMEOUT else End.INVALID)
        return scanProblem(code, R.string.pairing_invalid)
    }

    fun handleScan(outcome: QrScanOutcome, fromCamera: Boolean) {
        if (confirmation != null || organisation != null) return
        when (outcome) {
            is QrScanOutcome.ValidOffer -> {
                if (!scanGate.accept(outcome.rawUri, fromCamera)) return
                confirmation = outcome
            }
            is QrScanOutcome.Organisation -> {
                if (!scanGate.accept(outcome.serverUrl, fromCamera)) return
                organisationDiscoveryConfirmationGate.offer(outcome.serverUrl)
                organisation = outcome
            }
            else -> {
                if (fromCamera && outcome !is QrScanOutcome.RejectedOffer) return
                if (!fromCamera || scanError == null) login?.begin()
                val code = (outcome as? QrScanOutcome.RejectedOffer)?.code.orEmpty()
                if (code.startsWith("invalid_organisation_")) manualUri = ""
                scanError = scanErrorMessage(code)
                return
            }
        }
        login?.begin()
        scanError = null
        manualUri = ""
    }

    LaunchedEffect(initialPairingUri) {
        initialPairingUri?.takeIf { it.isNotBlank() }?.let {
            handleScan(PairingQrDecoder.evaluateDecodedText(it), fromCamera = false)
        }
    }

    confirmation?.let { offer ->
        val requestedName = macDisplayName.trim().ifBlank { defaultMacName }
        val retainedName = pairedMacName(offer.offer.hostPublicKey)
        val pairingName = retainedName ?: availableMacName(requestedName, existingMacNames)
        val fingerprint = remember(offer) {
            MessageDigest.getInstance("SHA-256").digest(offer.offer.hostPublicKey)
                .joinToString("") { "%02X".format(it.toInt() and 0xff) }.chunked(8).joinToString(" ")
        }
        AlertDialog(
            onDismissRequest = onCancel,
            title = { Text(stringResource(R.string.pairing_confirm)) },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(stringResource(R.string.pairing_fingerprint, fingerprint))
                    OutlinedTextField(
                        value = retainedName ?: macDisplayName,
                        readOnly = retainedName != null,
                        onValueChange = { macDisplayName = it },
                        label = { Text(stringResource(R.string.pairing_mac_name)) },
                        supportingText = if (retainedName == null && (macDisplayName.isBlank() || pairingName != requestedName)) {
                            { Text(stringResource(R.string.pairing_mac_saved_as, pairingName)) }
                        } else null,
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )

                    OutlinedTextField(
                        value = deviceName,
                        onValueChange = { deviceName = it },
                        label = { Text(stringResource(R.string.pairing_phone_name)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    confirmation = null
                    attemptedOfferUri = offer.rawUri
                    onPairRequested(offer.rawUri, pairingName, deviceName.ifBlank { "Android Phone" })
                }) { Text(stringResource(R.string.pairing_connect)) }
            },
            dismissButton = {
                OutlinedButton(onClick = onCancel) { Text(stringResource(R.string.pairing_cancel)) }
            },
        )
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        OnboardingHeader(stringResource(R.string.pairing_connect_mac), onBack = onCancel, backEnabled = !isBusy)

        Text(
            stringResource(R.string.pairing_instructions),
            style = MaterialTheme.typography.bodyMedium,
        )

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = {
                scanGate.release()
                scanError = null
                login?.begin()
                scanMode = true
                if (!hasCameraPermission) permissionLauncher.launch(Manifest.permission.CAMERA)
            }, enabled = !isBusy) { Text(stringResource(R.string.pairing_scan)) }
            OutlinedButton(onClick = {
                scanMode = false
                scanError = null
            }, enabled = !isBusy) {
                Text(stringResource(R.string.pairing_paste))
            }
        }

        val activeError = scanError?.let { stringResource(it) } ?: externalError
        if (!activeError.isNullOrBlank()) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = activeError,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(12.dp),
                )
            }
        }

        OrganisationAddressAction(scanError, onEnterOrganisationAddress)

        if (isBusy) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.padding(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CircularProgressIndicator()
                    Text(stringResource(R.string.pairing_connecting))
                }
            }
        } else if (scanMode && hasCameraPermission && confirmation == null && organisation == null) {
            CameraPreviewBox(
                lifecycleOwner = lifecycleOwner,
                onQrOutcome = { handleScan(it, fromCamera = true) },
            )
        } else if (scanMode && !hasCameraPermission) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(stringResource(R.string.pairing_camera_needed))
                    Button(onClick = { permissionLauncher.launch(Manifest.permission.CAMERA) }) {
                        Text(stringResource(R.string.pairing_camera_allow))
                    }
                }
            }
        }

        if (!scanMode && !isBusy) {
            OutlinedTextField(
                value = manualUri,
                onValueChange = {
                    manualUri = it
                    scanError = null
                },
                label = { Text(stringResource(R.string.pairing_paste)) },
                modifier = Modifier.fillMaxWidth(),
            )
            Button(
                onClick = {
                    handleScan(PairingQrDecoder.evaluateDecodedText(manualUri), fromCamera = false)
                },
                enabled = manualUri.isNotBlank(),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(R.string.pairing_verify))
            }
        }
    }
    organisation?.let { offer ->
        val serverUrl = offer.serverUrl
        OrganisationDiscoveryConfirmationDialog(
            serverUrl = serverUrl,
            messageResourceId = offer.confirmationMessage,
            onCancel = {
                login?.finish(End.CANCELLED)
                organisationDiscoveryConfirmationGate.cancel(serverUrl)
                organisation = null
                scanGate.release(serverUrl)
            },
            onContinue = { confirmedServerUrl ->
                organisationDiscoveryConfirmationGate.continueToSignIn(confirmedServerUrl)?.let { confirmed ->
                    organisation = null
                    scanGate.release()
                    onOrganisationConfirmed(confirmed)
                }
            },
        )
    }
}

@Composable
private fun CameraPreviewBox(
    lifecycleOwner: androidx.lifecycle.LifecycleOwner,
    onQrOutcome: (QrScanOutcome) -> Unit,
) {
    val context = LocalContext.current
    val analysisExecutor = remember { Executors.newSingleThreadExecutor() }
    val previewView = remember { PreviewView(context) }

    DisposableEffect(lifecycleOwner) {
        val providerFuture = ProcessCameraProvider.getInstance(context)
        val mainExecutor = ContextCompat.getMainExecutor(context)
        val listener = Runnable {
            val cameraProvider = runCatching { providerFuture.get() }.getOrNull() ?: return@Runnable
            val preview = Preview.Builder().build().also {
                it.surfaceProvider = previewView.surfaceProvider
            }
            val analysis = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()
                .also { imageAnalysis ->
                    imageAnalysis.setAnalyzer(analysisExecutor) { imageProxy ->
                        try {
                            val plane = imageProxy.planes.firstOrNull()
                            if (plane != null) {
                                val buffer = plane.buffer
                                val bytes = ByteArray(buffer.remaining())
                                buffer.get(bytes)
                                val outcome = PairingQrDecoder.decodeYPlane(
                                    yPlane = bytes,
                                    width = imageProxy.width,
                                    height = imageProxy.height,
                                    rowStride = plane.rowStride,
                                )
                                if (outcome is QrScanOutcome.ValidOffer || outcome is QrScanOutcome.RejectedOffer || outcome is QrScanOutcome.Organisation) {
                                    mainExecutor.execute { onQrOutcome(outcome) }
                                }
                            }
                        } finally {
                            imageProxy.close()
                        }
                    }
                }
            runCatching {
                cameraProvider.unbindAll()
                cameraProvider.bindToLifecycle(
                    lifecycleOwner,
                    CameraSelector.DEFAULT_BACK_CAMERA,
                    preview,
                    analysis,
                )
            }
        }
        providerFuture.addListener(listener, mainExecutor)

        onDispose {
            runCatching { providerFuture.get().unbindAll() }
            analysisExecutor.shutdown()
        }
    }

    Card(modifier = Modifier.fillMaxWidth()) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(260.dp),
        ) {
            AndroidView(
                factory = { previewView },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(260.dp),
            )
        }
    }
}

@Composable
private fun OrganisationCamera(onOutcome: (QrScanOutcome) -> Unit) {
    val context = LocalContext.current
    val login = loginJourney()
    val lifecycleOwner = LocalLifecycleOwner.current
    var hasCameraPermission by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (!granted) login?.finish(End.UNAVAILABLE)
        hasCameraPermission = granted
    }
    if (hasCameraPermission) {
        CameraPreviewBox(lifecycleOwner, onOutcome)
    } else {
        Text(stringResource(R.string.organisation_discovery_camera_needed))
        Button(onClick = { permissionLauncher.launch(Manifest.permission.CAMERA) }) {
            Text(stringResource(R.string.organisation_discovery_camera_allow))
        }
    }
}

@Composable
fun OrganisationDiscoveryQrScannerDialog(
    onCancel: () -> Unit,
    onContinue: (String) -> Unit,
    camera: @Composable ((QrScanOutcome) -> Unit) -> Unit = { OrganisationCamera(it) },
) {
    val login = loginJourney()
    var pending by remember { mutableStateOf<QrScanOutcome.Organisation?>(null) }
    var scanError by remember { mutableStateOf<Int?>(null) }
    val scanGate = remember { PairingScanGate() }
    val confirmationGate = remember { OrganisationDiscoveryConfirmationGate() }
    fun cancelScan() {
        pending?.serverUrl?.let(confirmationGate::cancel)
        onCancel()
    }

    Dialog(onDismissRequest = ::cancelScan) {
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                val offer = pending
                if (offer == null) {
                    Text(stringResource(R.string.organisation_discovery_scan_title), style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(R.string.organisation_discovery_scan_instructions), style = MaterialTheme.typography.bodyMedium)
                    scanError?.let { message ->
                        Text(stringResource(message), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                        OrganisationAddressAction(message, ::cancelScan)
                    }
                    camera { outcome ->
                        if (pending != null) return@camera
                        when (outcome) {
                            is QrScanOutcome.Organisation -> {
                                if (scanGate.accept(outcome.serverUrl, fromCamera = true)) {
                                    login?.begin()
                                    confirmationGate.offer(outcome.serverUrl)
                                    pending = outcome
                                    scanError = null
                                }
                            }
                            is QrScanOutcome.RejectedOffer,
                            is QrScanOutcome.ValidOffer -> {
                                login?.finish(End.INVALID)
                                scanError = when (outcome) {
                                    is QrScanOutcome.RejectedOffer -> scanProblem(outcome.code, R.string.organisation_discovery_invalid_qr)
                                    else -> R.string.organisation_scan_personal
                                }
                            }
                            is QrScanOutcome.IgnoredNonLumenBox, QrScanOutcome.NoQrFound -> Unit
                        }
                    }
                    OutlinedButton(onClick = ::cancelScan, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.pairing_cancel))
                    }
                } else {
                    val pendingServerUrl = offer.serverUrl
                    OrganisationDiscoveryConfirmationContent(
                        serverUrl = pendingServerUrl,
                        messageResourceId = offer.confirmationMessage,
                        onContinue = {
                            confirmationGate.continueToSignIn(pendingServerUrl)?.let(onContinue)
                        },
                        onCancel = ::cancelScan,
                        onScanAgain = {
                            confirmationGate.cancel(pendingServerUrl)
                            scanGate.release()
                            pending = null
                            scanError = null
                        },
                    )
                }
            }
        }
    }
}

@Composable
fun OrganisationDiscoveryConfirmationDialog(
    serverUrl: String,
    onCancel: () -> Unit,
    onContinue: (String) -> Unit,
    messageResourceId: Int = R.string.organisation_discovery_confirm_message,
) {
    Dialog(onDismissRequest = onCancel) {
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OrganisationDiscoveryConfirmationContent(
                    serverUrl = serverUrl,
                    onCancel = onCancel,
                    onContinue = { onContinue(serverUrl) },
                    messageResourceId = messageResourceId,
                )
            }
        }
    }
}

@Composable
private fun OrganisationDiscoveryConfirmationContent(
    serverUrl: String,
    onCancel: () -> Unit,
    onContinue: () -> Unit,
    onScanAgain: (() -> Unit)? = null,
    messageResourceId: Int = R.string.organisation_discovery_confirm_message,
) {
    Text(stringResource(R.string.organisation_discovery_confirm_title), style = MaterialTheme.typography.titleMedium)
    Text(stringResource(messageResourceId), style = MaterialTheme.typography.bodyMedium)
    Text(serverUrl, style = MaterialTheme.typography.bodyLarge)
    Button(
        onClick = onContinue,
        modifier = Modifier.fillMaxWidth().testTag("organisation-discovery-continue"),
    ) {
        Text(stringResource(R.string.organisation_discovery_continue))
    }
    onScanAgain?.let { scanAgain ->
        OutlinedButton(onClick = scanAgain, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.organisation_discovery_scan_again))
        }
    }
    OutlinedButton(onClick = onCancel, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.pairing_cancel))
    }
}
