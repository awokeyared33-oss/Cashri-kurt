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

  val resources = remember { QrScannerResources() }
  val luminanceBuffer = remember { QrLuminanceBuffer() }

  DisposableEffect(Unit) {
    val ht = HandlerThread("kj_qr_scanner").also { it.start() }
    val bgHandler = Handler(ht.looper)
    resources.setThread(
      handler = bgHandler,
      quitAction = { ht.quitSafely() },
    )
    onDispose {
      resources.closeAll()
    }
  }

  AndroidView(
    modifier = modifier,
    factory = { ctx ->
      TextureView(ctx).apply {
        surfaceTextureListener = object : TextureView.SurfaceTextureListener {
          override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
            val bgHandler = resources.handler ?: return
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
              resources.setImageReader { imgReader.close() }
              imgReader.setOnImageAvailableListener({ ir ->
                if (resources.isDisposed) return@setOnImageAvailableListener
                val img = try {
                  ir.acquireLatestImage()
                } catch (_: Exception) {
                  null
                } ?: return@setOnImageAvailableListener
                try {
                  if (resources.isDisposed || !resources.hasActiveCamera) return@setOnImageAvailableListener
                  if (isDecoding.compareAndSet(false, true)) {
                    val plane = img.planes.firstOrNull()
                    if (plane != null && img.width > 0 && img.height > 0) {
                      val bytes = extractLuminancePlaneInto(
                        buffer = plane.buffer,
                        width = img.width,
                        height = img.height,
                        rowStride = plane.rowStride,
                        pixelStride = plane.pixelStride,
                        scratch = luminanceBuffer,
                      )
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
                      if (!text.isNullOrEmpty() && !resources.isDisposed) {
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
                    if (resources.isDisposed) {
                      runCatching { camera.close() }
                      return
                    }
                    resources.setCamera { camera.close() }
                    surface.setDefaultBufferSize(640, 480)
                    val previewSurface = try {
                      Surface(surface)
                    } catch (_: Exception) {
                      resources.closeAll()
                      Handler(ctx.mainLooper).post {
                        onCameraError("Unable to initialize camera preview surface.")
                      }
                      return
                    }
                    resources.setPreviewSurface { previewSurface.release() }
                    val targets = listOf(previewSurface, imgReader.surface)
                    runCatching {
                      @Suppress("DEPRECATION")
                      camera.createCaptureSession(
                        targets,
                        object : CameraCaptureSession.StateCallback() {
                          override fun onConfigured(session: CameraCaptureSession) {
                            if (resources.isDisposed) {
                              runCatching { session.close() }
                              return
                            }
                            resources.setSession { session.close() }
                            runCatching {
                              val req = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                                addTarget(previewSurface)
                                addTarget(imgReader.surface)
                                set(
                                  CaptureRequest.CONTROL_AF_MODE,
                                  CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE,
                                )
                              }
                              session.setRepeatingRequest(req.build(), null, bgHandler)
                            }.onFailure {
                              resources.closeAll()
                              Handler(ctx.mainLooper).post {
                                onCameraError("Unable to start camera preview for QR scanning.")
                              }
                            }
                          }

                          override fun onConfigureFailed(session: CameraCaptureSession) {
                            resources.closeAll()
                            Handler(ctx.mainLooper).post {
                              onCameraError("Unable to start camera preview for QR scanning.")
                            }
                          }
                        },
                        bgHandler,
                      )
                    }.onFailure {
                      resources.closeAll()
                      Handler(ctx.mainLooper).post {
                        onCameraError("Camera preview failed. Try selecting a QR screenshot.")
                      }
                    }
                  }

                  override fun onDisconnected(camera: CameraDevice) {
                    runCatching { camera.close() }
                    resources.closeAll()
                  }

                  override fun onError(camera: CameraDevice, error: Int) {
                    runCatching { camera.close() }
                    resources.closeAll()
                    Handler(ctx.mainLooper).post {
                      onCameraError("Camera error ($error). Try selecting a QR screenshot.")
                    }
                  }
                },
                bgHandler,
              )
            } catch (_: SecurityException) {
              resources.closeAll()
              onCameraError("Camera permission is required to scan QR codes.")
            } catch (_: Exception) {
              resources.closeAll()
              onCameraError("Unable to open camera. Select a QR image or enter details manually.")
            }
          }

          override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) = Unit
          override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
            resources.closeAll()
            return true
          }
          override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit
        }
      }
    },
  )
}

/**
 * Deterministic, idempotent lifecycle tracker for Camera2 QR scanner resources.
 * Ensures preview [Surface], capture session, camera device, [ImageReader], and background
 * [HandlerThread] are always closed on disposal, cancellation, disconnect, or error.
 */
internal class QrScannerResources {
  @Volatile
  var handler: Handler? = null
    private set

  @Volatile
  var isDisposed: Boolean = false
    private set

  @Volatile
  var hasActiveCamera: Boolean = false
    private set

  private var closeSession: (() -> Unit)? = null
  private var closeCamera: (() -> Unit)? = null
  private var releasePreviewSurface: (() -> Unit)? = null
  private var closeImageReader: (() -> Unit)? = null
  private var quitThread: (() -> Unit)? = null

  @Synchronized
  fun setThread(handler: Handler?, quitAction: () -> Unit) {
    if (isDisposed) {
      runCatching { quitAction() }
      return
    }
    this.handler = handler
    this.quitThread = quitAction
  }

  @Synchronized
  fun setImageReader(closeAction: () -> Unit) {
    val previous = closeImageReader
    if (isDisposed) {
      runCatching { closeAction() }
      return
    }
    closeImageReader = closeAction
    if (previous != null) runCatching { previous() }
  }

  @Synchronized
  fun setCamera(closeAction: () -> Unit) {
    val previous = closeCamera
    if (isDisposed) {
      runCatching { closeAction() }
      return
    }
    closeCamera = closeAction
    hasActiveCamera = true
    if (previous != null) runCatching { previous() }
  }

  @Synchronized
  fun setPreviewSurface(releaseAction: () -> Unit) {
    val previous = releasePreviewSurface
    if (isDisposed) {
      runCatching { releaseAction() }
      return
    }
    releasePreviewSurface = releaseAction
    if (previous != null) runCatching { previous() }
  }

  @Synchronized
  fun setSession(closeAction: () -> Unit) {
    val previous = closeSession
    if (isDisposed) {
      runCatching { closeAction() }
      return
    }
    closeSession = closeAction
    if (previous != null) runCatching { previous() }
  }

  @Synchronized
  fun closeAll() {
    isDisposed = true
    hasActiveCamera = false
    val session = closeSession.also { closeSession = null }
    val camera = closeCamera.also { closeCamera = null }
    val surface = releasePreviewSurface.also { releasePreviewSurface = null }
    val reader = closeImageReader.also { closeImageReader = null }
    val thread = quitThread.also {
      quitThread = null
      handler = null
    }
    session?.let { runCatching { it() } }
    camera?.let { runCatching { it() } }
    surface?.let { runCatching { it() } }
    reader?.let { runCatching { it() } }
    thread?.let { runCatching { it() } }
  }
}

/**
 * Reusable scratch buffers for YUV_420_888 luminance plane extraction to avoid ~300 KB
 * per-frame allocations on low-RAM Android POS devices.
 */
internal class QrLuminanceBuffer {
  var luminance: ByteArray = ByteArray(0)
    private set
  var rowScratch: ByteArray = ByteArray(0)
    private set

  fun ensureLuminance(size: Int): ByteArray {
    if (luminance.size != size) {
      luminance = ByteArray(size)
    }
    return luminance
  }

  fun ensureRowScratch(minSize: Int): ByteArray {
    if (rowScratch.size < minSize) {
      rowScratch = ByteArray(minSize)
    }
    return rowScratch
  }
}

internal const val MAX_QR_SOURCE_DIMENSION = 16_384
internal const val MAX_QR_DECODE_DIMENSION = 1_280

/**
 * Validates image bounds and computes a power-of-two `inSampleSize`.
 * Returns `null` for malformed (`<= 0`) or excessively large (`> [maxSourceDimension]`) dimensions.
 */
internal fun computeQrSampleSize(
  width: Int,
  height: Int,
  maxDimension: Int = MAX_QR_DECODE_DIMENSION,
  maxSourceDimension: Int = MAX_QR_SOURCE_DIMENSION,
): Int? {
  if (width <= 0 || height <= 0) return null
  if (width > maxSourceDimension || height > maxSourceDimension) return null
  var sampleSize = 1
  while (width / sampleSize > maxDimension || height / sampleSize > maxDimension) {
    sampleSize *= 2
    if (sampleSize <= 0) return null
  }
  return sampleSize
}

private fun createQrReader(): MultiFormatReader = MultiFormatReader().apply {
  setHints(
    EnumMap<DecodeHintType, Any>(DecodeHintType::class.java).apply {
      put(DecodeHintType.POSSIBLE_FORMATS, listOf(BarcodeFormat.QR_CODE))
      put(DecodeHintType.TRY_HARDER, true)
    },
  )
}

private fun decodeQrFromUri(context: Context, uri: Uri): String? {
  var bitmap: Bitmap? = null
  return try {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
    val sampleSize = computeQrSampleSize(bounds.outWidth, bounds.outHeight) ?: return null
    val opts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
    val decoded = context.contentResolver.openInputStream(uri)?.use {
      BitmapFactory.decodeStream(it, null, opts)
    } ?: return null
    bitmap = decoded
    val width = decoded.width
    val height = decoded.height
    if (width <= 0 || height <= 0 || width.toLong() * height.toLong() > 4_000_000L) {
      return null
    }
    val pixels = IntArray(width * height)
    decoded.getPixels(pixels, 0, width, 0, 0, width, height)
    val source = RGBLuminanceSource(width, height, pixels)
    val binary = BinaryBitmap(HybridBinarizer(source))
    createQrReader().decode(binary).text?.trim()
  } catch (_: OutOfMemoryError) {
    null
  } catch (_: Exception) {
    null
  } finally {
    bitmap?.let { if (!it.isRecycled) it.recycle() }
  }
}

internal fun extractLuminancePlaneInto(
  buffer: java.nio.ByteBuffer,
  width: Int,
  height: Int,
  rowStride: Int,
  pixelStride: Int,
  scratch: QrLuminanceBuffer,
): ByteArray {
  val totalPixels = width * height
  val out = scratch.ensureLuminance(totalPixels)
  val dup = buffer.duplicate()
  dup.rewind()
  if (rowStride == width && pixelStride == 1 && dup.remaining() >= totalPixels) {
    dup.get(out, 0, totalPixels)
    return out
  }
  val rowBuf = scratch.ensureRowScratch(rowStride.coerceAtLeast(width))
  for (row in 0 until height) {
    val rowOffset = row * rowStride
    if (rowOffset >= dup.limit()) break
    dup.position(rowOffset)
    val toRead = minOf(rowStride.coerceAtLeast(width), dup.remaining())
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

internal fun extractLuminancePlane(
  buffer: java.nio.ByteBuffer,
  width: Int,
  height: Int,
  rowStride: Int,
  pixelStride: Int,
): ByteArray = extractLuminancePlaneInto(
  buffer = buffer,
  width = width,
  height = height,
  rowStride = rowStride,
  pixelStride = pixelStride,
  scratch = QrLuminanceBuffer(),
)

