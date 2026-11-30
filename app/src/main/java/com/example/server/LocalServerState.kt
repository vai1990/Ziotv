package com.example.server

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class ServerUiState(
    val isRunning: Boolean = false,
    val isStarting: Boolean = false,
    val ipAddress: String = "127.0.0.1",
    val port: Int = DEFAULT_PORT,
    val totalChannels: Int = 0,
    val vlcReadyChannels: Int = 0,
    val requestsServed: Long = 0L,
    val lastServedChannel: String = "",
    val errorMessage: String? = null,
) {
    val baseUrl: String
        get() = "http://$ipAddress:$port"

    val vlcPlaylistUrl: String
        get() = "$baseUrl/vlc.m3u"

    val fullPlaylistUrl: String
        get() = "$baseUrl/playlist.m3u"

    val dashboardUrl: String
        get() = "$baseUrl/"

    companion object {
        const val DEFAULT_PORT = 8080
    }
}

object LocalServerState {
    private val _state = MutableStateFlow(ServerUiState())
    val state: StateFlow<ServerUiState> = _state.asStateFlow()

    fun update(transform: (ServerUiState) -> ServerUiState) {
        _state.update(transform)
    }

    fun recordRequest(channelName: String? = null) {
        _state.update { current ->
            current.copy(
                requestsServed = current.requestsServed + 1L,
                lastServedChannel = channelName?.takeIf { it.isNotBlank() } ?: current.lastServedChannel,
            )
        }
    }
}
