package com.music.spotui.ui.viewmodel

import com.music.spotui.di.Graph
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.music.spotui.data.api.LibraryEdits
import com.music.spotui.data.api.Response
import com.music.spotui.data.entity.AccountModel
import com.music.spotui.data.entity.LibraryEntry
import com.music.spotui.data.preferences.cacheFollowedArtists
import com.music.spotui.data.preferences.cacheLibraryEntries
import com.music.spotui.data.preferences.getCachedFollowedArtists
import com.music.spotui.data.preferences.getCachedLibraryEntries
import com.music.spotui.ui.repository.AppRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class LibraryViewModel constructor(
    private val repository: AppRepository = Graph.repository,
    private val context: android.content.Context = Graph.app,
    private val api: com.music.spotui.data.api.Api = Graph.api,
) : ViewModel() {

    private val _entries: MutableStateFlow<Response<List<LibraryEntry>>> = MutableStateFlow(Response.Loading())
    val entries: StateFlow<Response<List<LibraryEntry>>> = _entries

    private val _account: MutableStateFlow<Response<AccountModel>> = MutableStateFlow(Response.Loading())
    val account: StateFlow<Response<AccountModel>> = _account

    private val _followedArtists: MutableStateFlow<List<com.music.spotui.data.entity.ArtistsModel>> =
        MutableStateFlow(emptyList())
    val followedArtists: StateFlow<List<com.music.spotui.data.entity.ArtistsModel>> = _followedArtists

    private val _followedShows: MutableStateFlow<Response<List<LibraryEntry>>> = MutableStateFlow(Response.Loading())
    /**
     * The shows the user follows, read when the Podcasts chip is chosen (see [loadFollowedShows]):
     * an error only while none was ever read, so the chip says so instead of "none followed".
     */
    val followedShows: StateFlow<Response<List<LibraryEntry>>> = _followedShows

    /** The list as Spotify gave it; [entries] is this with the changes not yet in Spotify's list on top. */
    private val libraryWorker = Dispatchers.IO.limitedParallelism(1)
    private var server: List<LibraryEntry>? = null
    private var readDiskCache = false
    private var loadJob: Job? = null
    private var artistsJob: Job? = null
    private var accountJob: Job? = null

    private suspend fun show() {
        val list = server ?: return
        val results = withContext(libraryWorker) { LibraryEdits.applyTo(null, list) }
        if (server === list) _entries.value = Response.Success(results)
    }

    init {
        // A delete, rename or new playlist is shown at once, and taken back if Spotify refuses.
        viewModelScope.launch { LibraryEdits.version.drop(1).collectLatest { show() } }
        viewModelScope.launch { LibraryEdits.reloads.collect { load() } }
        viewModelScope.launch {
            LibraryEdits.resets.collect {
                readDiskCache = true
                server = null
                _entries.value = Response.Loading()
                load()
            }
        }
        viewModelScope.launch {
            com.music.spotui.data.preferences.AccountProviderPref.changes.collect {
                readDiskCache = true
                server = null
                _followedArtists.value = emptyList()
                accountJob?.cancel()
                _account.value = Response.Loading()
                _entries.value = Response.Loading()
                loadFollowedArtists(load())
            }
        }

        loadFollowedArtists(load())
    }

    private val _refreshing = MutableStateFlow(false)
    /** A pull-to-refresh is reading the library again. */
    val refreshing: StateFlow<Boolean> = _refreshing

    fun refresh() {
        if (_refreshing.value) return
        _refreshing.value = true
        viewModelScope.launch {
            // Both flows end when Spotify has answered (or failed): that is when the spinner goes.
            listOfNotNull(loadFollowedArtists(load()), if (showsAsked) loadFollowedShows() else null).joinAll()
            _refreshing.value = false
        }
    }

    fun load(): Job {
        loadJob?.cancel()
        return viewModelScope.launch {
            if (!readDiskCache) {
                val (cached, artists) = withContext(libraryWorker) {
                    getCachedLibraryEntries(context) to getCachedFollowedArtists(context)
                }
                if (cached.isNotEmpty()) { server = cached; show() }
                if (artists.isNotEmpty()) _followedArtists.value = artists
                readDiskCache = true
            }
            repository.provideLibrary().collect { response ->
                // Keep the saved library available offline so downloads stay reachable.
                if (response !is Response.Success && _entries.value is Response.Success) return@collect
                when (response) {
                    is Response.Error -> _entries.value = Response.Success(emptyList())
                    is Response.Success -> {
                        val previous = server
                        server = response.data
                        show()
                        if (previous !== response.data) withContext(libraryWorker) {
                            if (previous != response.data) cacheLibraryEntries(context, response.data)
                        }
                    }
                    is Response.Loading -> _entries.value = response
                }
            }
        }.also { loadJob = it }
    }

    private fun loadFollowedArtists(after: Job): Job {
        artistsJob?.cancel()
        return viewModelScope.launch {
            after.join()
            val artists = withContext(libraryWorker) { repository.provideFollowedArtists() }
            _followedArtists.value = artists
            if (artists.isNotEmpty()) withContext(libraryWorker) { cacheFollowedArtists(context, artists) }
        }.also { artistsJob = it }
    }

    /** The Podcasts chip was chosen once: a pull-to-refresh reads the shows again too. */
    @Volatile private var showsAsked = false

    /** Reads the followed shows again; a list already read stays when Spotify does not answer. */
    fun loadFollowedShows() = viewModelScope.launch(Dispatchers.IO) {
        showsAsked = true
        if (_followedShows.value !is Response.Success) _followedShows.value = Response.Loading()
        api.followedShows().fold(
            onSuccess = { _followedShows.value = Response.Success(it) },
            onFailure = { if (_followedShows.value !is Response.Success) _followedShows.value = Response.Error(it.message ?: "error") },
        )
    }

    fun loadAccount() {
        if (accountJob?.isActive == true) return
        accountJob = viewModelScope.launch(Dispatchers.IO) {
            repository.provideAccount().collect { _account.value = it }
        }
    }
}
