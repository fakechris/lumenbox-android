package com.lumenopen.lumenbox.app.health

import android.app.Application
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStoreOwner

/** The scanner, server confirmation, browser and OAuth callback belong to one attempt. */
internal class LoginJourney(application: Application) : AndroidViewModel(application) {
    var current: Attempt? = null
        private set

    fun begin(): Attempt? {
        if (current == null) current = getApplication<Application>().startJourney(Event.LOGIN)
        return current
    }

    fun finish(end: End, attempt: Attempt? = current) {
        attempt?.finish(end)
        if (attempt === current) current = null
    }

    override fun onCleared() = finish(End.ABANDONED)
}

@Composable
internal fun loginJourney(): LoginJourney? {
    val owner = LocalActivity.current as? ViewModelStoreOwner ?: return null
    return ViewModelProvider(owner)[LoginJourney::class.java]
}
