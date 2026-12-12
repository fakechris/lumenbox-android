package com.lumenopen.lumenbox.app.sync

import android.content.Context
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.Operation
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.lumenopen.lumenbox.app.AppInstallationStore
import androidx.work.workDataOf
import com.lumenopen.lumenbox.app.NsdLanDiscoveryProvider
import com.lumenopen.lumenbox.app.security.AndroidKeyStoreVault
import com.lumenopen.lumenbox.auth.OrganisationTokenManager
import com.lumenopen.lumenbox.auth.PkceOAuthClient
import com.lumenopen.lumenbox.contract.ApiEnvelopeException
import com.lumenopen.lumenbox.conversation.ConversationAndBoardCoordinator
import com.lumenopen.lumenbox.conversation.LightManagementCoordinator
import com.lumenopen.lumenbox.inbox.NeedsYouInboxCoordinator
import com.lumenopen.lumenbox.relay.WebSocketRelayConnector
import com.lumenopen.lumenbox.session.OrganisationSessionCoordinator
import com.lumenopen.lumenbox.session.PersonalMacSessionCoordinator
import com.lumenopen.lumenbox.storage.InstallationConnection
import kotlinx.coroutines.CancellationException
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * WorkManager background sync worker (`docs/110 §2`, INV-2257).
 *
 * Replays idempotent multimedia `/uploads` + `/conversations/{id}/messages` bundles, `ShowUI`
 * card actions, and non-secret `Needs you` decisions once network connectivity returns, then
 * advances local state via `GET /api/v1/changes?since=<durableSeq>`.
 */
class OutboundSyncWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val targetConnectionId = inputData.getString(KEY_CONNECTION_ID)
        val vault = AndroidKeyStoreVault(applicationContext)
        val store = AppInstallationStore.get(applicationContext)
        val lockDir = File(applicationContext.noBackupFilesDir, "locks")
        val tokenManager = OrganisationTokenManager(
            store = store,
            vault = vault,
            lockDirectory = lockDir,
            refreshRoundTrip = { baseOrigin, req ->
                val headers = LinkedHashMap(req.headers)
                req.idempotencyKey?.let { headers["Idempotency-Key"] = it }
                OrganisationSessionCoordinator.defaultHttpsRoundTrip(baseOrigin, req, headers)
            },
        )
        val oauthClient = PkceOAuthClient(
            unauthenticatedRoundTrip = { baseOrigin, req ->
                val headers = LinkedHashMap(req.headers)
                req.idempotencyKey?.let { headers["Idempotency-Key"] = it }
                OrganisationSessionCoordinator.defaultHttpsRoundTrip(baseOrigin, req, headers)
            },
        )
        val orgCoordinator = OrganisationSessionCoordinator(
            store = store,
            vault = vault,
            oauthClient = oauthClient,
            tokenManager = tokenManager,
        )

        val candidates = if (!targetConnectionId.isNullOrBlank()) {
            listOfNotNull(store.findById(targetConnectionId))
        } else {
            store.listConnections()
        }

        var shouldRetry = false
        for (conn in candidates) {
            val personalCoordinator = if (conn.kind == InstallationConnection.Kind.PERSONAL_MAC) {
                PersonalMacSessionCoordinator(
                    store = store,
                    connector = WebSocketRelayConnector(
                        lanDiscovery = NsdLanDiscoveryProvider(applicationContext),
                    ),
                    vault = vault,
                    lockDirectory = lockDir,
                )
            } else {
                null
            }
            try {
                val transport = when (conn.kind) {
                    InstallationConnection.Kind.PERSONAL_MAC -> {
                        val macCoord = personalCoordinator!!
                        val session = runCatching { macCoord.reconnect() }.getOrNull()
                        if (session == null) {
                            shouldRetry = true
                            continue
                        }
                        macCoord.activeApiTransport() ?: run {
                            if (store.findById(conn.id)?.connId == conn.connId) shouldRetry = true
                            null
                        }
                    }
                    InstallationConnection.Kind.ORGANISATION ->
                        orgCoordinator.transportForOrganisation(conn.id, conn.connId)
                }

                if (transport == null) continue
                val inboxCoordinator = NeedsYouInboxCoordinator(
                    connectionId = conn.id,
                    store = store,
                    transportProvider = { transport },
                    organisationSessionId = conn.connId.takeIf { conn.kind == InstallationConnection.Kind.ORGANISATION },
                )
                val conversationCoordinator = ConversationAndBoardCoordinator(
                    connectionId = conn.id,
                    store = store,
                    transportProvider = { transport },
                )
                val lightManagementCoordinator = LightManagementCoordinator(
                    connectionId = conn.id,
                    store = store,
                    transportProvider = { transport },
                )

                if (inboxCoordinator.replayPendingDecisions().shouldRetry) shouldRetry = true
                lightManagementCoordinator.flushPendingConversationCreations()
                conversationCoordinator.flushPendingConversationsQueue()
                conversationCoordinator.syncDurableChanges()

                if (conversationCoordinator.hasAutomaticallyRetriablePrompts() ||
                    lightManagementCoordinator.hasAutomaticallyRetriableConversationDrafts()
                ) {
                    shouldRetry = true
                }
            } catch (err: CancellationException) {
                throw err
            } catch (err: ApiEnvelopeException) {
                if (!err.envelope.isAccessRemoved) {
                    shouldRetry = true
                }
            } catch (_: Throwable) {
                shouldRetry = true
            } finally {
                personalCoordinator?.closeActiveSession()
            }
        }

        return if (shouldRetry) Result.retry() else Result.success()
    }

    companion object {
        private const val KEY_CONNECTION_ID = "connection_id"
        private const val WORK_PREFIX = "lumenbox_outbound_sync"

        /**
         * Asks WorkManager to carry the outbox of [connectionId] once the phone is connected, and hands
         * back the asking (`INV-2955`): WorkManager says in it, and only in it, whether the request was
         * taken — nothing is thrown for one that was not. [carryOutbox] reads it for a caller that
         * speaks of the outbox's going.
         */
        fun enqueueForConnection(context: Context, connectionId: String): Operation {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val req = OneTimeWorkRequestBuilder<OutboundSyncWorker>()
                .setConstraints(constraints)
                .setInputData(workDataOf(KEY_CONNECTION_ID to connectionId))
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.SECONDS)
                .build()
            return WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
                "${WORK_PREFIX}_$connectionId",
                ExistingWorkPolicy.APPEND_OR_REPLACE,
                req,
            )
        }

        /**
         * The outbox of [connectionId] asked for, as [enqueueForConnection] asks, and whether WorkManager
         * took the asking. Not taken — it would not have the request, or could not be asked — what was
         * saved is in the outbox still, with nothing set to carry it: it goes when the person next syncs
         * in the app.
         */
        suspend fun carryOutbox(context: Context, connectionId: String): Boolean =
            carried({ enqueueForConnection(context, connectionId) }) { err ->
                Log.w(TAG, "the outbox could not be handed to WorkManager", err)
            }
    }
}

private const val TAG = "OutboundSync"
