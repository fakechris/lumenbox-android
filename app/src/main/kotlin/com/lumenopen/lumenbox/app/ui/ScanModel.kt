package com.lumenopen.lumenbox.app.ui

import android.app.Application
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.lumenopen.lumenbox.app.SessionRuntime
import com.lumenopen.lumenbox.app.health.End
import com.lumenopen.lumenbox.app.health.LoginJourney
import com.lumenopen.lumenbox.app.health.journeyEnd
import com.lumenopen.lumenbox.pairing.QrScanOutcome
import com.lumenopen.lumenbox.pairing.ScanDoors
import com.lumenopen.lumenbox.pairing.ScanEnd
import com.lumenopen.lumenbox.pairing.ScanFlow

/** What this phone is called where the person sees their signed-in devices. */
internal val defaultDeviceName: String by lazy {
    listOfNotNull(Build.MANUFACTURER?.takeIf { it.isNotBlank() }, Build.MODEL?.takeIf { it.isNotBlank() })
        .joinToString(" ")
        .ifBlank { "Android Phone" }
}

/**
 * Holds the one scan while the phone is turned: the page stays as it was, a code is not asked about twice,
 * and a sign-in under way is not cut off. Nothing of it is written to disk.
 */
internal class ScanModel(app: Application, login: LoginJourney) : AndroidViewModel(app) {
    val flow = ScanFlow(
        doors = Doors(),
        scope = viewModelScope,
        elapsedMillis = SystemClock::elapsedRealtime,
        onBegun = { login.begin() },
        onEnded = {
            if (it is ScanEnd.Failed) Log.w("Scan", failureName(it.error))
            login.finish(it.journeyEnd())
        },
    )

    /** Each step borrows the sessions for itself, because the screen that started it may be gone before its end. */
    private inner class Doors : ScanDoors {
        override suspend fun describe(offer: QrScanOutcome.OrganisationOffer) = sessions { it.organisation.describeCode(offer) }

        override suspend fun signIn(offer: QrScanOutcome.OrganisationOffer) =
            sessions { it.organisation.signInWithCode(offer, defaultDeviceName) }

        override suspend fun describe(offer: QrScanOutcome.ValidOffer) = sessions { it.describePersonalMac(offer.offer) }

        override suspend fun pair(offer: QrScanOutcome.ValidOffer, macName: String) =
            sessions { it.pairPersonalMac(offer.rawUri, macName, defaultDeviceName) }

        private suspend fun <T> sessions(step: suspend (SessionRuntime) -> T): T =
            SessionRuntime.acquire(getApplication<Application>()).use { step(it.runtime) }
    }
}

internal fun ScanEnd.journeyEnd(): End = when (this) {
    ScanEnd.Success -> End.SUCCESS
    ScanEnd.Cancelled -> End.CANCELLED
    ScanEnd.Expired -> End.TIMEOUT
    ScanEnd.Invalid -> End.INVALID
    ScanEnd.NotLetIn -> End.AUTH
    is ScanEnd.Failed -> error.journeyEnd()
}

@Composable
internal fun scanModel(): ScanModel {
    val activity = checkNotNull(LocalActivity.current) { "A scan belongs to the activity it is shown in" }
    val owner = activity as ViewModelStoreOwner
    val factory = viewModelFactory {
        initializer { ScanModel(activity.application, ViewModelProvider(owner)[LoginJourney::class.java]) }
    }
    return ViewModelProvider(owner, factory)[ScanModel::class.java]
}
