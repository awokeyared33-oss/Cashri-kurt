package com.example.ui.sync

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.ImageReader
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import android.view.TextureView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import com.example.R
import com.example.ui.components.KJPrimaryButton
import com.example.ui.components.KJSecondaryButton
import com.example.ui.theme.KJColors
import com.example.ui.theme.KJCornerRadius
import com.example.ui.theme.KJSpacing
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import java.util.EnumMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Lightweight native QR scanner dialog using pure-Java ZXing (`zxing-core`):
 * - Live Camera2 preview + YUV_420_888 frame decoding (no CameraX / ML Kit native `.so` bloat)
 * - Runtime CAMERA permission handling with graceful fallback
 * - Zero-permission Android Photo Picker (`PickVisualMedia`) to scan QR screenshots
 */
@Composable
fun OwnerQrScannerDialog(
  onQrDecoded: (String) -> Unit,
  onDismiss: () -> Unit,
) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val delivered = remember { AtomicBoolean(false) }

  var hasCameraPermission by remember {
    mutableStateOf(
      ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
        PackageManager.PERMISSION_GRANTED,
    )
  }
  var permissionRequested by remember { mutableStateOf(false) }
  var scanError by remember { mutableStateOf<String?>(null) }

  val invalidImageMsg = stringResource(R.string.sync_qr_image_not_found)

  val permissionLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.RequestPermission(),
  ) { granted ->
    hasCameraPermission = granted
    permissionRequested = true
  }

  val photoPickerLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.PickVisualMedia(),
  ) { uri: Uri? ->
    if (uri == null) return@rememberLauncherForActivityResult
    scope.launch {
      val decoded = withContext(Dispatchers.Default) {
        decodeQrFromUri(context, uri)
      }
      if (!decoded.isNullOrBlank()) {
        if (delivered.compareAndSet(false, true)) {
          onQrDecoded(decoded)
        }
      } else {
        scanError = invalidImageMsg
      }
    }
  }

  LaunchedEffect(Unit) {
    if (!hasCameraPermission && !permissionRequested) {
      permissionRequested = true
      permissionLauncher.launch(Manifest.permission.CAMERA)
    }
  }

  Dialog(
    onDismissRequest = onDismiss,
    properties = DialogProperties(usePlatformDefaultWidth = false),
  ) {
    Surface(
      modifier = Modifier
        .fillMaxWidth()
        .padding(KJSpacing.Lg)
        .testTag("sync_qr_scanner_dialog"),
      shape = RoundedCornerShape(KJCornerRadius.Card),
      color = KJColors.White,
      shadowElevation = 8.dp,
    ) {
      Column(
        modifier = Modifier.padding(KJSpacing.Lg),
        verticalArrangement = Arrangement.spacedBy(KJSpacing.Md),
      ) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.SpaceBetween,
        ) {
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(KJSpacing.Sm),
          ) {
            Icon(
              imageVector = Icons.Rounded.QrCodeScanner,
              contentDescription = null,
              tint = KJColors.PrimaryBlue,
              modifier = Modifier.size(22.dp),
            )
            Text(
              text = stringResource(R.string.sync_qr_scanner_title),
              style = MaterialTheme.typography.titleMedium.copy(
                color = KJColors.DeepNavy,
                fontWeight = FontWeight.SemiBold,
              ),
            )
          }
          IconButton(
            onClick = onDismiss,
            modifier = Modifier.testTag("sync_qr_scanner_close"),
          ) {
            Icon(
              imageVector = Icons.Rounded.Close,
              contentDescription = stringResource(R.string.action_cancel),
              tint = KJColors.SecondaryText,
            )
          }
        }

        if (hasCameraPermission) {
          Box(
            modifier = Modifier
              .fillMaxWidth()
              .height(260.dp)
              .clip(RoundedCornerShape(KJCornerRadius.Button))
              .background(KJColors.DeepNavy)
              .border(2.dp, KJColors.PrimaryBlue, RoundedCornerShape(KJCornerRadius.Button)),
            contentAlignment = Alignment.Center,
          ) {
            Camera2QrPreview(
              onDecoded = { value ->
                if (delivered.compareAndSet(false, true)) {
                  onQrDecoded(value)
                }
              },
              onCameraError = { msg -> scanError = msg },
              modifier = Modifier
                .fillMaxWidth()
                .height(260.dp),
            )
          }
          Text(
            text = stringResource(R.string.sync_qr_scanner_hint),
            style = MaterialTheme.typography.bodySmall.copy(color = KJColors.SecondaryText),
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
          )
        } else {
          Column(
            modifier = Modifier
              .fillMaxWidth()
              .clip(RoundedCornerShape(KJCornerRadius.Button))
              .background(KJColors.Background)
              .border(1.dp, KJColors.Border, RoundedCornerShape(KJCornerRadius.Button))
              .padding(KJSpacing.Lg),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(KJSpacing.Sm),
          ) {
            Icon(
              imageVector = Icons.Rounded.CameraAlt,
              contentDescription = null,
              tint = KJColors.SecondaryBlue,
              modifier = Modifier.size(32.dp),
            )
            Text(
              text = stringResource(R.string.sync_qr_camera_permission_rationale),
              style = MaterialTheme.typography.bodySmall.copy(color = KJColors.MainText),
              textAlign = TextAlign.Center,
            )
            KJPrimaryButton(
              text = stringResource(R.string.sync_qr_grant_camera),
              onClick = { permissionLauncher.launch(Manifest.permission.CAMERA) },
              modifier = Modifier.testTag("sync_qr_grant_camera_button"),
            )
          }
        }

        if (!scanError.isNullOrBlank()) {
          Text(
            text = scanError.orEmpty(),
            style = MaterialTheme.typography.bodySmall.copy(color = KJColors.Danger),
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
          )
        }

        Spacer(modifier = Modifier.height(2.dp))
        KJSecondaryButton(
          text = stringResource(R.string.sync_qr_pick_from_gallery),
          onClick = {
            scanError = null
            photoPickerLauncher.launch(
              PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
            )
          },
          leadingIcon = Icons.Rounded.PhotoLibrary,
          modifier = Modifier.testTag("sync_qr_pick_image_button"),
        )
      }
    }
  }
}

@SuppressLint("MissingPermission")
@Composable
private fun Camera2QrPreview(
  onDecoded: (String) -> Unit,
  onCameraError: (String) -> Unit,
  modifier: Modifier = Modifier,
) {
  val context = LocalContext.current
  val reader = remember { createQrReader() }
  val isDecoding = remember { AtomicBoolean(false) }

  val holder = remember {
    object {
      var thread: HandlerThread? = null
      var handler: Handler? = null
      var camera: CameraDevice? = null
      var session: CameraCaptureSession? = null
      var imageReader: ImageReader? = null

      fun closeAll() {
        runCatching { session?.close() }
        session = null
        runCatching { camera?.close() }
        camera = null
        runCatching { imageReader?.close() }
        imageReader = null
        runCatching { thread?.quitSafely() }
        thread = null
        handler = null
      }
    }
  }

  DisposableEffect(Unit) {
    val ht = HandlerThread("kj_qr_scanner").also { it.start() }
    holder.thread = ht
    holder.handler = Handler(ht.looper)
    onDispose {
      holder.closeAll()
    }
  }

  AndroidView(
    modifier = modifier,
    factory = { ctx ->
      TextureView(ctx).apply {
        surfaceTextureListener = object : TextureView.SurfaceTextureListener {
          override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
            val bgHandler = holder.handler ?: return
            try {
              val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
              val cameraId = manager.cameraIdList.firstOrNull { id ->
                val chars = manager.getCameraCharacteristics(id)
                chars.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
              } ?: manager.cameraIdList.firstOrNull()

              if (cameraId == null) {
                onCameraError("No camera available on this device.")
                return
              }

              val imgReader = ImageReader.newInstance(640, 480, ImageFormat.YUV_420_888, 2)
              holder.imageReader = imgReader
              imgReader.setOnImageAvailableListener({ ir ->
                val img = ir.acquireLatestImage() ?: return@setOnImageAvailableListener
                try {
                  if (isDecoding.compareAndSet(false, true)) {
                    val plane = img.planes.firstOrNull()
                    if (plane != null) {
                      val bytes = extractLuminancePlane(plane.buffer, img.width, img.height, plane.rowStride, plane.pixelStride)
                      val source = PlanarYUVLuminanceSource(
                        bytes,
                        img.width,
                        img.height,
                        0,
                        0,
                        img.width,
                        img.height,
                        false,
                      )
                      val bitmap = BinaryBitmap(HybridBinarizer(source))
                      val result = try {
                        reader.decodeWithState(bitmap)
                      } catch (_: Exception) {
                        null
                      } finally {
                        reader.reset()
                      }
                      val text = result?.text?.trim()
                      if (!text.isNullOrEmpty()) {
                        Handler(ctx.mainLooper).post { onDecoded(text) }
                      }
                    }
                  }
                } finally {
                  isDecoding.set(false)
                  img.close()
                }
              }, bgHandler)

              manager.openCamera(
                cameraId,
                object : CameraDevice.StateCallback() {
                  override fun onOpened(camera: CameraDevice) {
                    holder.camera = camera
                    surface.setDefaultBufferSize(640, 480)
                    val previewSurface = Surface(surface)
                    val targets = listOf(previewSurface, imgReader.surface)
                    runCatching {
                      @Suppress("DEPRECATION")
                      camera.createCaptureSession(
                        targets,
                        object : CameraCaptureSession.StateCallback() {
                          override fun onConfigured(session: CameraCaptureSession) {
                            holder.session = session
                            val req = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                              addTarget(previewSurface)
                              addTarget(imgReader.surface)
                              set(
                                CaptureRequest.CONTROL_AF_MODE,
                                CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE,
                              )
                            }
                            runCatching { session.setRepeatingRequest(req.build(), null, bgHandler) }
                          }

                          override fun onConfigureFailed(session: CameraCaptureSession) {
                            Handler(ctx.mainLooper).post {
                              onCameraError("Unable to start camera preview for QR scanning.")
                            }
                          }
                        },
                        bgHandler,
                      )
                    }.onFailure {
                      Handler(ctx.mainLooper).post {
                        onCameraError("Camera preview failed. Try selecting a QR screenshot.")
                      }
                    }
                  }

                  override fun onDisconnected(camera: CameraDevice) {
                    camera.close()
                  }

                  override fun onError(camera: CameraDevice, error: Int) {
                    camera.close()
                    Handler(ctx.mainLooper).post {
                      onCameraError("Camera error ($error). Try selecting a QR screenshot.")
                    }
                  }
                },
                bgHandler,
              )
            } catch (_: SecurityException) {
              onCameraError("Camera permission is required to scan QR codes.")
            } catch (_: Exception) {
              onCameraError("Unable to open camera. Select a QR image or enter details manually.")
            }
          }

          override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) = Unit
          override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
            holder.closeAll()
            return true
          }
          override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit
        }
      }
    },
  )
}

private fun createQrReader(): MultiFormatReader = MultiFormatReader().apply {
  setHints(
    EnumMap<DecodeHintType, Any>(DecodeHintType::class.java).apply {
      put(DecodeHintType.POSSIBLE_FORMATS, listOf(BarcodeFormat.QR_CODE))
      put(DecodeHintType.TRY_HARDER, true)
    },
  )
}

private fun decodeQrFromUri(context: Context, uri: Uri): String? = runCatching {
  val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
  context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
  var sampleSize = 1
  while (bounds.outWidth / sampleSize > 1280 || bounds.outHeight / sampleSize > 1280) {
    sampleSize *= 2
  }
  val opts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
  val bitmap: Bitmap = context.contentResolver.openInputStream(uri)?.use {
    BitmapFactory.decodeStream(it, null, opts)
  } ?: return@runCatching null
  try {
    val width = bitmap.width
    val height = bitmap.height
    val pixels = IntArray(width * height)
    bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
    val source = RGBLuminanceSource(width, height, pixels)
    val binary = BinaryBitmap(HybridBinarizer(source))
    createQrReader().decode(binary).text?.trim()
  } finally {
    bitmap.recycle()
  }
}.getOrNull()

internal fun extractLuminancePlane(
  buffer: java.nio.ByteBuffer,
  width: Int,
  height: Int,
  rowStride: Int,
  pixelStride: Int,
): ByteArray {
  val dup = buffer.duplicate()
  dup.rewind()
  if (rowStride == width && pixelStride == 1 && dup.remaining() >= width * height) {
    return ByteArray(width * height).also { dup.get(it) }
  }
  val out = ByteArray(width * height)
  val rowBuf = ByteArray(rowStride.coerceAtLeast(width))
  for (row in 0 until height) {
    val rowOffset = row * rowStride
    if (rowOffset >= dup.limit()) break
    dup.position(rowOffset)
    val toRead = minOf(rowBuf.size, dup.remaining())
    dup.get(rowBuf, 0, toRead)
    val destOffset = row * width
    if (pixelStride == 1) {
      val copyLen = minOf(width, toRead)
      System.arraycopy(rowBuf, 0, out, destOffset, copyLen)
    } else {
      for (col in 0 until width) {
        val srcIdx = col * pixelStride
        if (srcIdx >= toRead) break
        out[destOffset + col] = rowBuf[srcIdx]
      }
    }
  }
  return out
}

