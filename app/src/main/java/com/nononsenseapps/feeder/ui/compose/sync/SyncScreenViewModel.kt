package com.nononsenseapps.feeder.ui.compose.sync

import android.app.Application
import android.util.Log
import android.widget.Toast
import androidx.compose.runtime.Immutable
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.nononsenseapps.feeder.ApplicationCoroutineScope
import com.nononsenseapps.feeder.R
import com.nononsenseapps.feeder.archmodel.Repository
import com.nononsenseapps.feeder.background.runOnceRssSync
import com.nononsenseapps.feeder.base.DIAwareViewModel
import com.nononsenseapps.feeder.db.room.SyncDevice
import com.nononsenseapps.feeder.db.room.SyncRemote
import com.nononsenseapps.feeder.db.room.SyncRemoteBackend
import com.nononsenseapps.feeder.sync.freshrss.FreshRssClient
import com.nononsenseapps.feeder.sync.freshrss.FreshRssFailure
import com.nononsenseapps.feeder.sync.freshrss.normalizeFreshRssApiUrl
import com.nononsenseapps.feeder.util.DEEP_LINK_BASE_URI
import com.nononsenseapps.feeder.util.logDebug
import com.nononsenseapps.feeder.util.urlEncode
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.kodein.di.DI
import org.kodein.di.instance
import java.net.URL
import java.time.Instant

class SyncScreenViewModel(
    di: DI,
    private val state: SavedStateHandle,
) : DIAwareViewModel(di) {
    private val context: Application by instance()
    private val repository: Repository by instance()
    private val freshRssClient: FreshRssClient by instance()

    private val applicationCoroutineScope: ApplicationCoroutineScope by instance()

    private val syncCode: MutableStateFlow<String> =
        MutableStateFlow(
            state["syncCode"] ?: "",
        )

    private val secretKey: MutableStateFlow<String> =
        MutableStateFlow(
            state["secretKey"] ?: "",
        )

    private val screenToShow: MutableStateFlow<SyncScreenToShow> =
        MutableStateFlow(
            state["syncScreen"] ?: SyncScreenToShow.SETUP,
        )

    private val backendMode: MutableStateFlow<SyncRemoteBackend> =
        MutableStateFlow(
            state.get<String>("backend")
                ?.takeIf { it.isNotBlank() }
                ?.let { runCatching { SyncRemoteBackend.valueOf(it) }.getOrNull() }
                ?: SyncRemoteBackend.FEEDER,
        )

    private val freshRssServerAddress: MutableStateFlow<String> =
        MutableStateFlow(
            state["freshRssServerAddress"] ?: "",
        )

    private val freshRssUsername: MutableStateFlow<String> =
        MutableStateFlow(
            state["freshRssUsername"] ?: "",
        )

    private val freshRssApiPassword: MutableStateFlow<String> =
        MutableStateFlow(
            state["freshRssApiPassword"] ?: "",
        )

    private val freshRssConnectionState: MutableStateFlow<FreshRssConnectionState> =
        MutableStateFlow(FreshRssConnectionState.Idle)

    init {
        if (syncCode.value.isNotBlank() || secretKey.value.isNotBlank()) {
            if (!state.contains("syncScreen")) {
                setScreen(SyncScreenToShow.JOIN)
            }
        }
    }

    fun setSyncCode(value: String) {
        val possibleUrlCode = value.syncCodeQueryParam

        val code =
            if (possibleUrlCode.length == 64) {
                possibleUrlCode
            } else {
                value
            }

        state["syncCode"] = code
        syncCode.update { code }
    }

    fun setSecretKey(value: String) {
        val key = value.secretKeyQueryParam

        state["secretKey"] = key
        secretKey.update { key }
    }

    fun setScreen(value: SyncScreenToShow) {
        state["syncScreen"] = value
        screenToShow.update { value }
    }

    fun setFreshRssServerAddress(value: String) {
        state["freshRssServerAddress"] = value
        freshRssServerAddress.update { value }
        freshRssConnectionState.value = FreshRssConnectionState.Idle
    }

    fun setFreshRssUsername(value: String) {
        state["freshRssUsername"] = value
        freshRssUsername.update { value }
        freshRssConnectionState.value = FreshRssConnectionState.Idle
    }

    fun setFreshRssApiPassword(value: String) {
        state["freshRssApiPassword"] = value
        freshRssApiPassword.update { value }
        freshRssConnectionState.value = FreshRssConnectionState.Idle
    }

    fun testFreshRssConnection() {
        applicationCoroutineScope.launch {
            freshRssConnectionState.value = FreshRssConnectionState.Testing
            freshRssClient
                .testConnection(
                    serverAddress = freshRssServerAddress.value,
                    username = freshRssUsername.value,
                    apiPassword = freshRssApiPassword.value,
                ).onRight { normalizedUrl ->
                    setFreshRssServerAddress("$normalizedUrl")
                    freshRssConnectionState.value =
                        FreshRssConnectionState.Success(
                            context.getString(R.string.freshrss_connection_success),
                        )
                }.onLeft { failure ->
                    freshRssConnectionState.value =
                        FreshRssConnectionState.Error(
                            failure.toUserMessage(context),
                        )
                }
        }
    }

    fun saveFreshRssSettings() {
        applicationCoroutineScope.launch {
            normalizeFreshRssApiUrl(freshRssServerAddress.value)
                .onRight { normalizedUrl ->
                    val syncRemote = repository.getSyncRemote()
                    val needsStateReset =
                        syncRemote.needsFreshRssStateReset(
                            apiUrl = normalizedUrl,
                            username = freshRssUsername.value,
                            apiPassword = freshRssApiPassword.value,
                        )
                    repository.updateSyncRemote(
                        syncRemote.copy(
                            backend = SyncRemoteBackend.FRESHRSS,
                            url = normalizedUrl,
                            freshRssUsername = freshRssUsername.value,
                            freshRssApiPassword = freshRssApiPassword.value,
                            freshRssLastItemTimestamp =
                                if (needsStateReset) {
                                    Instant.EPOCH
                                } else {
                                    syncRemote.freshRssLastItemTimestamp
                                },
                        ),
                    )
                    if (needsStateReset) {
                        repository.clearFreshRssSyncState(syncRemote.id)
                    }
                    freshRssConnectionState.value =
                        FreshRssConnectionState.Success(
                            context.getString(R.string.freshrss_settings_saved),
                        )
                    runOnceRssSync(
                        di = di,
                        triggeredByUser = false,
                    )
                }.onLeft { failure ->
                    freshRssConnectionState.value =
                        FreshRssConnectionState.Error(
                            failure.toUserMessage(context),
                        )
                }
        }
    }

    fun updateDeviceList() {
        applicationCoroutineScope.launch {
            if (repository.getSyncRemote().hasSyncChain().not()) {
                return@launch
            }
            logDebug(tag = LOG_TAG, "Update Devices")
            repository
                .updateDeviceList()
                .onLeft {
                    Log.e(LOG_TAG, "updateDeviceList: ${it.code}: ${it.body}", it.throwable)
                }
        }
    }

    fun joinSyncChain(
        syncCode: String,
        secretKey: String,
    ) {
        logDebug(tag = LOG_TAG, "Joining sync chain")
        viewModelScope.launch {
            try {
                applicationCoroutineScope
                    .async {
                        repository.joinSyncChain(syncCode = syncCode, secretKey = secretKey)
                    }.await()
                    .onRight {
                        runOnceRssSync(
                            di = di,
                            triggeredByUser = false,
                        )
                        joinedWithSyncCode(syncCode = syncCode, secretKey = secretKey)
                    }.onLeft {
                        Log.e(LOG_TAG, "joinSyncChain: ${it.code}, ${it.body}", it.throwable)
                    }
            } catch (e: Exception) {
                Log.e(LOG_TAG, "Error when joining sync chain", e)
            }
        }
    }

    fun leaveSyncChain() {
        applicationCoroutineScope.launch {
            repository.leaveSyncChain()
            setSyncCode("")
            setSecretKey("")
            setScreen(SyncScreenToShow.SETUP)
        }
    }

    fun removeDevice(deviceId: Long) {
        applicationCoroutineScope.launch {
            try {
                repository.removeDevice(deviceId = deviceId)
            } catch (e: Exception) {
                Log.e(LOG_TAG, "Error when removing device", e)
            }
        }
    }

    private fun joinedWithSyncCode(
        syncCode: String,
        secretKey: String,
    ) {
        setSyncCode(syncCode)
        setSecretKey(secretKey)
        setScreen(SyncScreenToShow.ADD_DEVICE)
    }

    fun startNewSyncChain() {
        applicationCoroutineScope.launch {
            try {
                repository
                    .startNewSyncChain()
                    .onRight { (syncCode, secretKey) ->
                        joinedWithSyncCode(syncCode = syncCode, secretKey = secretKey)
                    }.onLeft {
                        Log.e(LOG_TAG, "startNewChain: ${it.body}", it.throwable)
                    }
            } catch (e: Exception) {
                Log.e(LOG_TAG, "Error when starting new sync chain", e)
            }
        }
    }

    fun onMissingBarCodeScanner() {
        Toast.makeText(context, R.string.no_barcode_scanner_installed, Toast.LENGTH_SHORT).show()
    }

    private val _viewState = MutableStateFlow(SyncScreenViewState())
    val viewState: StateFlow<SyncScreenViewState>
        get() = _viewState.asStateFlow()

    init {
        viewModelScope.launch {
            repository.getSyncRemote().let { syncRemote ->
                if (!state.contains("syncCode") &&
                    syncRemote.backend == SyncRemoteBackend.FEEDER
                ) {
                    setSyncCode(syncRemote.syncChainId)
                }
                if (!state.contains("backend")) {
                    backendMode.value = syncRemote.backend
                }
                if (!state.contains("freshRssServerAddress") &&
                    syncRemote.backend == SyncRemoteBackend.FRESHRSS
                ) {
                    setFreshRssServerAddress("${syncRemote.url}")
                    setFreshRssUsername(syncRemote.freshRssUsername)
                    setFreshRssApiPassword(syncRemote.freshRssApiPassword)
                }
            }

            combine(
                syncCode,
                repository.getSyncRemoteFlow(),
                screenToShow,
                repository.getDevices(),
                secretKey,
                backendMode,
                freshRssServerAddress,
                freshRssUsername,
                freshRssApiPassword,
                freshRssConnectionState,
            ) { params ->
                val syncCode = params[0] as String
                val syncRemote = params[1] as SyncRemote?
                val screen = params[2] as SyncScreenToShow
                val secretKey = params[4] as String
                val backend = params[5] as SyncRemoteBackend
                val freshRssServerAddress = params[6] as String
                val freshRssUsername = params[7] as String
                val freshRssApiPassword = params[8] as String
                val freshRssConnectionState = params[9] as FreshRssConnectionState

                @Suppress("UNCHECKED_CAST")
                val deviceList = params[3] as List<SyncDevice>

                val actualScreen = resolveFeederSyncScreen(syncRemote = syncRemote, requestedScreen = screen)

                Log.v(
                    LOG_TAG,
                    "Showing $actualScreen, remoteCode: ${syncRemote?.syncChainId?.take(10)}",
                )

                val remoteKeyEncoded = (syncRemote?.secretKey ?: "").urlEncode()

                SyncScreenViewState(
                    backend = backend,
                    syncCode = syncCode,
                    addNewDeviceUrl = URL("$DEEP_LINK_BASE_URI/sync/join?sync_code=${syncRemote?.syncChainId ?: ""}&key=$remoteKeyEncoded"),
                    singleScreenToShow = actualScreen,
                    deviceId = syncRemote?.deviceId ?: 0,
                    deviceList = deviceList,
                    secretKey = secretKey,
                    freshRssServerAddress = freshRssServerAddress,
                    freshRssUsername = freshRssUsername,
                    freshRssApiPassword = freshRssApiPassword,
                    freshRssConnectionMessage = freshRssConnectionState.message,
                    isFreshRssConnectionError = freshRssConnectionState is FreshRssConnectionState.Error,
                    isFreshRssBusy = freshRssConnectionState is FreshRssConnectionState.Testing,
                )
            }.collect {
                _viewState.value = it
            }
        }
    }

    companion object {
        private const val LOG_TAG = "FEEDER_SYNCVMODEL"
    }
}

@Immutable
data class SyncScreenViewState(
    val backend: SyncRemoteBackend = SyncRemoteBackend.FEEDER,
    val syncCode: String = "",
    val secretKey: String = "",
    val addNewDeviceUrl: URL = URL("https://example.com"),
    val singleScreenToShow: SyncScreenToShow = SyncScreenToShow.SETUP,
    val deviceId: Long = 0,
    val deviceList: List<SyncDevice> = emptyList(),
    val freshRssServerAddress: String = "",
    val freshRssUsername: String = "",
    val freshRssApiPassword: String = "",
    val freshRssConnectionMessage: String = "",
    val isFreshRssConnectionError: Boolean = false,
    val isFreshRssBusy: Boolean = false,
) {
    val leftScreenToShow: LeftScreenToShow
        get() =
            when (singleScreenToShow) {
                SyncScreenToShow.SETUP, SyncScreenToShow.JOIN -> LeftScreenToShow.SETUP
                SyncScreenToShow.DEVICELIST, SyncScreenToShow.ADD_DEVICE -> LeftScreenToShow.DEVICELIST
            }

    val rightScreenToShow: RightScreenToShow
        get() =
            when (singleScreenToShow) {
                SyncScreenToShow.SETUP, SyncScreenToShow.JOIN -> RightScreenToShow.JOIN
                SyncScreenToShow.DEVICELIST, SyncScreenToShow.ADD_DEVICE -> RightScreenToShow.ADD_DEVICE
            }
}

enum class SyncScreenToShow {
    SETUP,
    DEVICELIST,
    ADD_DEVICE,
    JOIN,
}

enum class LeftScreenToShow {
    SETUP,
    DEVICELIST,
}

enum class RightScreenToShow {
    ADD_DEVICE,
    JOIN,
}

private sealed class FreshRssConnectionState(
    open val message: String = "",
) {
    data object Idle : FreshRssConnectionState()

    data object Testing : FreshRssConnectionState()

    data class Success(
        override val message: String,
    ) : FreshRssConnectionState(message = message)

    data class Error(
        override val message: String,
    ) : FreshRssConnectionState(message = message)
}

internal fun resolveFeederSyncScreen(
    syncRemote: SyncRemote?,
    requestedScreen: SyncScreenToShow,
): SyncScreenToShow =
    if (syncRemote?.hasSyncChain() == true) {
        when (requestedScreen) {
            SyncScreenToShow.SETUP,
            SyncScreenToShow.JOIN,
            -> SyncScreenToShow.DEVICELIST

            SyncScreenToShow.DEVICELIST,
            SyncScreenToShow.ADD_DEVICE,
            -> requestedScreen
        }
    } else {
        when (requestedScreen) {
            SyncScreenToShow.SETUP,
            SyncScreenToShow.JOIN,
            -> requestedScreen

            SyncScreenToShow.DEVICELIST,
            SyncScreenToShow.ADD_DEVICE,
            -> SyncScreenToShow.SETUP
        }
    }

private fun FreshRssFailure.toUserMessage(application: Application): String =
    when (this) {
        is FreshRssFailure.ApiEndpointNotFound -> application.getString(R.string.freshrss_error_api_endpoint_not_found)
        is FreshRssFailure.ApiNotEnabled -> application.getString(R.string.freshrss_error_api_not_enabled)
        is FreshRssFailure.InvalidApiPassword -> application.getString(R.string.freshrss_error_invalid_api_password)
        is FreshRssFailure.InvalidCredentials -> application.getString(R.string.freshrss_error_invalid_credentials)
        is FreshRssFailure.InvalidUsername -> application.getString(R.string.freshrss_error_invalid_username)
        is FreshRssFailure.InvalidServerAddress -> message
        is FreshRssFailure.Network -> application.getString(R.string.freshrss_error_network)
        is FreshRssFailure.Protocol -> message
        is FreshRssFailure.Server -> application.getString(R.string.freshrss_error_server)
        is FreshRssFailure.Tls -> application.getString(R.string.freshrss_error_tls)
    }
