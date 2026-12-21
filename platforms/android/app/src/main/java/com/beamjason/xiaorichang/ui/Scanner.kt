package com.beamjason.xiaorichang.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.beamjason.xiaorichang.net.WasherPhotoCodes
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

private const val MAX_QR_PHOTO_EDGE_PX = 2048

@Composable
fun BarcodeCamera(
    onFound:(String)->Unit,
    onClose:()->Unit,
    onError:(String)->Unit,
    onPickPhoto:(()->Unit)?=null,
    notice:String?=null,
    onDismissNotice:(()->Unit)?=null,
    prompt:String="对准 U净机身二维码"
) {
    val context=LocalContext.current;val owner=LocalLifecycleOwner.current
    val preview=remember(context){PreviewView(context)}
    val found by rememberUpdatedState(onFound);val error by rememberUpdatedState(onError)
    LaunchedEffect(notice) {
        if(!notice.isNullOrBlank() && onDismissNotice!=null) {
            kotlinx.coroutines.delay(3_500)
            onDismissNotice()
        }
    }
    DisposableEffect(preview,owner) {
        val executor=Executors.newSingleThreadExecutor();val active=AtomicBoolean(true);val delivered=AtomicBoolean(false)
        val scanner=BarcodeScanning.getClient(BarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build())
        val future=ProcessCameraProvider.getInstance(context);var bound:ProcessCameraProvider?=null
        val cameraPreview=Preview.Builder().build().also {it.setSurfaceProvider(preview.surfaceProvider)}
        val analysis=ImageAnalysis.Builder().setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
        future.addListener({if(active.get())try {
            val provider=future.get();bound=provider
            analysis.setAnalyzer(executor){proxy->analyze(proxy,active,delivered,{qr->ContextCompat.getMainExecutor(context).execute {if(active.get())found(qr)}},scanner)}
            provider.bindToLifecycle(owner,CameraSelector.DEFAULT_BACK_CAMERA,cameraPreview,analysis)
        }catch(_:Exception){error("无法打开相机，可以从相册选图或粘贴二维码链接")}},ContextCompat.getMainExecutor(context))
        onDispose {active.set(false);analysis.clearAnalyzer();bound?.unbind(cameraPreview,analysis);scanner.close();executor.shutdown()}
    }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView(factory={preview},modifier=Modifier.fillMaxSize())
        Column(
            Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(16.dp),
            verticalArrangement=Arrangement.spacedBy(10.dp),
            horizontalAlignment=Alignment.CenterHorizontally
        ) {
            Surface(color=Color.Black.copy(alpha=.65f),contentColor=Color.White,shape=MaterialTheme.shapes.medium) {
                Row(Modifier.padding(12.dp),verticalAlignment=Alignment.CenterVertically){Text(prompt,Modifier.weight(1f));TextButton(onClose){Text("返回",color=Color.White)}}
            }
            if(!notice.isNullOrBlank()) {
                Surface(color=Color.Black.copy(alpha=.82f),contentColor=Color.White,shape=RoundedCornerShape(12.dp)) {
                    Text(notice,Modifier.padding(horizontal=14.dp,vertical=10.dp),style=MaterialTheme.typography.bodyMedium)
                }
            }
        }
        if(onPickPhoto!=null) {
            Surface(
                onClick=onPickPhoto,
                modifier=Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom=28.dp),
                color=Color.Black.copy(alpha=.72f),
                contentColor=Color.White,
                shape=RoundedCornerShape(50)
            ) {
                Row(
                    Modifier.padding(horizontal=20.dp,vertical=12.dp),
                    verticalAlignment=Alignment.CenterVertically,
                    horizontalArrangement=Arrangement.spacedBy(8.dp)
                ) {
                    Icon(Icons.Outlined.PhotoLibrary,null,modifier=Modifier.size(18.dp))
                    Text("从相册选图")
                }
            }
        }
    }
}

/**
 * Decodes QR codes from a user-selected image [uri] using the bundled offline ML Kit model.
 * Downsamples oversized photos before inference to keep memory usage bounded.
 */
suspend fun scanQrCodesFromImage(context: Context, uri: Uri): WasherPhotoCodes {
    val rawValues = decodeRawQrValuesFromImage(context, uri)
    return WasherPhotoCodes.fromPayloads(rawValues)
}

/**
 * Decodes raw QR code strings from a user-selected image [uri] using the bundled offline ML Kit model.
 * Suitable for general QR scanning (e.g. cloud water meter codes) as well as washer QR codes.
 */
suspend fun scanSingleQrCodeFromImage(context: Context, uri: Uri): String {
    val distinct = decodeRawQrValuesFromImage(context, uri)
        .mapNotNull { it?.trim()?.takeIf(String::isNotBlank) }
        .distinct()
    return when (distinct.size) {
        0 -> error("这张照片里没有识别到二维码，请换一张清晰的二维码照片")
        1 -> distinct.single()
        else -> error("照片里包含多个二维码，请裁剪后只保留水表二维码重试")
    }
}

private suspend fun decodeRawQrValuesFromImage(context: Context, uri: Uri): List<String?> = withContext(Dispatchers.IO) {
    val appContext = context.applicationContext
    var recycledBitmap: Bitmap? = null
    val image = try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        appContext.contentResolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, bounds)
        } ?: error("无法读取所选照片，请换一张重试")
        val maxEdge = maxOf(bounds.outWidth, bounds.outHeight)
        if (maxEdge > MAX_QR_PHOTO_EDGE_PX) {
            var sample = 1
            while (maxEdge / sample > MAX_QR_PHOTO_EDGE_PX) sample *= 2
            val decoded = appContext.contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, BitmapFactory.Options().apply { inSampleSize = sample })
            } ?: error("无法读取所选照片，请换一张重试")
            recycledBitmap = decoded
            InputImage.fromBitmap(decoded, 0)
        } else {
            InputImage.fromFilePath(appContext, uri)
        }
    } catch (e: CancellationException) {
        recycledBitmap?.recycle()
        throw e
    } catch (e: Exception) {
        recycledBitmap?.recycle()
        throw IllegalStateException("无法读取所选照片，请换一张重试", e)
    }

    val scanner = BarcodeScanning.getClient(
        BarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build()
    )
    val released = AtomicBoolean(false)
    fun releaseResources() {
        if (released.compareAndSet(false, true)) {
            runCatching { scanner.close() }
            runCatching { recycledBitmap?.recycle() }
        }
    }
    var handedToTask = false
    try {
        val barcodes = suspendCancellableCoroutine<List<Barcode>> { cont ->
            val task = scanner.process(image)
            handedToTask = true
            task.addOnSuccessListener { rows -> if (cont.isActive) cont.resume(rows) }
                .addOnFailureListener { err -> if (cont.isActive) cont.resumeWithException(err) }
                .addOnCanceledListener { if (cont.isActive) cont.cancel() }
                .addOnCompleteListener { releaseResources() }
        }
        barcodes.map { it.rawValue }
    } finally {
        if (!handedToTask) releaseResources()
    }
}

@androidx.annotation.OptIn(ExperimentalGetImage::class)
private fun analyze(proxy:ImageProxy,active:AtomicBoolean,delivered:AtomicBoolean,found:(String)->Unit,scanner:com.google.mlkit.vision.barcode.BarcodeScanner) {
    val image=proxy.image
    if(!active.get() || delivered.get() || image==null){proxy.close();return}
    scanner.process(InputImage.fromMediaImage(image,proxy.imageInfo.rotationDegrees)).addOnSuccessListener {rows->
        rows.firstOrNull{!it.rawValue.isNullOrBlank()}?.rawValue?.let{if(active.get() && delivered.compareAndSet(false,true))found(it)}
    }.addOnCompleteListener{proxy.close()}
}
