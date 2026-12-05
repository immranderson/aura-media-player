package com.tomdroid.auramediaplayer.music

import com.tomdroid.auramediaplayer.spatialaudio.SpeakerRoute
import com.tomdroid.auramediaplayer.spatialaudio.SpeakerStatus
import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.xr.compose.platform.LocalSpatialCapabilities
import androidx.xr.arcore.ArDevice
import androidx.xr.arcore.TrackingState
import androidx.xr.runtime.Config
import androidx.xr.runtime.DeviceTrackingMode
import androidx.xr.runtime.Session
import androidx.xr.runtime.SessionConfigureSuccess
import androidx.xr.runtime.math.Pose
import androidx.xr.runtime.math.Quaternion
import androidx.xr.runtime.math.Vector3
import androidx.xr.scenecore.scene
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlin.math.abs
import kotlin.math.exp
import java.util.Locale

@Composable
fun MusicPlayer(
    session: Session?,
    onVideo: () -> Unit,
    onMacMedia: (() -> Unit)? = null,
    sharedTrack: SharedMusicTrack? = null,
    onSharedTrackOpened: () -> Unit = {},
) {
    val music: MusicViewModel = viewModel()
    val state by music.state.collectAsStateWithLifecycle()
    var library by rememberSaveable { mutableStateOf(state.selected.songs.isEmpty()) }
    var surround by rememberSaveable { mutableStateOf(false) }
    var hideControls by rememberSaveable { mutableStateOf(false) }
    var returnToWindow by rememberSaveable { mutableStateOf(false) }
    var spaceError by remember { mutableStateOf(false) }
    val listening: ListeningSpaceViewModel = viewModel()
    val listeningState by listening.state.collectAsStateWithLifecycle()
    val visual = listeningState.scene.takeUnless { session == null && it == ListeningScene.GARDEN }
        ?: ListeningScene.RESONANCE
    var controlsRecall by remember { mutableIntStateOf(0) }
    var device by remember(session) { mutableStateOf<ArDevice?>(null) }
    var controlPose by remember(session) { mutableStateOf<Pose?>(null) }
    var floatingControlsReady by remember(session) { mutableStateOf(false) }
    var zoom by rememberSaveable { mutableFloatStateOf(1f) }
    val gardens = listeningState.gardens
    val placements = remember(session, listeningState.layoutRevision) { listeningState.initialPoses.toMutableMap() }
    var spatialSound by rememberSaveable { mutableStateOf(true) }
    var speakerStatus by remember(session) { mutableStateOf(SpeakerStatus.OFF) }
    var speakerTest by remember(session) { mutableStateOf<Pair<Int, Int>?>(null) }

    fun addGarden(style: GardenStyle, route: SpeakerRoute = SpeakerRoute.OFF) {
        listening.accept(ListeningIntent.Add(style, route))
    }
    fun speakerPreset(routes: List<SpeakerRoute>) {
        listening.accept(ListeningIntent.SetRoutes(routes))
        spatialSound = true
    }
    val capabilities = LocalSpatialCapabilities.current
    val inSpace = surround && session != null && capabilities.isContent3dEnabled
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, music) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) music.accept(MusicIntent.Pause) }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            music.accept(MusicIntent.Pause)
        }
    }
    val view = LocalView.current
    DisposableEffect(state.playing, view) {
        val previous = view.keepScreenOn
        if (state.playing) view.keepScreenOn = true
        onDispose { view.keepScreenOn = previous }
    }

    var importTarget by rememberSaveable { mutableStateOf(state.selectedId) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        music.accept(MusicIntent.AddSongs(importTarget, uris))
    }
    val addSongs = {
        importTarget = state.selectedId
        picker.launch(arrayOf("audio/*"))
    }
    fun leaveSpace(homeSpace: Boolean = true) {
        runCatching { session?.scene?.mainPanelEntity?.setEnabled(true) }
        surround = false
        hideControls = false
        controlPose = null
        if (homeSpace) session?.scene?.requestHomeSpace()
        returnToWindow = false
    }
    fun enterSpace() {
        library = false
        if (session == null) return
        spaceError = false
        if (!surround) returnToWindow = !capabilities.isSpatialUiEnabled
        surround = true
        hideControls = false
        if (!capabilities.isContent3dEnabled) session.scene.requestFullSpace()
    }
    LaunchedEffect(sharedTrack) {
        if (sharedTrack != null) {
            library = false
            music.accept(MusicIntent.PlayShared(sharedTrack))
            onSharedTrackOpened()
        }
    }
    var opened by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(session) {
        if (session != null && !opened) {
            opened = true
            if (!library && !surround) enterSpace()
        }
    }
    LaunchedEffect(surround, inSpace, lifecycle) {
        if (surround && !inSpace) {
            delay(6000)
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                spaceError = true
                leaveSpace()
            }
        }
    }
    LaunchedEffect(session, inSpace) {
        if (session == null || !inSpace) return@LaunchedEffect
        val previous = session.config
        val changed = previous.deviceTracking == DeviceTrackingMode.DISABLED
        try {
            if (!changed || runCatching {
                session.configure(Config.Builder(previous).setDeviceTracking(DeviceTrackingMode.SPATIAL).build())
            }.getOrNull() is SessionConfigureSuccess) {
                device = runCatching { ArDevice.getInstance(session) }.getOrNull()
            }
            kotlinx.coroutines.awaitCancellation()
        } finally {
            device = null
            if (changed && session.config.deviceTracking == DeviceTrackingMode.SPATIAL) {
                runCatching { session.configure(Config.Builder(session.config).setDeviceTracking(previous.deviceTracking).build()) }
            }
        }
    }
    if (inSpace) {
        LaunchedEffect(controlsRecall, device, hideControls) {
            if (hideControls) return@LaunchedEffect
            val tracking = device ?: return@LaunchedEffect
            val head = tracking.state.first { it.trackingState == TrackingState.TRACKING }.devicePose
            val target = musicPanelInFrontOf(head)
            controlPose = session.scene.perceptionSpace.transformPoseTo(target, session.scene.activitySpace)
        }
        LaunchedEffect(device, hideControls, visual) {
            if (!hideControls || visual == ListeningScene.GARDEN) return@LaunchedEffect
            val tracking = device ?: return@LaunchedEffect
            while (true) {
                val head = tracking.state.value.takeIf { it.trackingState == TrackingState.TRACKING }?.devicePose
                if (head != null) {
                    val activity = session.scene.perceptionSpace.transformPoseTo(head, session.scene.activitySpace)
                    val toward = controlPose?.let { (it.translation - activity.translation).toNormalized() }
                    if (toward == null || (toward dot activity.forward) < .85f) {
                        controlPose = musicPanelInFrontOf(activity)
                    }
                }
                delay(180)
            }
        }
    }
    fun revealControls() {
        if (!hideControls) return
        val head = device?.state?.value?.takeIf { it.trackingState == TrackingState.TRACKING }?.devicePose
        if (session != null && head != null) {
            controlPose = session.scene.perceptionSpace.transformPoseTo(musicPanelInFrontOf(head), session.scene.activitySpace)
        }
        controlsRecall++
        hideControls = false
    }
    fun handleBack() {
        when {
            inSpace && hideControls -> {
                revealControls()
                Log.d("MusicSpace", "Back recalled the listening controls")
            }
            surround -> {
                Log.d("MusicSpace", "Back exited the listening space")
                leaveSpace()
            }
            else -> onVideo()
        }
    }
    BackHandler(onBack = ::handleBack)
    var ready by remember(session, inSpace, visual == ListeningScene.GARDEN) { mutableStateOf(false) }
    if (inSpace) {
        val failure = { spaceError = true; leaveSpace() }
        if (visual == ListeningScene.GARDEN) {
            TerrariumScene(session, music, gardens, placements, listeningState.layoutRevision, controlPose, listenerPose = {
                device?.state?.value?.takeIf { it.trackingState == TrackingState.TRACKING }?.devicePose?.let {
                    session.scene.perceptionSpace.transformPoseTo(it, session.scene.activitySpace)
                }
            }, spatialSound, capabilities.isSpatialAudioEnabled, speakerTest,
                onAudioStatus = { speakerStatus = it }, onTap = { if (hideControls) revealControls() },
                ready = { ready = true }, onUnavailable = failure)
        } else {
            SurroundScene(session, music, visual, zoom, controlsOpen = !hideControls,
                onZoom = { zoom = it }, ready = { ready = true },
                viewerPose = {
                    device?.state?.value?.takeIf { it.trackingState == TrackingState.TRACKING }?.devicePose?.let {
                        session.scene.perceptionSpace.transformPoseTo(it, session.scene.activitySpace)
                    }
                }, showControls = ::revealControls, onUnavailable = failure)
        }
    }
    val floatingPose = controlPose.takeIf { inSpace }
    val showFloating = floatingPose != null && floatingControlsReady
    val hidingControls = inSpace && hideControls
    val mainPanel = session?.scene?.mainPanelEntity
    val mainPanelAlpha = remember(mainPanel) { mainPanel?.getAlpha() ?: 1f }
    DisposableEffect(mainPanel) {
        val previous = mainPanel?.isEnabled()
        onDispose {
            if (previous != null) runCatching {
                mainPanel.setAlpha(mainPanelAlpha)
                mainPanel.setEnabled(previous)
            }
        }
    }
    SideEffect {
        if (mainPanel != null) {
            // Leave the Activity window enabled for system Back while the panorama is the only visible layer.
            val alpha = if (hidingControls) 0f else mainPanelAlpha
            val enabled = !showFloating || hidingControls
            if (mainPanel.getAlpha() != alpha) mainPanel.setAlpha(alpha)
            if (mainPanel.isEnabled() != enabled) mainPanel.setEnabled(enabled)
        }
    }

    val controls: @Composable () -> Unit = {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.safeDrawingPadding().fillMaxSize().padding(horizontal = 20.dp, vertical = 8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Music", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    if (surround) {
                        TextButton(onClick = { leaveSpace() }) { Text("Exit listening space") }
                    }
                    onMacMedia?.let { TextButton(onClick = it) { Text("Mac media") } }
                    TextButton(onClick = { if (surround) leaveSpace(returnToWindow); onVideo() }) { Text("Video player") }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = !library, onClick = { enterSpace() }, label = { Text("Listen") })
                    FilterChip(selected = library, onClick = { library = true }, label = { Text("Playlists") })
                }
                if (library) {
                    PlaylistPanel(music, addSongs, onSong = { index -> music.accept(MusicIntent.Play(index)); enterSpace() },
                        modifier = Modifier.weight(1f))
                } else {
                    if (!inSpace && visual != ListeningScene.GARDEN) SpacePreview(music, visual, Modifier.weight(1f).fillMaxWidth())
                    SceneChoices(visual, session != null) { option ->
                        listening.accept(ListeningIntent.ChooseScene(option))
                        zoom = 1f
                    }
                    if (state.queue.isEmpty()) {
                        TextButton(onClick = addSongs, enabled = !state.importing) { Text("Add music") }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (session != null) {
                            if (!surround) TextButton(onClick = { enterSpace() }) { Text("Enter listening space") }
                            if (inSpace && ready && (visual != ListeningScene.GARDEN || gardens.isNotEmpty())) {
                                TextButton(onClick = { if (hideControls) revealControls() else hideControls = true }) {
                                    Text(if (hideControls) "Keep controls visible" else "Hide controls")
                                }
                            }
                            if (visual != ListeningScene.GARDEN && zoom != 1f) {
                                TextButton(onClick = { zoom = 1f }) { Text("Reset zoom") }
                            }
                        }
                    }
                    if (inSpace) Text(if (visual == ListeningScene.GARDEN) "Pinch and drag a terrarium to place it. Tap a terrarium or press Back for controls."
                        else "Pinch and drag up or down to zoom. Tap the scene or press Back for controls.", style = MaterialTheme.typography.bodySmall)
                    if (spaceError) Text("Surround rendering is unavailable. The visualizer is playing in the window.")
                }
                if (!library && visual == ListeningScene.GARDEN) {
                    TerrariumControls(gardens, spatialSound, speakerStatus, onSpatialSound = { spatialSound = it },
                        onAdd = { addGarden(it) },
                        onEdit = { edited -> listening.accept(ListeningIntent.Edit(edited)) },
                        onRemove = { removed -> listening.accept(ListeningIntent.Remove(removed.id)) },
                        onPreset = ::speakerPreset, layouts = listeningState.layouts,
                        onSave = { listening.accept(ListeningIntent.SaveLayout(it, placements.toMap())) },
                        onLoad = { listening.accept(ListeningIntent.LoadLayout(it)) },
                        onDelete = { listening.accept(ListeningIntent.DeleteLayout(it)) },
                        onTest = { id -> speakerTest = id to ((speakerTest?.second ?: 0) + 1) }, modifier = Modifier.weight(1f, fill = false))
                }
                state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (state.queue.isNotEmpty()) Transport(music) { music.accept(MusicIntent.Toggle) }
            }
        }
    }
    val panelContent: @Composable () -> Unit = {
        if (inSpace && hideControls) {
            HiddenListeningControls(zoom, onZoom = { if (visual != ListeningScene.GARDEN) zoom = it },
                onReveal = ::revealControls)
        } else {
            controls()
        }
    }
    if (session != null && floatingPose != null) {
        MusicControlsPanel(session, floatingPose, ready = { floatingControlsReady = it }, onBack = ::handleBack,
            content = panelContent)
    }
    if (!showFloating || hidingControls) panelContent()
}

@Composable
private fun HiddenListeningControls(zoom: Float, onZoom: (Float) -> Unit, onReveal: () -> Unit) {
    val initialZoom by rememberUpdatedState(zoom)
    val updateZoom by rememberUpdatedState(onZoom)
    val reveal by rememberUpdatedState(onReveal)
    Box(Modifier.fillMaxSize()
        .semantics {
            contentDescription = "Show listening controls"
            onClick {
                reveal()
                true
            }
        }
        .pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown()
                val startZoom = initialZoom
                var dragged = false
                while (true) {
                    val pointer = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                    if (pointer.isConsumed) break
                    if (!pointer.pressed) {
                        if (!dragged) reveal()
                        break
                    }
                    val delta = pointer.position - down.position
                    val slop = maxOf(viewConfiguration.touchSlop, size.height * .045f)
                    if (delta.getDistance() > slop) dragged = true
                    if (dragged) {
                        val vertical = if (delta.y > 0) (delta.y - slop).coerceAtLeast(0f)
                            else (delta.y + slop).coerceAtMost(0f)
                        updateZoom((startZoom * exp(-2.2f * vertical / size.height.coerceAtLeast(1))).coerceIn(.45f, 3f))
                        pointer.consume()
                    }
                }
            }
        })
}

private fun musicPanelInFrontOf(head: Pose): Pose {
    val forward = head.forward
    val up = if (abs(forward dot Vector3.Up) > .995f) head.up else Vector3.Up
    return Pose(head.translation + forward * 1.45f, Quaternion.fromLookTowards(-forward, up))
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SceneChoices(selected: ListeningScene, canPlaceObjects: Boolean, onSelect: (ListeningScene) -> Unit) {
    FlowRow(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        ListeningScene.entries.filter {
            it != ListeningScene.KALEIDOSCOPE && (canPlaceObjects || it != ListeningScene.GARDEN)
        }.forEach { option ->
            FilterChip(selected = option == selected, onClick = { onSelect(option) }, label = { Text(option.title) })
        }
    }
}

@Composable
private fun Transport(music: MusicViewModel, onToggle: () -> Unit) {
    val state by music.state.collectAsStateWithLifecycle()
    val songs = state.queue
    val index = songs.indexOfFirst { it.id == state.currentId }.coerceAtLeast(0)
    var elapsed by remember(state.currentId) { mutableLongStateOf(music.position) }
    var scrubbing by remember(state.currentId) { mutableStateOf<Float?>(null) }
    LaunchedEffect(state.playing, state.currentId, state.duration, state.seekRevision) {
        do {
            elapsed = music.position
            if (state.playing) delay(220)
        } while (state.playing)
    }
    HorizontalDivider()
    Text(songs.getOrNull(index)?.name.orEmpty(), modifier = Modifier.padding(top = 8.dp),
        style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    val duration = state.duration
    val fraction = scrubbing ?: if (duration > 0) (elapsed.toFloat() / duration).coerceIn(0f, 1f) else 0f
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(timestamp(if (scrubbing != null) (duration * fraction).toLong() else elapsed))
        Slider(value = fraction, onValueChange = { scrubbing = it }, enabled = duration > 0,
            modifier = Modifier.weight(1f), onValueChangeFinished = {
                elapsed = (duration * fraction).toLong()
                music.accept(MusicIntent.Seek(elapsed))
                scrubbing = null
            })
        Text(timestamp(duration))
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = { music.accept(MusicIntent.Previous) }) { Text("Previous") }
        FilledTonalButton(onClick = onToggle) { Text(if (state.wantsPlayback) "Pause" else "Play") }
        TextButton(onClick = { music.accept(MusicIntent.Next) }, enabled = index < songs.lastIndex) { Text("Next") }
    }
}

private fun timestamp(ms: Long): String = String.format(Locale.ROOT, "%d:%02d", ms / 60000, ms / 1000 % 60)

@Composable
private fun PlaylistPanel(music: MusicViewModel, addSongs: () -> Unit, onSong: (Int) -> Unit, modifier: Modifier) {
    val state by music.state.collectAsStateWithLifecycle()
    var choose by remember { mutableStateOf(false) }
    var manage by remember { mutableStateOf(false) }
    var dialog by rememberSaveable { mutableStateOf<String?>(null) }
    val list = state.selected
    Column(modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) {
                TextButton(onClick = { choose = true }) {
                    Text(list.name + " ▾", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                DropdownMenu(expanded = choose, onDismissRequest = { choose = false }) {
                    state.playlists.forEach { item ->
                        DropdownMenuItem(text = { Text(item.name) }, onClick = { music.accept(MusicIntent.Choose(item.id)); choose = false })
                    }
                    DropdownMenuItem(text = { Text("New playlist") }, onClick = { choose = false; dialog = "new" })
                }
            }
            TextButton(onClick = addSongs, enabled = !state.importing) { Text(if (state.importing) "Adding…" else "Add tracks") }
            Box {
                TextButton(onClick = { manage = true }) { Text("Manage") }
                DropdownMenu(expanded = manage, onDismissRequest = { manage = false }) {
                    listOf("New playlist" to "new", "Rename" to "rename", "Delete" to "delete").forEach { (label, action) ->
                        DropdownMenuItem(text = { Text(label) }, onClick = { manage = false; dialog = action })
                    }
                }
            }
        }
        if (list.songs.isEmpty()) Text("Add local audio files to this playlist.", Modifier.padding(vertical = 12.dp))
        LazyColumn {
            itemsIndexed(list.songs, key = { _, song -> song.id }) { index, song ->
                var menu by remember { mutableStateOf(false) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(song.name, Modifier.weight(1f).clickable { onSong(index) }.padding(vertical = 14.dp),
                        color = if (song.id == state.currentId) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Box {
                        TextButton(onClick = { menu = true }) { Text("Edit") }
                        DropdownMenu(menu, onDismissRequest = { menu = false }) {
                            DropdownMenuItem(text = { Text("Move up") }, enabled = index > 0,
                                onClick = { menu = false; music.accept(MusicIntent.Move(index, -1)) })
                            DropdownMenuItem(text = { Text("Move down") }, enabled = index < list.songs.lastIndex,
                                onClick = { menu = false; music.accept(MusicIntent.Move(index, 1)) })
                            DropdownMenuItem(text = { Text("Remove") }, onClick = { menu = false; music.accept(MusicIntent.Remove(index)) })
                        }
                    }
                }
                HorizontalDivider()
            }
        }
    }
    val action = dialog ?: return
    var name by rememberSaveable(action) { mutableStateOf(if (action == "rename") list.name else "") }
    AlertDialog(onDismissRequest = { dialog = null },
        title = { Text(when (action) { "delete" -> "Delete playlist?"; "rename" -> "Rename playlist"; else -> "New playlist" }) },
        text = {
            if (action == "delete") Text("Remove “${list.name}” from your playlists? Your audio files stay on your device.")
            else OutlinedTextField(value = name, onValueChange = { name = it }, singleLine = true, label = { Text("Playlist name") })
        }, confirmButton = {
            TextButton(enabled = action == "delete" || name.isNotBlank(), onClick = {
                when (action) { "delete" -> music.accept(MusicIntent.Delete); "rename" -> music.accept(MusicIntent.Rename(name)); else -> music.accept(MusicIntent.Create(name)) }
                dialog = null
            }) { Text(if (action == "delete") "Delete" else "Save") }
        }, dismissButton = { TextButton(onClick = { dialog = null }) { Text("Cancel") } })
}
