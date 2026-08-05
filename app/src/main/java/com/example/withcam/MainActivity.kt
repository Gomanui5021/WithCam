package com.example.withcam

import android.Manifest
import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.*
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.audiofx.LoudnessEnhancer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.util.Log
import android.view.OrientationEventListener
import android.view.Surface
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.*
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.example.withcam.ui.theme.WithCamTheme
import kotlinx.coroutines.delay
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.roundToInt

// 写真オーバーレイ用のデータ管理クラス
class OverlayPhoto(
    val id: String = UUID.randomUUID().toString(),
    val uri: Uri,
    initialRelX: Float = 0.5f,
    initialRelY: Float = 0.5f,
    initialSizeDp: Float = 160f
) {
    var relX by mutableStateOf(initialRelX)
    var relY by mutableStateOf(initialRelY)
    var sizeDp by mutableStateOf(initialSizeDp)
}

class MainActivity : ComponentActivity() {
    private lateinit var cameraExecutor: ExecutorService

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        
        applyRotationAnimation()
        
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        applyRotationAnimation()

        WindowCompat.getInsetsController(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.statusBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        
        cameraExecutor = Executors.newSingleThreadExecutor()

        setContent {
            WithCamTheme {
                Surface(modifier = Modifier.fillMaxSize(), color = Color.Black) {
                    CameraScreen(cameraExecutor)
                }
            }
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        applyRotationAnimation()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyRotationAnimation()
    }

    private fun applyRotationAnimation() {
        val lp = window.attributes
        lp.rotationAnimation = WindowManager.LayoutParams.ROTATION_ANIMATION_JUMPCUT
        window.attributes = lp
    }

    override fun onDestroy() {
        super.onDestroy()
        cameraExecutor.shutdown()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CameraScreen(cameraExecutor: ExecutorService) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val configuration = LocalConfiguration.current
    val layoutDirection = LocalLayoutDirection.current
    
    var sensorRotation by remember { mutableStateOf(Surface.ROTATION_0) }
    val isLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    val overlayPhotos = remember { mutableStateListOf<OverlayPhoto>() }
    var selectedPhotoId by remember { mutableStateOf<String?>(null) }
    
    // UIコンテナ全体のサイズ
    var containerSize by remember { mutableStateOf(IntSize.Zero) }
    // 実際のプレビュー表示エリアのサイズと位置
    var previewViewRect by remember { mutableStateOf(Rect()) }
    
    var isCameraOn by remember { mutableStateOf(true) }
    var showSettings by remember { mutableStateOf(false) }
    var selectedRatio by remember { mutableStateOf("4:3") }

    val selectedAspectRatio = when (selectedRatio) {
        "16:9" -> AspectRatio.RATIO_16_9
        else -> AspectRatio.RATIO_4_3
    }

    var hasCameraPermission by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }

    val photoPickerLauncher = rememberLauncherForActivityResult(contract = ActivityResultContracts.GetContent()) { uri ->
        uri?.let { overlayPhotos.add(OverlayPhoto(uri = it)) }
    }

    val launcher = rememberLauncherForActivityResult(contract = ActivityResultContracts.RequestPermission()) { granted ->
        hasCameraPermission = granted
    }

    LaunchedEffect(Unit) {
        if (!hasCameraPermission) launcher.launch(Manifest.permission.CAMERA)
    }

    var showSaveMessage by remember { mutableStateOf(false) }
    var showShutterMessage by remember { mutableStateOf(false) }

    LaunchedEffect(showSettings) {
        if (showSettings) isCameraOn = false
    }

    if (hasCameraPermission) {
        if (showSettings) {
            SettingsScreen(
                onClose = { showSettings = false },
                selectedRatio = selectedRatio,
                onRatioSelected = { selectedRatio = it }
            )
        } else {
            val previewView = remember(context) { 
                PreviewView(context).apply {
                    scaleType = PreviewView.ScaleType.FILL_CENTER
                }
            }
            val imageCapture = remember(selectedAspectRatio) {
                ImageCapture.Builder()
                    .setResolutionSelector(
                        ResolutionSelector.Builder()
                            .setAspectRatioStrategy(AspectRatioStrategy(selectedAspectRatio, AspectRatioStrategy.FALLBACK_RULE_AUTO))
                            .setResolutionStrategy(ResolutionStrategy.HIGHEST_AVAILABLE_STRATEGY)
                            .build()
                    )
                    .build()
            }
            val cameraSelector = CameraSelector.DEFAULT_BACK_CAMERA

            DisposableEffect(context, imageCapture) {
                val orientationEventListener = object : OrientationEventListener(context) {
                    override fun onOrientationChanged(orientation: Int) {
                        if (orientation == ORIENTATION_UNKNOWN) return
                        val rotation = when (orientation) {
                            in 45 until 135 -> Surface.ROTATION_270
                            in 135 until 225 -> Surface.ROTATION_180
                            in 225 until 315 -> Surface.ROTATION_90
                            else -> Surface.ROTATION_0
                        }
                        if (sensorRotation != rotation) {
                            sensorRotation = rotation
                            try { imageCapture.targetRotation = rotation } catch (e: Exception) {}
                        }
                    }
                }
                orientationEventListener.enable()
                onDispose { orientationEventListener.disable() }
            }

            LaunchedEffect(previewView, lifecycleOwner, isCameraOn, selectedAspectRatio) {
                val cameraProviderFuture = ProcessCameraProvider.getInstance(context)
                cameraProviderFuture.addListener({
                    val cameraProvider = cameraProviderFuture.get()
                    cameraProvider.unbindAll()
                    if (isCameraOn) {
                        val preview = Preview.Builder()
                            .setResolutionSelector(
                                ResolutionSelector.Builder()
                                    .setAspectRatioStrategy(AspectRatioStrategy(selectedAspectRatio, AspectRatioStrategy.FALLBACK_RULE_AUTO))
                                    .setResolutionStrategy(ResolutionStrategy.HIGHEST_AVAILABLE_STRATEGY)
                                    .build()
                            )
                            .build()
                            .also { it.setSurfaceProvider(previewView.surfaceProvider) }
                        try {
                            cameraProvider.bindToLifecycle(lifecycleOwner, cameraSelector, preview, imageCapture)
                        } catch (e: Exception) {
                            Log.e("WithCam", "Binding failed", e)
                        }
                    }
                }, ContextCompat.getMainExecutor(context))
            }

            val navPadding = WindowInsets.navigationBars.asPaddingValues()

            Box(modifier = Modifier
                .fillMaxSize()
                .onGloballyPositioned { containerSize = it.size }
                .clickable { selectedPhotoId = null }
            ) {
                // プレビュー表示エリア
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(
                            if (isLandscape)
                                PaddingValues(start = 0.dp, end = 120.dp, top = 0.dp, bottom = 0.dp)
                            else
                                PaddingValues(start = 0.dp, end = 0.dp, top = 40.dp, bottom = 150.dp)
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    val boxRatio = when(selectedRatio) {
                        "16:9" -> if (isLandscape) 16f/9f else 9f/16f
                        "1:1" -> 1f
                        else -> if (isLandscape) 4f/3f else 3f/4f
                    }
                    Box(
                        modifier = Modifier
                            .aspectRatio(boxRatio)
                            .onGloballyPositioned { coordinates ->
                                val pos = coordinates.positionInRoot()
                                previewViewRect = Rect(
                                    pos.x.toInt(),
                                    pos.y.toInt(),
                                    (pos.x + coordinates.size.width).toInt(),
                                    (pos.y + coordinates.size.height).toInt()
                                )
                            }
                            .background(if (isCameraOn) Color.Transparent else Color(0xFFDCDCDC), RoundedCornerShape(if (isCameraOn) 0.dp else 12.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        if (isCameraOn) {
                            AndroidView(factory = { previewView }, modifier = Modifier.fillMaxSize())
                        }
                    }
                }

                // 写真オーバーレイ
                overlayPhotos.forEach { photo ->
                    val isSelected = selectedPhotoId == photo.id
                    val absX = photo.relX * containerSize.width
                    val absY = photo.relY * containerSize.height

                    Box(
                        modifier = Modifier
                            .offset { IntOffset(absX.roundToInt(), absY.roundToInt()) }
                            .size(photo.sizeDp.dp)
                            .pointerInput(containerSize) {
                                detectTransformGestures { _, pan, zoom, _ ->
                                    if (containerSize.width > 0 && containerSize.height > 0) {
                                        photo.relX += pan.x / containerSize.width
                                        photo.relY += pan.y / containerSize.height
                                    }
                                    photo.sizeDp = (photo.sizeDp * zoom).coerceIn(40f, 1000f)
                                    selectedPhotoId = photo.id
                                }
                            }
                            .clickable { selectedPhotoId = if (isSelected) null else photo.id }
                            .border(width = if (isSelected) 2.dp else 0.dp, color = if (isSelected) Color.White else Color.Transparent, shape = RoundedCornerShape(4.dp))
                    ) {
                        Image(painter = rememberUriPainter(photo.uri), contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                        if (isSelected) {
                            IconButton(
                                onClick = { overlayPhotos.remove(photo); selectedPhotoId = null },
                                modifier = Modifier.align(Alignment.TopEnd).size(32.dp).background(Color.Red.copy(alpha = 0.8f), RoundedCornerShape(4.dp))
                            ) { Icon(imageVector = Icons.Default.Delete, contentDescription = "削除", tint = Color.White, modifier = Modifier.size(20.dp)) }

                            Box(
                                modifier = Modifier
                                    .align(Alignment.BottomStart)
                                    .padding(4.dp)
                                    .width(120.dp)
                                    .height(40.dp)
                                    .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(20.dp))
                                    .pointerInput(Unit) {
                                        detectDragGestures { change, dragAmount ->
                                            change.consume()
                                            photo.sizeDp = (photo.sizeDp + dragAmount.x * 0.5f).coerceIn(40f, 1000f)
                                        }
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceEvenly,
                                    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp)
                                ) {
                                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, null, tint = Color.White, modifier = Modifier.size(24.dp))
                                    Text("ズーム", color = Color.White, style = MaterialTheme.typography.labelSmall)
                                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = Color.White, modifier = Modifier.size(24.dp))
                                }
                            }
                        }
                    }
                }

                // 設定ボタン
                IconButton(
                    onClick = { showSettings = true },
                    modifier = Modifier
                        .align(if (isLandscape) Alignment.TopStart else Alignment.TopEnd)
                        .padding(
                            top = if (isLandscape) 16.dp else 48.dp,
                            start = if (isLandscape) 16.dp else 0.dp,
                            end = if (isLandscape) 0.dp else 16.dp
                        )
                        .size(48.dp)
                        .background(Color.DarkGray.copy(alpha = 0.7f), RoundedCornerShape(12.dp))
                ) {
                    Icon(Icons.Default.Settings, "Settings", modifier = Modifier.size(28.dp), tint = Color.White)
                }

                if (isLandscape) {
                    val navEnd = navPadding.calculateEndPadding(layoutDirection)
                    Box(modifier = Modifier.fillMaxHeight().width(110.dp + navEnd).align(Alignment.CenterEnd)) {
                        Column(
                            modifier = Modifier.fillMaxSize().padding(end = navEnd),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(80.dp, Alignment.CenterVertically)
                        ) {
                            IconButton(onClick = {
                                isCameraOn = false
                                photoPickerLauncher.launch("image/*")
                            }, modifier = Modifier.size(64.dp).background(Color.DarkGray.copy(alpha = 0.7f), RoundedCornerShape(14.dp))) {
                                Icon(Icons.Default.PhotoLibrary, "Pick Photo", modifier = Modifier.size(32.dp), tint = Color.White)
                            }
                            Box(modifier = Modifier.size(84.dp).background(if (isCameraOn) Color.White else Color.Gray, RoundedCornerShape(20.dp))
                                .clickable(enabled = isCameraOn) {
                                    showShutterMessage = true
                                    playSound(context)
                                    takePhoto(context, imageCapture, cameraExecutor, overlayPhotos, containerSize, previewViewRect, isCameraOn) {
                                        showShutterMessage = false
                                        showSaveMessage = true
                                    }
                                }, contentAlignment = Alignment.Center) {
                                Icon(Icons.Default.CameraAlt, "Take Photo", modifier = Modifier.size(44.dp), tint = Color.Black)
                            }
                            IconButton(onClick = { isCameraOn = !isCameraOn }, modifier = Modifier.size(64.dp).background(Color.DarkGray.copy(alpha = 0.7f), RoundedCornerShape(14.dp))) {
                                Icon(imageVector = if (isCameraOn) Icons.Default.Videocam else Icons.Default.VideocamOff, contentDescription = "Camera Toggle", modifier = Modifier.size(32.dp), tint = Color.White)
                            }
                        }
                    }
                } else {
                    val navBottom = navPadding.calculateBottomPadding()
                    Box(modifier = Modifier.fillMaxWidth().height(140.dp + navBottom).align(Alignment.BottomCenter)) {
                        Row(
                            modifier = Modifier.fillMaxSize().padding(bottom = navBottom),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(64.dp, Alignment.CenterHorizontally)
                        ) {
                            IconButton(onClick = { isCameraOn = !isCameraOn }, modifier = Modifier.size(64.dp).background(Color.DarkGray.copy(alpha = 0.7f), RoundedCornerShape(14.dp))) {
                                Icon(imageVector = if (isCameraOn) Icons.Default.Videocam else Icons.Default.VideocamOff, contentDescription = "Camera Toggle", modifier = Modifier.size(32.dp), tint = Color.White)
                            }
                            Box(modifier = Modifier.size(84.dp).background(if (isCameraOn) Color.White else Color.Gray, RoundedCornerShape(20.dp))
                                .clickable(enabled = isCameraOn) {
                                    showShutterMessage = true
                                    playSound(context)
                                    takePhoto(context, imageCapture, cameraExecutor, overlayPhotos, containerSize, previewViewRect, isCameraOn) {
                                        showShutterMessage = false
                                        showSaveMessage = true
                                    }
                                }, contentAlignment = Alignment.Center) {
                                Icon(Icons.Default.CameraAlt, "Take Photo", modifier = Modifier.size(44.dp), tint = Color.Black)
                            }
                            IconButton(onClick = {
                                isCameraOn = false
                                photoPickerLauncher.launch("image/*")
                            }, modifier = Modifier.size(64.dp).background(Color.DarkGray.copy(alpha = 0.7f), RoundedCornerShape(14.dp))) {
                                Icon(Icons.Default.PhotoLibrary, "Pick Photo", modifier = Modifier.size(32.dp), tint = Color.White)
                            }
                        }
                    }
                }

                Box(modifier = Modifier.align(Alignment.Center)) {
                    AnimatedVisibility(visible = showShutterMessage, enter = fadeIn(), exit = fadeOut()) {
                        Surface(color = Color.Black.copy(alpha = 0.7f), shape = RoundedCornerShape(8.dp)) {
                            Text(text = "撮影", color = Color.White, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                    AnimatedVisibility(visible = showSaveMessage, enter = fadeIn(), exit = fadeOut()) {
                        Surface(color = Color.Black.copy(alpha = 0.7f), shape = RoundedCornerShape(8.dp)) {
                            Text(text = "画像を保存しました", color = Color.White, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.bodyMedium)
                        }
                        LaunchedEffect(showSaveMessage) { if (showSaveMessage) { delay(2000); showSaveMessage = false } }
                    }
                }
            }
        }
    } else {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Button(onClick = { launcher.launch(Manifest.permission.CAMERA) }) { Text("カメラ権限を許可してください") }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    onClose: () -> Unit,
    selectedRatio: String,
    onRatioSelected: (String) -> Unit
) {
    var showLicenseDetail by remember { mutableStateOf(false) }
    val context = LocalContext.current

    DisposableEffect(Unit) {
        val activity = context as? Activity
        val originalOrientation = activity?.requestedOrientation ?: ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        onDispose { activity?.requestedOrientation = originalOrientation }
    }

    BackHandler { if (showLicenseDetail) showLicenseDetail = false else onClose() }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (showLicenseDetail) "ライセンス詳細" else "設定") },
                navigationIcon = { IconButton(onClick = { if (showLicenseDetail) showLicenseDetail = false else onClose() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "戻る") } },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Black, titleContentColor = Color.White, navigationIconContentColor = Color.White)
            )
        }
    ) { innerPadding ->
        Column(modifier = Modifier.padding(innerPadding).fillMaxSize().background(Color.White)) {
            if (!showLicenseDetail) {
                ListItem(
                    headlineContent = { Text("出力サイズ") },
                    leadingContent = { Icon(Icons.Default.AspectRatio, null) },
                    supportingContent = {
                        Row(
                            modifier = Modifier.padding(top = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            listOf("4:3", "16:9", "1:1").forEach { ratio ->
                                FilterChip(
                                    selected = selectedRatio == ratio,
                                    onClick = { onRatioSelected(ratio) },
                                    label = { Text(ratio) }
                                )
                            }
                        }
                    }
                )
                HorizontalDivider(color = Color.LightGray)
                ListItem(
                    headlineContent = { Text("ライセンス") },
                    leadingContent = { Icon(Icons.Default.Description, null) },
                    trailingContent = { Icon(Icons.Default.ChevronRight, null) },
                    modifier = Modifier.clickable { showLicenseDetail = true }
                )
                HorizontalDivider(color = Color.LightGray)
            } else {
                Column(modifier = Modifier.padding(16.dp).verticalScroll(rememberScrollState())) {
                    Text("WithCam", style = MaterialTheme.typography.headlineSmall, color = Color.Black, fontWeight = FontWeight.Bold)
                    Spacer(modifier = Modifier.height(16.dp))
                    Text("このアプリは以下のオープンソースライブラリと技術を使用しています：", style = MaterialTheme.typography.bodyMedium)
                    Spacer(modifier = Modifier.height(24.dp))
                    Text("Android Jetpack CameraX", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text("カメラ機能の高度な制御と最適化のために使用しています。", style = MaterialTheme.typography.bodySmall)
                    Text("公式ドキュメントを開く", color = Color(0xFF1A73E8), textDecoration = TextDecoration.Underline,
                        modifier = Modifier.padding(top = 4.dp).clickable { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://developer.android.com/training/camerax"))) })
                    Spacer(modifier = Modifier.height(24.dp))
                    Text("Jetpack Compose", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text("宣言的UIフレームワークとして、直感的なインターフェースの構築に使用しています。", style = MaterialTheme.typography.bodySmall)
                    Text("公式ドキュメントを開く", color = Color(0xFF1A73E8), textDecoration = TextDecoration.Underline,
                        modifier = Modifier.padding(top = 4.dp).clickable { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://developer.android.com/jetpack/compose"))) })
                    Spacer(modifier = Modifier.height(24.dp))
                    Text("Material Symbols & Icons", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text("Googleが提供する、分かりやすく一貫性のあるアイコンセットを使用しています。", style = MaterialTheme.typography.bodySmall)
                    Text("Google Fontsを開く", color = Color(0xFF1A73E8), textDecoration = TextDecoration.Underline,
                        modifier = Modifier.padding(top = 4.dp).clickable { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://fonts.google.com/icons"))) })
                    Spacer(modifier = Modifier.height(32.dp))
                    Text("シャッター音 : OtoLogic様", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text("OtoLogic様のサイトを開く", color = Color(0xFF1A73E8), textDecoration = TextDecoration.Underline,
                        modifier = Modifier.padding(top = 4.dp).clickable { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://otologic.jp"))) })
                    Spacer(modifier = Modifier.height(32.dp))
                    Text("Copyright (c) 2024 WithCam Team. All rights reserved.", style = MaterialTheme.typography.labelSmall, color = Color.Gray)
                    val versionName = try {
                        val pInfo = context.packageManager.getPackageInfo(context.packageName, 0)
                        pInfo.versionName
                    } catch (e: Exception) { "unknown" }
                    Text("Withcam ver $versionName", style = MaterialTheme.typography.labelSmall, color = Color.Gray)
                }
            }
        }
    }
}

@Composable
fun rememberUriPainter(uri: Uri): Painter {
    val context = LocalContext.current
    val bitmap = remember(uri) { loadBitmapFromUri(context, uri)?.asImageBitmap() }
    return if (bitmap != null) remember(bitmap) { BitmapPainter(bitmap) } else remember { ColorPainter(Color.DarkGray) }
}

private fun loadBitmapFromUri(context: Context, uri: Uri): Bitmap? {
    return try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val source = ImageDecoder.createSource(context.contentResolver, uri)
            ImageDecoder.decodeBitmap(source) { decoder, _, _ -> decoder.isMutableRequired = true }
        } else {
            @Suppress("DEPRECATION")
            MediaStore.Images.Media.getBitmap(context.contentResolver, uri).copy(Bitmap.Config.ARGB_8888, true)
        }
    } catch (e: Exception) { null }
}

private fun playSound(context: Context) {
    val mediaPlayer = MediaPlayer.create(context, R.raw.shutter)
    val audioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
        .build()
    mediaPlayer.setAudioAttributes(audioAttributes)
    mediaPlayer.setVolume(1.0f, 1.0f) // 最大音量に設定
    try {
        // LoudnessEnhancerでさらに音圧を上げる (1000mB = +10dB)
        val enhancer = LoudnessEnhancer(mediaPlayer.audioSessionId)
        enhancer.setTargetGain(1000) 
        enhancer.enabled = true
    } catch (e: Exception) {
        Log.e("WithCam", "LoudnessEnhancer failed", e)
    }
    mediaPlayer.setOnCompletionListener { it.release() }
    mediaPlayer.start()
}

private fun takePhoto(
    context: Context,
    imageCapture: ImageCapture,
    executor: ExecutorService,
    overlayPhotos: List<OverlayPhoto>,
    containerSize: IntSize,
    previewViewRect: Rect,
    isCameraOn: Boolean,
    onSaved: () -> Unit
) {
    val density = context.resources.displayMetrics.density

    fun processBitmap(sourceBitmap: Bitmap) {
        val resultBitmap = sourceBitmap.copy(Bitmap.Config.ARGB_8888, true)
        val canvas = Canvas(resultBitmap)
        
        val bmpW = resultBitmap.width.toFloat()
        val bmpH = resultBitmap.height.toFloat()
        val previewW = previewViewRect.width().toFloat()
        val previewH = previewViewRect.height().toFloat()

        // プレビューエリア内でのカメラ映像の実際の描画サイズを計算
        // FILL_CENTERの場合、アスペクト比が一致していればFIT_CENTERと同じ
        val scale = Math.max(previewW / bmpW, previewH / bmpH)
        val actualW = bmpW * scale
        val actualH = bmpH * scale
        
        // プレビューエリア内での映像のオフセット
        val offsetXInPreview = (previewW - actualW) / 2f
        val offsetYInPreview = (previewH - actualH) / 2f
        
        // 画面全体(containerSize)の中での映像の絶対座標
        val absoluteVideoLeft = previewViewRect.left + offsetXInPreview
        val absoluteVideoTop = previewViewRect.top + offsetYInPreview

        overlayPhotos.forEach { photo ->
            val overlayBitmap = loadBitmapFromUri(context, photo.uri)
            if (overlayBitmap != null) {
                // UI上のサイズをビットマップ上のピクセルサイズに変換
                val boxSizeOnBmp = (photo.sizeDp * density) / scale
                
                // スクリーン上の絶対座標を計算
                val screenX = photo.relX * containerSize.width
                val screenY = photo.relY * containerSize.height
                
                // 映像エリア外に配置されたものは無視（または映像内の座標に変換）
                val bmpX = (screenX - absoluteVideoLeft) / scale
                val bmpY = (screenY - absoluteVideoTop) / scale
                
                val imgW = overlayBitmap.width.toFloat()
                val imgH = overlayBitmap.height.toFloat()
                val imgAspect = imgW / imgH
                
                val drawW: Float
                val drawH: Float
                if (imgAspect > 1f) {
                    drawW = boxSizeOnBmp
                    drawH = boxSizeOnBmp / imgAspect
                } else {
                    drawH = boxSizeOnBmp
                    drawW = boxSizeOnBmp * imgAspect
                }
                
                val innerOffsetX = (boxSizeOnBmp - drawW) / 2f
                val innerOffsetY = (boxSizeOnBmp - drawH) / 2f
                
                val rect = RectF(
                    bmpX + innerOffsetX, 
                    bmpY + innerOffsetY, 
                    bmpX + innerOffsetX + drawW, 
                    bmpY + innerOffsetY + drawH
                )
                canvas.drawBitmap(overlayBitmap, null, rect, null)
            }
        }
        
        // 出力サイズに合わせてクロップ
        val targetAspect = previewW / previewH
        val croppedBitmap = cropToAspectRatio(resultBitmap, targetAspect)
        saveBitmapToGallery(context, croppedBitmap, onSaved)
    }

    if (isCameraOn) {
        imageCapture.takePicture(executor, object : ImageCapture.OnImageCapturedCallback() {
            override fun onCaptureSuccess(image: ImageProxy) {
                val bitmap = imageProxyToBitmap(image)
                image.close()
                if (bitmap != null) processBitmap(bitmap)
            }
            override fun onError(exception: ImageCaptureException) { Log.e("WithCam", "Capture failed", exception) }
        })
    } else {
        val width = if (previewViewRect.width() > 0) previewViewRect.width() else containerSize.width
        val height = if (previewViewRect.height() > 0) previewViewRect.height() else containerSize.height
        val grayBitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(grayBitmap)
        canvas.drawColor(Color(0xFFDCDCDC).toArgb())
        processBitmap(grayBitmap)
    }
}

private fun imageProxyToBitmap(image: ImageProxy): Bitmap? {
    val planeProxy = image.planes[0]
    val buffer = planeProxy.buffer
    val bytes = ByteArray(buffer.remaining())
    buffer.get(bytes)
    val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    val matrix = Matrix()
    matrix.postRotate(image.imageInfo.rotationDegrees.toFloat())
    return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
}

private fun cropToAspectRatio(bitmap: Bitmap, aspectRatio: Float): Bitmap {
    val currentAspect = bitmap.width.toFloat() / bitmap.height.toFloat()
    return if (Math.abs(currentAspect - aspectRatio) < 0.01f) {
        bitmap
    } else {
        val targetWidth: Int
        val targetHeight: Int
        if (currentAspect > aspectRatio) {
            targetHeight = bitmap.height
            targetWidth = (bitmap.height * aspectRatio).toInt()
        } else {
            targetWidth = bitmap.width
            targetHeight = (bitmap.width / aspectRatio).toInt()
        }
        val x = (bitmap.width - targetWidth) / 2
        val y = (bitmap.height - targetHeight) / 2
        Bitmap.createBitmap(bitmap, x, y, targetWidth, targetHeight)
    }
}

private fun saveBitmapToGallery(context: Context, bitmap: Bitmap, onSaved: () -> Unit) {
    val name = SimpleDateFormat("yyyy-MM-dd-HH-mm-ss-SSS", Locale.US).format(Date())
    val contentValues = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, name)
        put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
        if (Build.VERSION.SDK_INT > Build.VERSION_CODES.P) {
            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/WithCam")
        }
    }
    val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, contentValues)
    if (uri != null) {
        val outputStream: OutputStream? = context.contentResolver.openOutputStream(uri)
        outputStream?.use { bitmap.compress(Bitmap.CompressFormat.JPEG, 100, it) }
        (context as? ComponentActivity)?.runOnUiThread { onSaved() }
    }
}
