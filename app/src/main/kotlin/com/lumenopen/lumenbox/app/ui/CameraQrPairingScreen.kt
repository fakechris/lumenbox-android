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
    isBusy: Boolean,
    externalError: String?,
    onPairRequested: (qrUri: String, macDisplayName: String, deviceName: String) -> Unit,
    onOrganisationOffer: (String) -> Unit,
    onOrganisationConfirmed: (String) -> Unit,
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
    var macDisplayName by remember(defaultMacName) { mutableStateOf(defaultMacName) }
    var deviceName by remember {
        mutableStateOf(
            listOfNotNull(Build.MANUFACTURER?.takeIf { it.isNotBlank() }, Build.MODEL?.takeIf { it.isNotBlank() })
                .joinToString(" ")
                .ifBlank { "Android Phone" }
        )
    }
    var manualUri by remember(initialPairingUri) { mutableStateOf("") }
    var scanError by remember { mutableStateOf<String?>(null) }
    var confirmation by remember { mutableStateOf<QrScanOutcome.ValidOffer?>(null) }
    var organisationDiscoveryServerUrl by remember { mutableStateOf<String?>(null) }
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
    fun scanErrorMessage(code: String): String {
        val expired = code == "expired_pairing_offer"
        login?.finish(if (expired) End.TIMEOUT else End.INVALID)
        return context.getString(if (expired) R.string.pairing_expired else R.string.pairing_invalid)
    }

    LaunchedEffect(initialPairingUri) {
        val uri = initialPairingUri?.trim().orEmpty()
        if (uri.isNotEmpty() && scanGate.accept(uri, fromCamera = false)) {
            login?.begin()
            when (val outcome = PairingQrDecoder.evaluateDecodedText(uri)) {
                is QrScanOutcome.ValidOffer -> {
                    scanError = null
                    confirmation = outcome
                }
                is QrScanOutcome.OrganisationOffer -> onOrganisationOffer(outcome.serverUrl)
                is QrScanOutcome.OrganisationDiscoveryOffer -> {
                    organisationDiscoveryConfirmationGate.offer(outcome.serverUrl)
                    organisationDiscoveryServerUrl = outcome.serverUrl
                    scanError = null
                }
                is QrScanOutcome.RejectedOffer -> {
                    scanGate.release()
                    scanError = scanErrorMessage(outcome.code)
                }
                else -> {
                    scanGate.release()
                    scanError = scanErrorMessage("")
                }
            }
        }
    }

    confirmation?.let { offer ->
        val fingerprint = remember(offer) {
            MessageDigest.getInstance("SHA-256").digest(offer.offer.hostPublicKey)
                .joinToString("") { "%02X".format(it.toInt() and 0xff) }.chunked(8).joinToString(" ")
        }
        AlertDialog(
            onDismissRequest = onCancel,
            title = { Text(stringResource(R.string.pairing_confirm)) },
            text = {
                Text(stringResource(R.string.pairing_fingerprint, macDisplayName.ifBlank { defaultMacName }, fingerprint))
            },
            confirmButton = {
                Button(onClick = {
                    confirmation = null
                    attemptedOfferUri = offer.rawUri
                    onPairRequested(offer.rawUri, macDisplayName.ifBlank { defaultMacName }, deviceName.ifBlank { "Android Phone" })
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
                login?.begin()
                scanMode = true
                if (!hasCameraPermission) permissionLauncher.launch(Manifest.permission.CAMERA)
            }, enabled = !isBusy) { Text(stringResource(R.string.pairing_scan)) }
            OutlinedButton(onClick = { scanMode = false }, enabled = !isBusy) {
                Text(stringResource(R.string.pairing_paste))
            }
        }

        OutlinedTextField(
            value = macDisplayName,
            onValueChange = { macDisplayName = it },
            label = { Text(stringResource(R.string.pairing_mac_name)) },
            singleLine = true,
            enabled = !isBusy,
            modifier = Modifier.fillMaxWidth(),
        )

        OutlinedTextField(
            value = deviceName,
            onValueChange = { deviceName = it },
            label = { Text(stringResource(R.string.pairing_phone_name)) },
            singleLine = true,
            enabled = !isBusy,
            modifier = Modifier.fillMaxWidth(),
        )

        val activeError = externalError ?: scanError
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
        } else if (scanMode && hasCameraPermission && confirmation == null && organisationDiscoveryServerUrl == null) {
            CameraPreviewBox(
                lifecycleOwner = lifecycleOwner,
                onQrOutcome = { outcome ->
                    if (outcome !is QrScanOutcome.RejectedOffer || scanError == null) login?.begin()
                    when (outcome) {
                        is QrScanOutcome.ValidOffer -> {
                            if (scanGate.accept(outcome.rawUri, fromCamera = true)) {
                                scanError = null
                                confirmation = outcome
                            }
                        }
                        is QrScanOutcome.RejectedOffer -> {
                            scanError = scanErrorMessage(outcome.code)
                        }
                        is QrScanOutcome.OrganisationOffer -> onOrganisationOffer(outcome.serverUrl)
                        is QrScanOutcome.OrganisationDiscoveryOffer -> {
                            if (scanGate.accept(outcome.serverUrl, fromCamera = true)) {
                                organisationDiscoveryConfirmationGate.offer(outcome.serverUrl)
                                organisationDiscoveryServerUrl = outcome.serverUrl
                                scanError = null
                            }
                        }
                        is QrScanOutcome.IgnoredNonLumenBox, QrScanOutcome.NoQrFound -> Unit
                    }
                },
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
                    login?.begin()
                    when (val outcome = PairingQrDecoder.evaluateDecodedText(manualUri)) {
                        is QrScanOutcome.ValidOffer -> {
                            if (scanGate.accept(outcome.rawUri, fromCamera = false)) {
                                scanError = null
                                manualUri = ""
                                confirmation = outcome
                            }
                        }
                        is QrScanOutcome.RejectedOffer -> {
                            scanError = scanErrorMessage(outcome.code)
                        }
                        is QrScanOutcome.OrganisationOffer -> onOrganisationOffer(outcome.serverUrl)
                        is QrScanOutcome.OrganisationDiscoveryOffer -> {
                            if (scanGate.accept(outcome.serverUrl, fromCamera = false)) {
                                manualUri = ""
                                organisationDiscoveryConfirmationGate.offer(outcome.serverUrl)
                                organisationDiscoveryServerUrl = outcome.serverUrl
                                scanError = null
                            }
                        }
                        else -> {
                            scanError = scanErrorMessage("")
                        }
                    }
                },
                enabled = manualUri.isNotBlank(),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(R.string.pairing_verify))
            }
        }
    }
    organisationDiscoveryServerUrl?.let { serverUrl ->
        OrganisationDiscoveryConfirmationDialog(
            serverUrl = serverUrl,
            onCancel = {
                login?.finish(End.CANCELLED)
                organisationDiscoveryConfirmationGate.cancel(serverUrl)
                organisationDiscoveryServerUrl = null
                scanGate.release(serverUrl)
            },
            onContinue = { confirmedServerUrl ->
                organisationDiscoveryConfirmationGate.continueToSignIn(confirmedServerUrl)?.let { confirmed ->
                    organisationDiscoveryServerUrl = null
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
                                if (outcome is QrScanOutcome.ValidOffer || outcome is QrScanOutcome.RejectedOffer || outcome is QrScanOutcome.OrganisationOffer || outcome is QrScanOutcome.OrganisationDiscoveryOffer) {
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
fun OrganisationDiscoveryQrScannerDialog(
    onCancel: () -> Unit,
    onContinue: (String) -> Unit,
) {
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
    var serverUrl by remember { mutableStateOf<String?>(null) }
    var scanError by remember { mutableStateOf<String?>(null) }
    val scanGate = remember { PairingScanGate() }
    val confirmationGate = remember { OrganisationDiscoveryConfirmationGate() }
    fun cancelScan() {
        serverUrl?.let(confirmationGate::cancel)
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
                if (serverUrl == null) {
                    Text(stringResource(R.string.organisation_discovery_scan_title), style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(R.string.organisation_discovery_scan_instructions), style = MaterialTheme.typography.bodyMedium)
                    if (hasCameraPermission) {
                        CameraPreviewBox(lifecycleOwner) { outcome ->
                            when (outcome) {
                                is QrScanOutcome.OrganisationDiscoveryOffer -> {
                                    if (scanGate.accept(outcome.serverUrl, fromCamera = true)) {
                                        login?.begin()
                                        confirmationGate.offer(outcome.serverUrl)
                                        serverUrl = outcome.serverUrl
                                        scanError = null
                                    }
                                }
                                is QrScanOutcome.RejectedOffer,
                                is QrScanOutcome.ValidOffer,
                                is QrScanOutcome.OrganisationOffer -> {
                                    login?.finish(End.INVALID)
                                    scanError = context.getString(R.string.organisation_discovery_invalid_qr)
                                }
                                is QrScanOutcome.IgnoredNonLumenBox, QrScanOutcome.NoQrFound -> Unit
                            }
                        }
                    } else {
                        Text(stringResource(R.string.organisation_discovery_camera_needed))
                        Button(onClick = { permissionLauncher.launch(Manifest.permission.CAMERA) }) {
                            Text(stringResource(R.string.organisation_discovery_camera_allow))
                        }
                    }
                    scanError?.let { message ->
                        Text(message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                    }
                    OutlinedButton(onClick = ::cancelScan, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.pairing_cancel))
                    }
                } else {
                    val pendingServerUrl = serverUrl.orEmpty()
                    OrganisationDiscoveryConfirmationContent(
                        serverUrl = pendingServerUrl,
                        onContinue = {
                            confirmationGate.continueToSignIn(pendingServerUrl)?.let(onContinue)
                        },
                        onCancel = ::cancelScan,
                        onScanAgain = {
                            confirmationGate.cancel(pendingServerUrl)
                            scanGate.release()
                            serverUrl = null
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
