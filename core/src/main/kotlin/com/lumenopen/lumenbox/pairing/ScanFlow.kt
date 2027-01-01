package com.lumenopen.lumenbox.pairing

import com.lumenopen.lumenbox.auth.OAuthExchangeOutcome
import com.lumenopen.lumenbox.session.OrganisationPairingError
import com.lumenopen.lumenbox.session.organisationPairingError
import java.net.URI
import java.security.MessageDigest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** What a scan asks of an organisation's server and of a personal Mac. Asking what a code is spends nothing. */
interface ScanDoors {
    suspend fun describe(offer: QrScanOutcome.OrganisationOffer): PairingCodeAnswer

    suspend fun signIn(offer: QrScanOutcome.OrganisationOffer): OAuthExchangeOutcome

    suspend fun describe(offer: QrScanOutcome.ValidOffer): PairingCodeAnswer

    /** Pairs with the Mac, listed under [macName]. False when the Mac paired the phone and did not sign it in. */
    suspend fun pair(offer: QrScanOutcome.ValidOffer, macName: String): Boolean
}

/** How an attempt to sign in by a scan ended, for the app's diagnostics. */
sealed interface ScanEnd {
    data object Success : ScanEnd
    data object Cancelled : ScanEnd
    data object Expired : ScanEnd
    data object Invalid : ScanEnd

    /** The server answered, and did not let this phone in (yet). */
    data object NotLetIn : ScanEnd
    data class Failed(val error: Throwable) : ScanEnd
}

/** Why a code led nowhere. Every one of them ends in "Keep scanning", and none names whose the code was. */
sealed interface ScanProblem {
    /** Some other QR code, or a link that is not one of LumenBox's. */
    data object NotOurs : ScanProblem

    /** The photo chosen has no QR code in it. */
    data object NothingInPhoto : ScanProblem
    data object Expired : ScanProblem
    data object Used : ScanProblem

    /** Not a code its server knows. */
    data object Unknown : ScanProblem

    /** An organisation's link to an address no phone may sign in at. */
    data object UnsafeAddress : ScanProblem

    /** An organisation's link that points at the phone itself. */
    data object LocalAddress : ScanProblem

    /** The Admins have to let the person in first, and the server gave nothing to wait with; the message is its own. */
    data class WaitingForAdmins(val message: String?) : ScanProblem

    /** The organisation's server did not take the code, or did not answer. */
    data class Organisation(val error: OrganisationPairingError) : ScanProblem

    /** The Mac did not answer, or did not take the code. */
    data object Mac : ScanProblem
}

/** What the one confirmation page says. A null part was not said by the server or the Mac. */
sealed interface ScanConfirmation {
    val name: String?

    /** @param server the server's address as a person reads it (`box.example.com`). */
    data class Organisation(val server: String, override val name: String?, val account: String?) : ScanConfirmation

    /** [relay] and [fingerprint] are for "Connection details" only: a fingerprint is not something to confirm by. */
    class Mac(override val name: String?, val relay: String, val fingerprint: String, val hostPublicKey: ByteArray) : ScanConfirmation
}

/**
 * One scan, from the camera to the home screen: whatever code is read — an organisation's sign-in code, an
 * organisation's address, a personal Mac's code — goes to its own page, and one confirmation is all it asks.
 * What the code is, and whether it still works, is the server's or the Mac's to say ([PairingCodeAnswer]);
 * this only holds which page shows it.
 *
 * A code works for a short time, and what it names is shown for no longer: when its time is over the names
 * are dropped from here, not only from the screen.
 *
 * Everything here is called from one thread, [scope]'s; a cancelled scope leaves the phase as it was.
 *
 * @param elapsedMillis a clock nobody sets, which also runs while the phone sleeps.
 */
class ScanFlow(
    private val doors: ScanDoors,
    private val scope: CoroutineScope,
    private val elapsedMillis: () -> Long,
    private val onBegun: () -> Unit = {},
    private val onEnded: (ScanEnd) -> Unit = {},
) {
    sealed interface Phase {
        /** No scan is on screen. */
        data object Closed : Phase

        /** The camera is looking. */
        data object Scanning : Phase

        /** A code was read, and its server or Mac is being asked what it is. */
        data object Checking : Phase
        data class Confirming(val confirmation: ScanConfirmation) : Phase

        /** Confirmed, and under way. */
        data object Connecting : Phase

        /** An organisation's address with no code: the person signs in there. */
        data class AtAddress(val serverUrl: String) : Phase

        /** An Admin has to let the person in, and this phone waits for it: the app goes to the waiting page. */
        data object WaitingForAdmins : Phase
        data class Problem(val problem: ScanProblem) : Phase

        /** Done: the app goes to its home screen. */
        data object Arrived : Phase
    }

    private val _phase = MutableStateFlow<Phase>(Phase.Closed)
    val phase: StateFlow<Phase> = _phase.asStateFlow()

    /** The code that is being asked about or stands to be confirmed. */
    private var standing: QrScanOutcome? = null

    private var deadline: Long? = null
    private var timer: Job? = null
    private var asking: Job? = null

    /** The camera still points at the code that just failed for a moment after "Keep scanning". */
    private var lastRead: QrScanOutcome? = null
    private var ignoredUntil = 0L

    /** Confirmed and under way: another code must not cut across, and closing would lose it. */
    private val isBusy: Boolean get() = _phase.value == Phase.Connecting

    /** Opens the scanner. */
    fun start() {
        if (isBusy) return
        letGo()
        lastRead = null
        _phase.value = Phase.Scanning
    }

    /** From the camera, which reads the same code many times a second: only while it is looking. */
    fun seen(outcome: QrScanOutcome) {
        if (_phase.value != Phase.Scanning || outcome == QrScanOutcome.NoQrFound) return
        if (outcome.sameCodeAs(lastRead) && elapsedMillis() < ignoredUntil) return
        open(outcome)
    }

    /** From a photo, a pasted link, or a link the app was opened with. The page changes at once. */
    fun open(outcome: QrScanOutcome) {
        if (isBusy) return
        letGo()
        lastRead = outcome
        when (outcome) {
            is QrScanOutcome.OrganisationOffer -> ask(outcome, { doors.describe(outcome) }) { answer ->
                ScanConfirmation.Organisation(
                    server = serverName(outcome.serverUrl), name = answer.installation, account = answer.account,
                )
            }
            is QrScanOutcome.ValidOffer -> ask(outcome, { doors.describe(outcome) }) { answer ->
                ScanConfirmation.Mac(
                    name = answer.installation,
                    relay = outcome.offer.relayUrl,
                    fingerprint = fingerprint(outcome.offer.hostPublicKey),
                    hostPublicKey = outcome.offer.hostPublicKey,
                )
            }
            is QrScanOutcome.OrganisationDiscoveryOffer -> {
                onBegun()
                _phase.value = Phase.AtAddress(outcome.serverUrl)
            }
            is QrScanOutcome.RejectedOffer -> refuse(
                when {
                    outcome.code == "expired_pairing_offer" -> ScanProblem.Expired
                    outcome.code == "invalid_organisation_loopback" -> ScanProblem.LocalAddress
                    outcome.code.startsWith("invalid_organisation_") -> ScanProblem.UnsafeAddress
                    else -> ScanProblem.NotOurs
                },
            )
            is QrScanOutcome.IgnoredNonLumenBox -> refuse(ScanProblem.NotOurs)
            QrScanOutcome.NoQrFound -> refuse(ScanProblem.NothingInPhoto)
        }
    }

    /** From the field for a phone with no camera: a link, or an organisation's address. */
    fun enter(text: String) {
        val typed = text.trim()
        if (isBusy || typed.isEmpty()) return
        val read = PairingQrDecoder.evaluateDecodedText(typed)
        if (read is QrScanOutcome.IgnoredNonLumenBox) {
            letGo()
            onBegun()
            _phase.value = Phase.AtAddress(typed)
        } else {
            open(read)
        }
    }

    /** "Keep scanning": what was read is let go, and nothing was spent. */
    fun scanAgain() {
        if (isBusy) return
        letGo()
        ignoredUntil = elapsedMillis() + SAME_CODE_MILLIS
        _phase.value = Phase.Scanning
    }

    /** "Cancel", or the scanner's cross. */
    fun close() {
        if (isBusy || _phase.value == Phase.Closed) return
        val now = _phase.value
        val arrived = now == Phase.Arrived || now == Phase.WaitingForAdmins || now is Phase.AtAddress
        letGo()
        _phase.value = Phase.Closed
        if (!arrived) onEnded(ScanEnd.Cancelled)
    }

    /**
     * Drops the names of a code whose time is over. The timer calls it; so does the app as it comes back to
     * the front, where a timer that could not run is late.
     */
    fun checkTime() {
        val until = deadline ?: return
        if (_phase.value is Phase.Confirming && elapsedMillis() >= until) fail(ScanProblem.Expired, ScanEnd.Expired)
    }

    /** The one confirmation: the code is spent, and the phone is signed in or paired. */
    fun confirm(macName: String = "") {
        checkTime()
        val offer = standing
        if (_phase.value !is Phase.Confirming || offer == null) return
        letGo()
        _phase.value = Phase.Connecting
        scope.launch {
            _phase.value = when (offer) {
                is QrScanOutcome.OrganisationOffer -> signIn(offer)
                is QrScanOutcome.ValidOffer -> pair(offer, macName)
                else -> Phase.Scanning
            }
        }
    }

    private suspend fun signIn(offer: QrScanOutcome.OrganisationOffer): Phase = try {
        when (val outcome = doors.signIn(offer)) {
            is OAuthExchangeOutcome.Authenticated -> {
                onEnded(ScanEnd.Success)
                Phase.Arrived
            }
            is OAuthExchangeOutcome.AskedToJoin -> {
                onEnded(ScanEnd.NotLetIn)
                if (outcome.wait != null) Phase.WaitingForAdmins else Phase.Problem(ScanProblem.WaitingForAdmins(outcome.message))
            }
        }
    } catch (err: Exception) {
        // A wait that timed out is a cancellation too: only this scan's own ends it here.
        currentCoroutineContext().ensureActive()
        onEnded(ScanEnd.Failed(err))
        val error = organisationPairingError(err)
        // The refusal says only that the code does not work; which of the three it is, its server says when asked.
        val over = if (error == OrganisationPairingError.CodeNotAccepted) whyOver { doors.describe(offer) } else null
        Phase.Problem(over ?: ScanProblem.Organisation(error))
    }

    private suspend fun pair(offer: QrScanOutcome.ValidOffer, macName: String): Phase = try {
        onEnded(if (doors.pair(offer, macName)) ScanEnd.Success else ScanEnd.NotLetIn)
        Phase.Arrived
    } catch (err: Exception) {
        // A wait that timed out is a cancellation too: only this scan's own ends it here.
        currentCoroutineContext().ensureActive()
        onEnded(ScanEnd.Failed(err))
        Phase.Problem(whyOver { doors.describe(offer) } ?: ScanProblem.Mac)
    }

    private suspend fun whyOver(ask: suspend () -> PairingCodeAnswer): ScanProblem? = try {
        problemOf(ask())
    } catch (_: Exception) {
        currentCoroutineContext().ensureActive()
        null
    }

    private fun problemOf(answer: PairingCodeAnswer): ScanProblem? = when (answer) {
        PairingCodeAnswer.Expired -> ScanProblem.Expired
        PairingCodeAnswer.Used -> ScanProblem.Used
        PairingCodeAnswer.Unknown -> ScanProblem.Unknown
        is PairingCodeAnswer.Works -> null
    }

    private fun ask(
        offer: QrScanOutcome,
        describe: suspend () -> PairingCodeAnswer,
        confirmation: (PairingCodeAnswer.Works) -> ScanConfirmation,
    ) {
        onBegun()
        standing = offer
        _phase.value = Phase.Checking
        // Counted from before the question, so the names go no later than the code does.
        val asked = elapsedMillis()
        asking = scope.launch {
            val answer = try {
                describe()
            } catch (err: Exception) {
                currentCoroutineContext().ensureActive()
                val problem = if (offer is QrScanOutcome.ValidOffer) ScanProblem.Mac
                else ScanProblem.Organisation(organisationPairingError(err))
                return@launch fail(problem, ScanEnd.Failed(err))
            }
            // Another code was read meanwhile: this answer changes nothing.
            currentCoroutineContext().ensureActive()
            if (answer !is PairingCodeAnswer.Works) {
                val problem = checkNotNull(problemOf(answer))
                return@launch fail(problem, if (answer == PairingCodeAnswer.Expired) ScanEnd.Expired else ScanEnd.Invalid)
            }
            val until = asked + (answer.seconds ?: UNSAID_SECONDS) * 1_000L
            deadline = until
            _phase.value = Phase.Confirming(confirmation(answer))
            checkTime()
            if (deadline == null) return@launch
            timer = scope.launch {
                while (elapsedMillis() < until) delay((until - elapsedMillis()).coerceAtLeast(1))
                checkTime()
            }
        }
    }

    private fun refuse(problem: ScanProblem) {
        onBegun()
        fail(problem, if (problem == ScanProblem.Expired) ScanEnd.Expired else ScanEnd.Invalid)
    }

    private fun fail(problem: ScanProblem, end: ScanEnd) {
        letGo()
        _phase.value = Phase.Problem(problem)
        onEnded(end)
    }

    /** Lets go of the code that stood: its time, and the question asked about it. */
    private fun letGo() {
        standing = null
        deadline = null
        timer?.cancel()
        timer = null
        asking?.cancel()
        asking = null
    }

    private fun QrScanOutcome.sameCodeAs(other: QrScanOutcome?): Boolean = when (this) {
        is QrScanOutcome.ValidOffer -> other is QrScanOutcome.ValidOffer && other.rawUri == rawUri
        else -> this == other
    }

    companion object {
        /**
         * How long a code is taken to work where nothing said so. Codes have always lasted two minutes, so no
         * name from one is shown for longer than that.
         */
        private const val UNSAID_SECONDS = 120
        private const val SAME_CODE_MILLIS = 1_500L

        private fun serverName(url: String): String =
            runCatching { URI(url).authority }.getOrNull() ?: url

        private fun fingerprint(publicKey: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(publicKey)
                .joinToString("") { "%02X".format(it.toInt() and 0xff) }.chunked(8).joinToString(" ")
    }
}
