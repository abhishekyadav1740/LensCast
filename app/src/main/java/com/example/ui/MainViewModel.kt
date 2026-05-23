package com.example.ui

import android.app.Application
import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.net.nsd.NsdServiceInfo
import android.provider.MediaStore
import android.util.Log
import android.widget.Toast
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.network.ControlClient
import com.example.network.ControlServer
import com.example.network.NetworkUtils
import com.example.network.NsdHelper
import com.example.network.SimpleHttpServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class DeviceMode {
    PHONE, TV
}

data class TvDevice(
    val name: String,
    val ip: String,
    val port: Int
)

data class LocalPhoto(
    val uri: Uri,
    val displayName: String,
    val isLocal: Boolean, // True if fetched from MediaStore, False if curated Sample photo
    val remoteUrl: String? = null, // For Sample images, we have direct CDN url
    val albumName: String = "Uncategorized"
)

data class PhotoAlbum(
    val name: String,
    val coverUri: Uri,
    val photos: List<LocalPhoto>
)

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val context = application.applicationContext

    // App core states
    private val _deviceMode = MutableStateFlow(DeviceMode.PHONE)
    val deviceMode: StateFlow<DeviceMode> = _deviceMode.asStateFlow()

    private val _localIp = MutableStateFlow("127.0.0.1")
    val localIp: StateFlow<String> = _localIp.asStateFlow()

    // ----------------- MOBILE MODE STATES -----------------
    private val _discoveredTvs = MutableStateFlow<List<TvDevice>>(emptyList())
    val discoveredTvs: StateFlow<List<TvDevice>> = _discoveredTvs.asStateFlow()

    private val _connectedTv = MutableStateFlow<TvDevice?>(null)
    val connectedTv: StateFlow<TvDevice?> = _connectedTv.asStateFlow()

    private val _photos = MutableStateFlow<List<LocalPhoto>>(emptyList())
    val photos: StateFlow<List<LocalPhoto>> = _photos.asStateFlow()

    private val _selectedPhotoIndex = MutableStateFlow<Int?>(null)
    val selectedPhotoIndex: StateFlow<Int?> = _selectedPhotoIndex.asStateFlow()

    private val _albums = MutableStateFlow<List<PhotoAlbum>>(emptyList())
    val albums: StateFlow<List<PhotoAlbum>> = _albums.asStateFlow()

    private val _selectedAlbum = MutableStateFlow<PhotoAlbum?>(null)
    val selectedAlbum: StateFlow<PhotoAlbum?> = _selectedAlbum.asStateFlow()

    private val _slideshowSpeed = MutableStateFlow(3500L)
    val slideshowSpeed: StateFlow<Long> = _slideshowSpeed.asStateFlow()

    private val _isDiscovering = MutableStateFlow(false)
    val isDiscovering: StateFlow<Boolean> = _isDiscovering.asStateFlow()

    private val _isPlayingSlideshow = MutableStateFlow(false)
    val isPlayingSlideshow: StateFlow<Boolean> = _isPlayingSlideshow.asStateFlow()

    // ----------------- TV MODE STATES -----------------
    private val _tvName = MutableStateFlow("LensCast TV")
    val tvName: StateFlow<String> = _tvName.asStateFlow()

    private val _isTvServerRunning = MutableStateFlow(false)
    val isTvServerRunning: StateFlow<Boolean> = _isTvServerRunning.asStateFlow()

    private val _tvClientIp = MutableStateFlow<String?>(null)
    val tvClientIp: StateFlow<String?> = _tvClientIp.asStateFlow()

    private val _castedImageUrl = MutableStateFlow<String?>(null)
    val castedImageUrl: StateFlow<String?> = _castedImageUrl.asStateFlow()

    private val _tvScale = MutableStateFlow(1f)
    val tvScale: StateFlow<Float> = _tvScale.asStateFlow()

    // Helpers
    private val nsdHelper = NsdHelper(context)
    private var controlClient = ControlClient()
    private var controlServer: ControlServer? = null
    private var httpServer: SimpleHttpServer? = null

    // Background Jobs
    private var serverJob: Job? = null
    private var httpServerJob: Job? = null
    private var slideshowJob: Job? = null

    // Fallback Curated High-Res Unsplash Images
    private val samplePhotos = listOf(
        LocalPhoto(Uri.parse("https://images.unsplash.com/photo-1507525428034-b723cf961d3e?w=1080&auto=format&fit=crop"), "Serene Sunset Beach", false, "https://images.unsplash.com/photo-1507525428034-b723cf961d3e?w=1080&auto=format&fit=crop", "Ocean Escapes"),
        LocalPhoto(Uri.parse("https://images.unsplash.com/photo-1470071459604-3b5ec3a7fe05?w=1080&auto=format&fit=crop"), "Mystic Foggy Forest", false, "https://images.unsplash.com/photo-1470071459604-3b5ec3a7fe05?w=1080&auto=format&fit=crop", "Deep Woods"),
        LocalPhoto(Uri.parse("https://images.unsplash.com/photo-1447752875215-b2761acb3c5d?w=1080&auto=format&fit=crop"), "Serene Forest bridge", false, "https://images.unsplash.com/photo-1447752875215-b2761acb3c5d?w=1080&auto=format&fit=crop", "Deep Woods"),
        LocalPhoto(Uri.parse("https://images.unsplash.com/photo-1472214222541-d510753a49fa?w=1080&auto=format&fit=crop"), "Golden Valley Flowers", false, "https://images.unsplash.com/photo-1472214222541-d510753a49fa?w=1080&auto=format&fit=crop", "Mountain Vistas"),
        LocalPhoto(Uri.parse("https://images.unsplash.com/photo-1501854140801-50d01698950b?w=1080&auto=format&fit=crop"), "Emerald Highlands", false, "https://images.unsplash.com/photo-1501854140801-50d01698950b?w=1080&auto=format&fit=crop", "Mountain Vistas"),
        LocalPhoto(Uri.parse("https://images.unsplash.com/photo-1469474968028-56623f02e42e?w=1080&auto=format&fit=crop"), "Rocky Ridge Canyon", false, "https://images.unsplash.com/photo-1469474968028-56623f02e42e?w=1080&auto=format&fit=crop", "Desert & Canyons"),
        LocalPhoto(Uri.parse("https://images.unsplash.com/photo-1441974231531-c6227db76b6e?w=1080&auto=format&fit=crop"), "Sunlit Redwood Path", false, "https://images.unsplash.com/photo-1441974231531-c6227db76b6e?w=1080&auto=format&fit=crop", "Deep Woods"),
        LocalPhoto(Uri.parse("https://images.unsplash.com/photo-1513836279014-a89f7a76ae86?w=1080&auto=format&fit=crop"), "Aura of Mountains", false, "https://images.unsplash.com/photo-1513836279014-a89f7a76ae86?w=1080&auto=format&fit=crop", "Mountain Vistas"),
        LocalPhoto(Uri.parse("https://images.unsplash.com/photo-1475924156734-496f6cac6ec1?w=1080&auto=format&fit=crop"), "Flaring Lake Horizon", false, "https://images.unsplash.com/photo-1475924156734-496f6cac6ec1?w=1080&auto=format&fit=crop", "Ocean Escapes"),
        LocalPhoto(Uri.parse("https://images.unsplash.com/photo-1506744038136-46273834b3fb?w=1080&auto=format&fit=crop"), "Yosemite Mirror Reflection", false, "https://images.unsplash.com/photo-1506744038136-46273834b3fb?w=1080&auto=format&fit=crop", "Mountain Vistas"),
        LocalPhoto(Uri.parse("https://images.unsplash.com/photo-1511497584788-876760111969?w=1080&auto=format&fit=crop"), "Deep Pine Canopy", false, "https://images.unsplash.com/photo-1511497584788-876760111969?w=1080&auto=format&fit=crop", "Deep Woods"),
        LocalPhoto(Uri.parse("https://images.unsplash.com/photo-1433832597046-4f10e10ac764?w=1080&auto=format&fit=crop"), "Golden Desert Dunes", false, "https://images.unsplash.com/photo-1433832597046-4f10e10ac764?w=1080&auto=format&fit=crop", "Desert & Canyons")
    )

    private fun generateSampleAlbums(): List<PhotoAlbum> {
        val grouped = samplePhotos.groupBy { it.albumName }
        val list = mutableListOf<PhotoAlbum>()
        if (samplePhotos.isNotEmpty()) {
            list.add(
                PhotoAlbum(
                    name = "All Samples",
                    coverUri = samplePhotos.first().uri,
                    photos = samplePhotos
                )
            )
        }
        grouped.forEach { (albumName, albumPhotos) ->
            if (albumPhotos.isNotEmpty()) {
                list.add(
                    PhotoAlbum(
                        name = albumName,
                        coverUri = albumPhotos.first().uri,
                        photos = albumPhotos
                    )
                )
            }
        }
        return list
    }

    init {
        viewModelScope.launch {
            _localIp.value = NetworkUtils.getLocalIpAddress()
        }
        
        val defaultAlbums = generateSampleAlbums()
        _albums.value = defaultAlbums
        _selectedAlbum.value = defaultAlbums.firstOrNull()
        _photos.value = defaultAlbums.firstOrNull()?.photos ?: samplePhotos

        // Auto-detect if device is TV
        val uiModeManager = context.getSystemService(Context.UI_MODE_SERVICE) as? android.app.UiModeManager
        val isTv = uiModeManager?.currentModeType == android.content.res.Configuration.UI_MODE_TYPE_TELEVISION
        val defaultMode = if (isTv) DeviceMode.TV else DeviceMode.PHONE
        setDeviceMode(defaultMode)
    }

    fun setDeviceMode(mode: DeviceMode) {
        viewModelScope.launch {
            _deviceMode.value = mode
            if (mode == DeviceMode.PHONE) {
                // Phone mode: Stop Receiver services, start sender services
                stopTvServer()
                startPhoneServices()
            } else {
                // TV mode: Stop Sender discovery, start TV receiver services
                stopPhoneServices()
                startTvServer()
            }
        }
    }

    // -----------------------------------------------------
    // MOBILE SENDER METHODS
    // -----------------------------------------------------

    private suspend fun startPhoneServices() {
        _localIp.value = NetworkUtils.getLocalIpAddress()
        
        // Discover nearby TV devices
        startDiscovery()

        // Start HTTP host server to host local photos
        startHttpServer()

        // Fetch local photos if permission allows
        loadLocalPhotosIfPermitted()
    }

    private fun stopPhoneServices() {
        stopDiscovery()
        stopHttpServer()
        stopSlideshow()
        controlClient.disconnect()
        _connectedTv.value = null
    }

    private fun startDiscovery() {
        if (_isDiscovering.value) return
        _isDiscovering.value = true
        _discoveredTvs.value = emptyList()

        nsdHelper.discoverServices(object : NsdHelper.DiscoveryCallback {
            override fun onTvFound(name: String, ip: String, port: Int) {
                viewModelScope.launch {
                    val currentList = _discoveredTvs.value.toMutableList()
                    if (currentList.none { it.ip == ip }) {
                        val device = TvDevice(name, ip, port)
                        currentList.add(device)
                        _discoveredTvs.value = currentList
                        Log.d("MainViewModel", "Discovered TV: $name at $ip:$port")

                        // AUTOMATIC SEAMLESS UX: Instantly auto-connect if not currently connected
                        if (_connectedTv.value == null) {
                            connectToTv(device)
                        }
                    }
                }
            }

            override fun onTvLost(name: String) {
                viewModelScope.launch {
                    val currentList = _discoveredTvs.value.toMutableList()
                    currentList.removeAll { it.name == name }
                    _discoveredTvs.value = currentList

                    if (_connectedTv.value?.name == name) {
                        _connectedTv.value = null
                        controlClient.disconnect()
                        stopSlideshow()
                        withContext(Dispatchers.Main) {
                            Toast.makeText(context, "TV Connection lost: $name", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
        })
    }

    private fun stopDiscovery() {
        _isDiscovering.value = false
        nsdHelper.stopDiscovery()
    }

    fun startHttpServer() {
        httpServerJob?.cancel()
        httpServer = SimpleHttpServer(
            contentResolver = context.contentResolver,
            getUriForIndex = { index ->
                _photos.value.getOrNull(index)?.uri
            },
            port = 9000
        )
        httpServerJob = viewModelScope.launch(Dispatchers.IO) {
            httpServer?.start()
        }
        _isTvServerRunning.value = true
    }

    private fun stopHttpServer() {
        httpServer?.stop()
        httpServerJob?.cancel()
        httpServerJob = null
        httpServer = null
    }

    fun connectToTv(device: TvDevice) {
        viewModelScope.launch {
            try {
                val success = controlClient.connect(device.ip, device.port)
                if (success) {
                    _connectedTv.value = device
                    withContext(Dispatchers.Main) {
                        Toast.makeText(context, "Connected to ${device.name}!", Toast.LENGTH_SHORT).show()
                    }
                    // Auto-cast the current selected image (if any) or first photo upon connect
                    val indexToCast = _selectedPhotoIndex.value ?: 0
                    selectAndCastPhoto(indexToCast)
                } else {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(context, "Failed to connect to ${device.name}", Toast.LENGTH_SHORT).show()
                    }
                }
            } catch (e: Exception) {
                Log.e("MainViewModel", "Error connecting: ${e.message}")
            }
        }
    }

    fun connectManually(ip: String, portStr: String) {
        val port = portStr.toIntOrNull() ?: 8888
        if (ip.isEmpty() || !ip.contains(".")) {
            viewModelScope.launch {
                withContext(Dispatchers.Main) {
                    Toast.makeText(context, "Please enter a valid IP address", Toast.LENGTH_SHORT).show()
                }
            }
            return
        }

        val manualDevice = TvDevice("Manual TV ($ip)", ip, port)
        connectToTv(manualDevice)
    }

    fun disconnectFromTv() {
        viewModelScope.launch {
            controlClient.sendCommand("DISCONNECT")
            controlClient.disconnect()
            _connectedTv.value = null
            stopSlideshow()
            withContext(Dispatchers.Main) {
                Toast.makeText(context, "Disconnected from TV", Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun selectAndCastPhoto(index: Int) {
        if (index < 0 || index >= _photos.value.size) return
        _selectedPhotoIndex.value = index
        val photo = _photos.value[index]

        viewModelScope.launch {
            val castUrl = if (photo.isLocal) {
                // Host locally
                val localIpAddress = NetworkUtils.getLocalIpAddress()
                "http://$localIpAddress:9000/image/$index"
            } else {
                // Sample image
                photo.remoteUrl ?: ""
            }

            if (castUrl.isNotEmpty()) {
                if (controlClient.isConnected()) {
                    controlClient.sendCommand("CAST", castUrl)
                } else {
                    Log.w("MainViewModel", "Control client disconnected, cannot cast")
                }
            }
        }
    }

    // Toggle beautiful local slideshow cycle
    fun toggleSlideshow() {
        if (_isPlayingSlideshow.value) {
            stopSlideshow()
        } else {
            startSlideshow()
        }
    }

    private fun startSlideshow() {
        if (_photos.value.isEmpty()) return
        _isPlayingSlideshow.value = true
        slideshowJob = viewModelScope.launch {
            if (_deviceMode.value == DeviceMode.PHONE) {
                if (controlClient.isConnected()) {
                    controlClient.sendCommand("SLIDESHOW", "ON")
                }
                var currentIndex = _selectedPhotoIndex.value ?: 0
                while (_isPlayingSlideshow.value) {
                    selectAndCastPhoto(currentIndex)
                    delay(_slideshowSpeed.value) // Reads dynamically!
                    currentIndex = (currentIndex + 1) % _photos.value.size
                }
            } else {
                var currentIndex = _selectedPhotoIndex.value ?: 0
                while (_isPlayingSlideshow.value) {
                    selectAndCastPhotoTv(currentIndex)
                    delay(_slideshowSpeed.value) // Reads dynamically!
                    currentIndex = (currentIndex + 1) % _photos.value.size
                }
            }
        }
    }

    private fun stopSlideshow() {
        _isPlayingSlideshow.value = false
        slideshowJob?.cancel()
        slideshowJob = null
        viewModelScope.launch {
            if (controlClient.isConnected()) {
                controlClient.sendCommand("SLIDESHOW", "OFF")
            }
        }
    }

    fun selectAlbum(album: PhotoAlbum) {
        _selectedAlbum.value = album
        _photos.value = album.photos
        _selectedPhotoIndex.value = 0
        if (album.photos.isNotEmpty()) {
            selectAndCastPhoto(0)
        }
    }

    fun setSlideshowSpeed(speedMs: Long) {
        _slideshowSpeed.value = speedMs
    }

    fun zoomInOnTv() {
        viewModelScope.launch {
            if (controlClient.isConnected()) {
                controlClient.sendCommand("ZOOM_IN")
            }
        }
    }

    fun zoomOutOnTv() {
        viewModelScope.launch {
            if (controlClient.isConnected()) {
                controlClient.sendCommand("ZOOM_OUT")
            }
        }
    }

    fun resetZoomOnTv() {
        viewModelScope.launch {
            if (controlClient.isConnected()) {
                controlClient.sendCommand("ZOOM_RESET")
            }
        }
    }

    fun sendZoomScaleToTv(scale: Float) {
        viewModelScope.launch {
            if (controlClient.isConnected()) {
                controlClient.sendCommand("ZOOM", scale.toString())
            }
        }
    }

    fun loadLocalPhotosIfPermitted() {
        viewModelScope.launch(Dispatchers.IO) {
            val fetchedPhotos = mutableListOf<LocalPhoto>()
            val projection = arrayOf(
                MediaStore.Images.Media._ID,
                MediaStore.Images.Media.DISPLAY_NAME,
                MediaStore.Images.Media.BUCKET_DISPLAY_NAME
            )
            val sortOrder = "${MediaStore.Images.Media.DATE_ADDED} DESC"

            try {
                context.contentResolver.query(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    projection,
                    null,
                    null,
                    sortOrder
                )?.use { cursor ->
                    val idColumn = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
                    val nameColumn = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
                    val bucketColumn = cursor.getColumnIndex(MediaStore.Images.Media.BUCKET_DISPLAY_NAME)

                    // Fetch up to 100 images
                    var count = 0
                    while (cursor.moveToNext() && count < 100) {
                        val id = cursor.getLong(idColumn)
                        val name = cursor.getString(nameColumn) ?: "Photo $count"
                        val bucketName = if (bucketColumn != -1) cursor.getString(bucketColumn) ?: "Camera" else "Camera"
                        val contentUri = ContentUris.withAppendedId(
                            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                            id
                        )
                        fetchedPhotos.add(
                            LocalPhoto(
                                uri = contentUri,
                                displayName = name,
                                isLocal = true,
                                albumName = bucketName
                            )
                        )
                        count++
                    }
                }
            } catch (e: Exception) {
                Log.e("MainViewModel", "Error fetching MediaStore: ${e.message}")
            }

            // Fallback to beautiful samples if device has 0 local images
            withContext(Dispatchers.Main) {
                if (fetchedPhotos.isNotEmpty()) {
                    val grouped = fetchedPhotos.groupBy { it.albumName }
                    val localAlbums = mutableListOf<PhotoAlbum>()
                    localAlbums.add(
                        PhotoAlbum(
                            name = "All Photos",
                            coverUri = fetchedPhotos.first().uri,
                            photos = fetchedPhotos
                        )
                    )
                    grouped.forEach { (albumName, albumPhotos) ->
                        localAlbums.add(
                            PhotoAlbum(
                                name = albumName,
                                coverUri = albumPhotos.first().uri,
                                photos = albumPhotos
                            )
                        )
                    }
                    _albums.value = localAlbums
                    _selectedAlbum.value = localAlbums.firstOrNull()
                    _photos.value = localAlbums.firstOrNull()?.photos ?: fetchedPhotos
                } else {
                    val defaultAlbums = generateSampleAlbums()
                    _albums.value = defaultAlbums
                    _selectedAlbum.value = defaultAlbums.firstOrNull()
                    _photos.value = defaultAlbums.firstOrNull()?.photos ?: samplePhotos
                }
                // Pre-select first image
                if (_selectedPhotoIndex.value == null && _photos.value.isNotEmpty()) {
                    _selectedPhotoIndex.value = 0
                }
            }
        }
    }

    // -----------------------------------------------------
    // TV RECEIVER METHODS
    // -----------------------------------------------------

    private suspend fun startTvServer() {
        val currentLocalIp = NetworkUtils.getLocalIpAddress()
        _localIp.value = currentLocalIp
        
        // Start TCP control socket receiver
        controlServer = ControlServer(
            port = 8888,
            onCommandReceived = { cmd, arg ->
                viewModelScope.launch {
                    when (cmd) {
                        "CAST" -> {
                            _castedImageUrl.value = arg
                            _tvScale.value = 1.0f // Reset zoom factor on new image cast
                            Log.d("MainViewModel", "TV casting URL: $arg")
                        }
                        "ZOOM" -> {
                            val scale = arg.toFloatOrNull() ?: 1.0f
                            _tvScale.value = scale
                            Log.d("MainViewModel", "TV zoom changed to $scale")
                        }
                        "ZOOM_IN" -> {
                            _tvScale.value = (_tvScale.value + 0.25f).coerceAtMost(3.0f)
                            Log.d("MainViewModel", "TV Zoom In: ${_tvScale.value}")
                        }
                        "ZOOM_OUT" -> {
                            _tvScale.value = (_tvScale.value - 0.25f).coerceAtLeast(0.5f)
                            Log.d("MainViewModel", "TV Zoom Out: ${_tvScale.value}")
                        }
                        "ZOOM_RESET" -> {
                            _tvScale.value = 1.0f
                            Log.d("MainViewModel", "TV Zoom Reset")
                        }
                        "SLIDESHOW" -> {
                            // Slideshow command
                            Log.d("MainViewModel", "TV slideshow action received: $arg")
                        }
                        "DISCONNECT", "CLOSE" -> {
                            _castedImageUrl.value = null
                            Log.d("MainViewModel", "TV Client requested disconnect")
                        }
                    }
                }
            },
            onConnectionChanged = { connected, ip ->
                viewModelScope.launch {
                    _tvClientIp.value = if (connected) ip else null
                    if (!connected) {
                        _castedImageUrl.value = null // Close image screen when disconnected
                    }
                }
            }
        )

        serverJob = viewModelScope.launch(Dispatchers.IO) {
            controlServer?.start()
        }

        // Register TV service via NSD so nearby phone clients automatically find it
        val tvLabel = "LensCast TV ($currentLocalIp)"
        _tvName.value = tvLabel
        nsdHelper.registerService(8888, tvLabel) { info ->
            viewModelScope.launch {
                _tvName.value = info.serviceName
            }
        }
    }

    private fun stopTvServer() {
        nsdHelper.stopRegistration()
        controlServer?.stop()
        serverJob?.cancel()
        serverJob = null
        controlServer = null
        _castedImageUrl.value = null
        _tvClientIp.value = null
    }

    fun selectAndCastPhotoTv(index: Int) {
        if (index < 0 || index >= _photos.value.size) return
        _selectedPhotoIndex.value = index
        val photo = _photos.value[index]
        viewModelScope.launch {
            val castUrl = if (photo.isLocal) {
                val localIpAddress = NetworkUtils.getLocalIpAddress()
                "http://$localIpAddress:9000/image/$index"
            } else {
                photo.remoteUrl ?: ""
            }
            if (castUrl.isNotEmpty()) {
                _castedImageUrl.value = castUrl
                _tvScale.value = 1.0f
            }
        }
    }

    fun exitFullScreenTv() {
        _castedImageUrl.value = null
    }

    fun zoomInTvLocal() {
        _tvScale.value = (_tvScale.value + 0.25f).coerceAtMost(3.0f)
    }

    fun zoomOutTvLocal() {
        _tvScale.value = (_tvScale.value - 0.25f).coerceAtLeast(0.5f)
    }

    override fun onCleared() {
        super.onCleared()
        stopPhoneServices()
        stopTvServer()
    }
}
