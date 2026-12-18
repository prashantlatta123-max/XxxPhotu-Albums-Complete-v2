package com.sarotech.photualbums

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Compare
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.RotateRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                PhotuAlbumsApp()
            }
        }
    }
}

private enum class AppScreen {
    GALLERY,
    VIEWER,
    EDITOR
}

@Composable
fun PhotuAlbumsApp() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val repo = remember { GalleryRepository(context) }
    val engine = remember { PortraitEditEngine(context) }

    val requiredPermission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        Manifest.permission.READ_MEDIA_IMAGES
    } else {
        Manifest.permission.READ_EXTERNAL_STORAGE
    }

    var hasPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, requiredPermission) ==
                PackageManager.PERMISSION_GRANTED
        )
    }

    val permLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasPermission = granted
    }

    var photos by remember { mutableStateOf<List<GalleryPhoto>>(emptyList()) }
    var selectedPhoto by remember { mutableStateOf<GalleryPhoto?>(null) }
    var currentScreen by remember { mutableStateOf(AppScreen.GALLERY) }
    var statusMsg by remember { mutableStateOf("") }

    LaunchedEffect(hasPermission) {
        if (!hasPermission) {
            permLauncher.launch(requiredPermission)
        } else {
            photos = repo.loadAllPhotos()
        }
    }

    Box(modifier = Modifier.fillMaxSize().background(Color(0xFF0E1110))) {
        if (!hasPermission) {
            Column(
                modifier = Modifier.align(Alignment.Center).padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    "Photu albums needs photo access",
                    color = Color.White,
                    style = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.Medium)
                )
                Spacer(Modifier.height(12.dp))
                Button(onClick = { permLauncher.launch(requiredPermission) }) {
                    Text("Allow Photos")
                }
            }
            return@Box
        }

        when (currentScreen) {
            AppScreen.GALLERY -> {
                GalleryGridScreen(
                    photos = photos,
                    repo = repo,
                    statusMsg = statusMsg,
                    onOpenPhoto = { photo ->
                        selectedPhoto = photo
                        statusMsg = ""
                        currentScreen = AppScreen.VIEWER
                    }
                )
            }

            AppScreen.VIEWER -> {
                val photo = selectedPhoto
                if (photo != null) {
                    PhotoViewerScreen(
                        photo = photo,
                        repo = repo,
                        onBack = { currentScreen = AppScreen.GALLERY },
                        onEdit = { currentScreen = AppScreen.EDITOR }
                    )
                } else {
                    currentScreen = AppScreen.GALLERY
                }
            }

            AppScreen.EDITOR -> {
                val photo = selectedPhoto
                if (photo != null) {
                    PhotoEditorScreen(
                        photo = photo,
                        repo = repo,
                        engine = engine,
                        onBack = { currentScreen = AppScreen.VIEWER },
                        onSaved = { msg ->
                            statusMsg = msg
                            scope.launch {
                                photos = repo.loadAllPhotos()
                            }
                            currentScreen = AppScreen.GALLERY
                        }
                    )
                } else {
                    currentScreen = AppScreen.GALLERY
                }
            }
        }
    }
}

@Composable
private fun GalleryGridScreen(
    photos: List<GalleryPhoto>,
    repo: GalleryRepository,
    statusMsg: String,
    onOpenPhoto: (GalleryPhoto) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text(
                    "Photu albums",
                    color = Color(0xFF7CF5B8),
                    style = TextStyle(fontSize = 21.sp, fontWeight = FontWeight.Bold)
                )
                Text(
                    if (statusMsg.isNotEmpty()) statusMsg else "${photos.size} photos",
                    color = Color(0xFFB8C4BE),
                    style = TextStyle(fontSize = 12.sp)
                )
            }
        }

        LazyVerticalGrid(
            columns = GridCells.Fixed(3),
            contentPadding = PaddingValues(2.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
            modifier = Modifier.fillMaxSize()
        ) {
            items(photos, key = { it.id }) { item ->
                var thumb by remember(item.id) { mutableStateOf<Bitmap?>(null) }
                LaunchedEffect(item.id) {
                    thumb = repo.decodeFastThumbnail(item.id, item.uri, targetPx = 340)
                }
                Box(
                    modifier = Modifier
                        .aspectRatio(1f)
                        .background(Color(0xFF1A1F1D))
                        .clickable { onOpenPhoto(item) }
                ) {
                    val bmp = thumb
                    if (bmp != null) {
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = item.displayName,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PhotoViewerScreen(
    photo: GalleryPhoto,
    repo: GalleryRepository,
    onBack: () -> Unit,
    onEdit: () -> Unit
) {
    var fullBmp by remember(photo.id) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(photo.id) {
        fullBmp = repo.decodeForEdit(photo.uri, maxDim = 1600)
    }

    Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
        val bmp = fullBmp
        if (bmp != null) {
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = photo.displayName,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize()
            )
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.Default.ArrowBack, contentDescription = "Back", tint = Color.White)
            }
            Text(
                photo.displayName,
                color = Color.White,
                style = TextStyle(fontSize = 14.sp),
                maxLines = 1
            )
            Spacer(Modifier.width(48.dp))
        }

        Button(
            onClick = onEdit,
            colors = ButtonDefaults.buttonColors(
                containerColor = Color(0xFF28C77B),
                contentColor = Color.Black
            ),
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .navigationBarsPadding()
                .padding(20.dp)
        ) {
            Icon(Icons.Default.Edit, contentDescription = "Edit")
            Spacer(Modifier.width(6.dp))
            Text("Edit", style = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.SemiBold))
        }
    }
}

@Composable
private fun PhotoEditorScreen(
    photo: GalleryPhoto,
    repo: GalleryRepository,
    engine: PortraitEditEngine,
    onBack: () -> Unit,
    onSaved: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    var sourceBmp by remember(photo.id) { mutableStateOf<Bitmap?>(null) }
    var previewBmp by remember(photo.id) { mutableStateOf<Bitmap?>(null) }
    var editState by remember { mutableStateOf(EditState()) }
    var isRendering by remember { mutableStateOf(false) }
    var isSaving by remember { mutableStateOf(false) }
    var showOriginal by remember { mutableStateOf(false) }

    LaunchedEffect(photo.id) {
        val loaded = repo.decodeForEdit(photo.uri, maxDim = 1280)
        sourceBmp = loaded
        if (loaded != null) {
            isRendering = true
            previewBmp = engine.renderEditedPhoto(loaded, editState)
            isRendering = false
        }
    }

    // Debounced rendering so sliders stay smooth
    LaunchedEffect(sourceBmp, editState) {
        val src = sourceBmp ?: return@LaunchedEffect
        delay(120)
        isRendering = true
        val out = engine.renderEditedPhoto(src, editState)
        previewBmp = out
        isRendering = false
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0E1110))
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack, enabled = !isSaving) {
                Icon(Icons.Default.ArrowBack, contentDescription = "Back", tint = Color.White)
            }
            Text(
                if (isRendering) "Rendering..." else if (showOriginal) "Original" else "Photu Editor",
                color = Color.White,
                style = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { showOriginal = !showOriginal }) {
                    Icon(
                        Icons.Default.Compare,
                        contentDescription = "Compare",
                        tint = if (showOriginal) Color(0xFFFFD54F) else Color.White
                    )
                }
                IconButton(onClick = { editState = EditState() }) {
                    Icon(Icons.Default.Refresh, contentDescription = "Reset", tint = Color.White)
                }
                IconButton(
                    enabled = previewBmp != null && !isSaving,
                    onClick = {
                        val bmp = previewBmp ?: return@IconButton
                        isSaving = true
                        scope.launch {
                            val ok = engine.saveEditedToGallery(bmp, photo.displayName)
                            isSaving = false
                            onSaved(if (ok) "Saved to Photu albums" else "Save failed")
                        }
                    }
                ) {
                    Icon(Icons.Default.Check, contentDescription = "Save", tint = Color(0xFF7CF5B8))
                }
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1.1f)
                .background(Color.Black)
                .pointerInput(Unit) {
                    detectTapGestures { offset ->
                        val nx = (offset.x / size.width.coerceAtLeast(1)).coerceIn(0.05f, 0.95f)
                        val ny = (offset.y / size.height.coerceAtLeast(1)).coerceIn(0.05f, 0.95f)
                        editState = editState.copy(focusX = nx, focusY = ny)
                    }
                }
        ) {
            val bmp = if (showOriginal) sourceBmp else previewBmp
            if (bmp != null) {
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = "Edited Photo",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize()
                )
            }

            if (!showOriginal && editState.portraitEnabled) {
                BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                    val ringSize = 44.dp
                    Box(
                        modifier = Modifier
                            .offset(
                                x = (maxWidth * editState.focusX) - (ringSize / 2),
                                y = (maxHeight * editState.focusY) - (ringSize / 2)
                            )
                            .size(ringSize)
                            .border(2.dp, Color(0xFFFFD54F), CircleShape)
                    )
                }
            }

            if (isRendering || isSaving) {
                CircularProgressIndicator(
                    color = Color(0xFF7CF5B8),
                    modifier = Modifier.align(Alignment.Center).size(30.dp)
                )
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                FilterChip(
                    selected = editState.portraitEnabled,
                    onClick = { editState = editState.copy(portraitEnabled = !editState.portraitEnabled) },
                    label = { Text("Portrait Mode") }
                )
                FilterChip(
                    selected = editState.autoDetection,
                    onClick = { editState = editState.copy(autoDetection = !editState.autoDetection) },
                    leadingIcon = { Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp)) },
                    label = { Text("Auto Detect") }
                )
                IconButton(onClick = {
                    editState = editState.copy(rotationDeg = (editState.rotationDeg + 90) % 360)
                }) {
                    Icon(Icons.Default.RotateRight, contentDescription = "Rotate", tint = Color.White)
                }
            }

            Text(
                "Tap photo to focus (${(editState.focusX * 100).toInt()}%, ${(editState.focusY * 100).toInt()}%)",
                color = Color(0xFFFFD54F),
                style = TextStyle(fontSize = 12.sp)
            )
            Spacer(Modifier.height(6.dp))

            Text("Blur Strength: ${(editState.blurStrength * 100).toInt()}%", color = Color.White, style = TextStyle(fontSize = 13.sp))
            Slider(value = editState.blurStrength, onValueChange = { editState = editState.copy(blurStrength = it) })

            Text("Bokeh Strength: ${(editState.bokehStrength * 100).toInt()}%", color = Color.White, style = TextStyle(fontSize = 13.sp))
            Slider(value = editState.bokehStrength, onValueChange = { editState = editState.copy(bokehStrength = it) })

            Text("Bokeh Shape Size: ${(editState.bokehShapeSize * 100).toInt()}%", color = Color.White, style = TextStyle(fontSize = 13.sp))
            Slider(value = editState.bokehShapeSize, onValueChange = { editState = editState.copy(bokehShapeSize = it) }, valueRange = 0.1f..1f)

            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                BokehShape.entries.forEach { shape ->
                    FilterChip(
                        selected = editState.bokehShape == shape,
                        onClick = { editState = editState.copy(bokehShape = shape) },
                        label = { Text(shape.label.substringBefore(" "), fontSize = 12.sp) }
                    )
                }
            }

            HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp), color = Color(0xFF26302B))

            Text("Brightness: ${(editState.brightness * 100).toInt()}%", color = Color.White, style = TextStyle(fontSize = 13.sp))
            Slider(value = editState.brightness, onValueChange = { editState = editState.copy(brightness = it) }, valueRange = -0.4f..0.4f)

            Text("Contrast: ${String.format("%.2f", editState.contrast)}x", color = Color.White, style = TextStyle(fontSize = 13.sp))
            Slider(value = editState.contrast, onValueChange = { editState = editState.copy(contrast = it) }, valueRange = 0.6f..1.5f)

            Text("Warmth: ${(editState.warmth * 100).toInt()}%", color = Color.White, style = TextStyle(fontSize = 13.sp))
            Slider(value = editState.warmth, onValueChange = { editState = editState.copy(warmth = it) }, valueRange = -0.5f..0.6f)

            Text("Saturation: ${String.format("%.2f", editState.saturation)}x", color = Color.White, style = TextStyle(fontSize = 13.sp))
            Slider(value = editState.saturation, onValueChange = { editState = editState.copy(saturation = it) }, valueRange = 0f..1.8f)
        }
    }
}
