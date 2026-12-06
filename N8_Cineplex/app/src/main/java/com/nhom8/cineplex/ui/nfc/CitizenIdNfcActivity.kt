package com.nhom8.cineplex.ui.nfc

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.nfc.NfcAdapter
import android.nfc.Tag
import android.nfc.tech.IsoDep
import android.os.Bundle
import android.provider.Settings
import android.util.Base64
import android.view.Gravity
import android.view.Surface
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.camera.core.CameraSelector
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.exifinterface.media.ExifInterface
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import com.google.android.gms.tasks.Task
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.Face
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetector
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.nhom8.cineplex.data.ApiFailure
import com.nhom8.cineplex.data.CccdSessionClient
import com.nhom8.cineplex.data.CitizenIdAge
import com.nhom8.cineplex.data.displayCalendarDate
import com.nhom8.cineplex.data.vietnamDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import net.sf.scuba.smartcards.IsoDepCardService
import org.jmrtd.BACKey
import org.jmrtd.PACEKeySpec
import org.jmrtd.PassportService
import org.jmrtd.lds.CardAccessFile
import org.jmrtd.lds.PACEInfo
import org.jmrtd.lds.icao.DG15File
import org.jmrtd.lds.icao.DG1File
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

class CitizenIdNfcActivity : ComponentActivity() {
    private enum class Step { FRONT, BACK, NFC, FACE, DONE }
    private enum class LivenessPhase { CHALLENGE_1, CHALLENGE_2, NEUTRAL_SELFIE, VERIFYING }

    private val ink = Color.rgb(30, 41, 59)
    private val muted = Color.rgb(71, 85, 105)
    private val blue = Color.rgb(30, 64, 175)
    private val pale = Color.rgb(239, 246, 255)
    private val redText = Color.rgb(185, 28, 28)
    private val redBorder = Color.rgb(220, 38, 38)
    private val redBg = Color.rgb(254, 242, 242)
    private val greenText = Color.rgb(21, 128, 61)
    private val greenBg = Color.rgb(240, 253, 244)

    private val cameraExecutor by lazy { ContextCompat.getMainExecutor(this) }
    private val analysisExecutor by lazy { Executors.newSingleThreadExecutor() }
    private lateinit var purpose: String
    private lateinit var sessionClient: CccdSessionClient

    private var adapter: NfcAdapter? = null
    private var step = Step.FRONT
    private var sessionId: String? = null
    private var chipChallengeBytes: ByteArray? = null
    private var livenessChallenges: List<String> = listOf("TURN_LEFT", "BLINK")

    private var pendingPhoto: File? = null
    private var reviewImage: Bitmap? = null
    private var busy = false
    private var requestedPermission = false

    private var frontCard: FrontCardData? = null
    private var frontFaceCropBase64: String? = null
    private var backCard: BackCardData? = null
    private var bacKey: BACKey? = null

    private var verifiedToken: String? = null
    private var verifiedBirthDateIso: String? = null
    private var verifiedAge: Int? = null

    private var errorBannerMessage: String? = null
    private var fatalCardError: Boolean = false

    private var scanGeneration = 0
    private var screenGeneration = 0
    private var scanning = false

    private var cameraProvider: ProcessCameraProvider? = null
    private var imageCapture: ImageCapture? = null
    private var liveFaceDetector: FaceDetector? = null
    private var livenessPhase = LivenessPhase.CHALLENGE_1
    private var livenessHoldFrames = 0
    private var blinkSawOpen = false
    private var blinkSawClosed = false
    private var challengeFrameBase64: String? = null
    private var facePromptView: TextView? = null
    private val processingFrame = AtomicBoolean(false)

    private lateinit var status: TextView
    private lateinit var action: Button

    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (!isFinishing) render()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = true
            isAppearanceLightNavigationBars = true
        }
        purpose = intent.getStringExtra(EXTRA_PURPOSE)?.takeIf { it == PURPOSE_SIGNUP || it == PURPOSE_PROFILE_VERIFY }
            ?: PURPOSE_PROFILE_VERIFY
        sessionClient = CccdSessionClient(this, purpose)
        adapter = NfcAdapter.getDefaultAdapter(this)
        requestedPermission = savedInstanceState?.getBoolean("requested_camera") == true
        cleanupTempPhotos()
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = closeFlow()
        })
        render()
        if (adapter != null) {
            if (!hasCameraPermission() && !requestedPermission) {
                requestCamera()
            }
            initEkycSession()
        }
    }

    private fun cleanupTempPhotos() {
        cacheDir.listFiles { _, name -> name.startsWith("cineplex-card-") && name.endsWith(".jpg") }
            ?.forEach { it.delete() }
    }

    private fun initEkycSession() {
        if (sessionId != null || busy) return
        busy = true
        errorBannerMessage = null
        fatalCardError = false
        lifecycleScope.launch {
            try {
                val created = withContext(Dispatchers.IO) { sessionClient.createSession() }
                if (isFinishing || isDestroyed) return@launch
                sessionId = created.sessionId
                chipChallengeBytes = Base64.decode(created.chipChallenge, Base64.DEFAULT)
                livenessChallenges = created.livenessChallenges.ifEmpty { listOf("TURN_LEFT", "BLINK") }
                busy = false
                render()
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiFailure) {
                if (isFinishing || isDestroyed) return@launch
                busy = false
                errorBannerMessage = e.message
                render()
            } catch (_: Exception) {
                if (isFinishing || isDestroyed) return@launch
                busy = false
                errorBannerMessage = "Không khởi tạo được phiên xác thực CCCD. Hãy kiểm tra mạng rồi thử lại."
                render()
            }
        }
    }

    private fun resetEntireFlow() {
        stopReader()
        closeLiveFaceDetector()
        cameraProvider?.unbindAll()
        discardPhoto()
        clearSensitiveState()
        step = Step.FRONT
        errorBannerMessage = null
        fatalCardError = false
        busy = false
        render()
        initEkycSession()
    }

    private fun clearSensitiveState() {
        chipChallengeBytes?.fill(0)
        chipChallengeBytes = null
        sessionId = null
        frontCard = null
        frontFaceCropBase64 = null
        backCard = null
        bacKey = null
        challengeFrameBase64 = null
        livenessPhase = LivenessPhase.CHALLENGE_1
        livenessHoldFrames = 0
        blinkSawOpen = false
        blinkSawClosed = false
    }

    private fun requestCamera() {
        if (requestedPermission && !shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)) {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            return
        }
        requestedPermission = true
        permission.launch(Manifest.permission.CAMERA)
    }

    private fun hasCameraPermission() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    private fun closeFlow() {
        setResult(RESULT_CANCELED, Intent().putExtra(EXTRA_ERROR, "Đã hủy xác thực CCCD. Bạn có thể thử lại bất kỳ lúc nào."))
        finish()
    }

    private fun render() {
        val generation = ++screenGeneration
        cameraProvider?.unbindAll()
        imageCapture = null
        closeLiveFaceDetector()
        facePromptView = null

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(10), dp(16), dp(12))
            setBackgroundColor(Color.rgb(248, 250, 252))
        }

        val reviewing = reviewImage != null
        val side = if (step == Step.FRONT) "mặt trước" else "mặt sau"
        val title = when (step) {
            Step.DONE -> "Xác thực hoàn tất"
            Step.FACE -> "Quét khuôn mặt chính chủ"
            Step.NFC -> "Áp thẻ để quét chip NFC"
            Step.FRONT, Step.BACK -> if (reviewing) "Kiểm tra ảnh $side" else "Chụp $side thẻ CCCD"
        }

        // Single-row compact header (title + close button)
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(
            label(title, 19.5f, ink, bold = true).apply {
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            },
            LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(8) }
        )
        header.addView(
            button("Đóng", primary = false, ::closeFlow).apply {
                textSize = 13.5f
                minHeight = dp(36)
                minimumHeight = dp(36)
                setPadding(dp(14), dp(6), dp(14), dp(6))
            },
            LinearLayout.LayoutParams(-2, dp(36))
        )
        root.addView(header, LinearLayout.LayoutParams(-1, -2))

        // Compact 4-step progress indicator
        val progress = LinearLayout(this)
        val activeIdx = minOf(step.ordinal, 3)
        listOf("1. Trước", "2. Sau", "3. NFC", "4. Mặt").forEachIndexed { index, textLabel ->
            val done = step == Step.DONE || index < activeIdx
            val selected = step != Step.DONE && index == activeIdx
            val bg = when {
                selected -> blue
                done -> Color.rgb(22, 163, 74)
                else -> pale
            }
            val fg = if (selected || done) Color.WHITE else muted
            val chip = label(textLabel, 11.5f, fg, bold = selected || done).apply {
                gravity = Gravity.CENTER
                background = shape(bg, 8)
            }
            progress.addView(chip, LinearLayout.LayoutParams(0, dp(30), 1f).apply {
                if (index > 0) marginStart = dp(6)
            })
        }
        root.addView(progress, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })

        status = label("", 13.5f, muted)
        add(root, status, 8)

        errorBannerMessage?.let { msg ->
            val errBox = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), dp(8), dp(12), dp(8))
                background = shape(redBg, 10, redBorder)
            }
            errBox.addView(label("Không đạt yêu cầu", 13f, redText, bold = true))
            errBox.addView(label(msg, 12.5f, redText).apply {
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(2) }
            })
            add(root, errBox, 8)
        }

        // Flexible middle body + pinned bottom action footer so buttons are NEVER pushed off-screen
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        root.addView(body, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = dp(10) })

        val footer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        root.addView(footer, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })

        when {
            adapter == null -> {
                status.text = "Thiết bị này không có NFC. Hãy dùng điện thoại Android có NFC để xác thực CCCD."
                footer.addView(button("Bắt đầu quét NFC", true) {}.apply { isEnabled = false }, LinearLayout.LayoutParams(-1, dp(48)))
            }
            sessionId == null && step != Step.DONE -> {
                status.text = if (busy) "Đang kết nối máy chủ tạo phiên xác thực an toàn…"
                    else "Chưa kết nối được phiên xác thực CCCD."
                if (!busy) {
                    footer.addView(button("Thử kết nối lại", true, ::initEkycSession), LinearLayout.LayoutParams(-1, dp(48)))
                }
            }
            fatalCardError -> {
                status.text = "Thẻ CCCD này không thể tiếp tục xác thực cho tài khoản hiện tại."
                footer.addView(
                    actionRow(
                        secondary = button("Đóng", false, ::closeFlow),
                        primary = button("Quét thẻ khác", true, ::resetEntireFlow),
                    ),
                    LinearLayout.LayoutParams(-1, -2)
                )
            }
            step == Step.DONE -> showDone(body, footer)
            step == Step.NFC -> showNfc(body, footer)
            !hasCameraPermission() -> {
                status.text = "Cần cấp quyền camera để chụp hai mặt thẻ và xác thực khuôn mặt."
                footer.addView(button("Cho phép camera", true, ::requestCamera), LinearLayout.LayoutParams(-1, dp(48)))
            }
            step == Step.FACE -> showFaceStep(body, footer, generation)
            else -> showPhotoStep(body, footer, side, generation)
        }

        val container = FrameLayout(this).apply {
            setBackgroundColor(Color.rgb(248, 250, 252))
            addView(root, FrameLayout.LayoutParams(-1, -1))
            ViewCompat.setOnApplyWindowInsetsListener(this) { view, insets ->
                val safe = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
                view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
                insets
            }
            ViewCompat.requestApplyInsets(this)
        }
        setContentView(container)
    }

    private fun actionRow(secondary: Button?, primary: Button?): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            if (secondary != null && primary != null) {
                addView(secondary, LinearLayout.LayoutParams(0, dp(48), 0.42f).apply { marginEnd = dp(8) })
                addView(primary, LinearLayout.LayoutParams(0, dp(48), 0.58f))
            } else if (primary != null) {
                addView(primary, LinearLayout.LayoutParams(-1, dp(48)))
            } else if (secondary != null) {
                addView(secondary, LinearLayout.LayoutParams(-1, dp(48)))
            }
        }
    }

    private fun showPhotoStep(body: LinearLayout, footer: LinearLayout, side: String, generation: Int) {
        val frame = FrameLayout(this).apply {
            background = shape(ink, 16)
            clipToOutline = true
        }
        val image = reviewImage
        var secondaryBtn: Button? = null
        if (image == null) {
            status.text = if (step == Step.FRONT) {
                "Đặt thẳng MẶT TRƯỚC thẻ CCCD vào khung trắng, đủ sáng và tránh lóa đèn."
            } else {
                "Lật sang MẶT SAU thẻ CCCD (có 3 dòng ký tự ở cạnh dưới) và canh thẳng vào khung."
            }
            val view = PreviewView(this).apply { implementationMode = PreviewView.ImplementationMode.COMPATIBLE }
            frame.addView(view, FrameLayout.LayoutParams(-1, -1))
            // Landscape ID-1 card aspect ratio (85.6 x 53.98 mm ~= 1.586:1) centered in preview
            val guideOverlay = View(this).apply {
                background = shape(Color.TRANSPARENT, 12, Color.WHITE)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            frame.addView(
                guideOverlay,
                FrameLayout.LayoutParams(dp(280), dp(176)).apply { gravity = Gravity.CENTER }
            )
            frame.post {
                val availW = (frame.width - dp(28)).coerceAtLeast(dp(180))
                val availH = (frame.height - dp(28)).coerceAtLeast(dp(120))
                val targetW = minOf(availW.toFloat(), availH * 1.586f).roundToInt()
                val targetH = (targetW / 1.586f).roundToInt()
                guideOverlay.layoutParams = FrameLayout.LayoutParams(targetW, targetH).apply {
                    gravity = Gravity.CENTER
                }
            }
            action = button("Chụp $side", true, ::captureSide).apply { isEnabled = false }
            if (step == Step.BACK) {
                secondaryBtn = button("Mặt trước", false) {
                    if (!busy) {
                        frontCard = null
                        frontFaceCropBase64 = null
                        errorBannerMessage = null
                        step = Step.FRONT
                        render()
                    }
                }
            }
            bindBackCamera(view, generation)
        } else {
            status.text = if (step == Step.FRONT) {
                "Kiểm tra ảnh mặt trước rõ chữ, rõ ảnh chân dung rồi bấm Tiếp tục."
            } else {
                "Kiểm tra đủ 3 dòng ký tự mặt sau rõ nét rồi bấm Kiểm tra & đối khớp."
            }
            frame.addView(ImageView(this).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                contentDescription = "Ảnh $side vừa chụp"
                setImageBitmap(image)
            }, FrameLayout.LayoutParams(-1, -1))
            action = button(
                if (step == Step.FRONT) "Tiếp tục" else "Kiểm tra & đối khớp",
                true,
                ::confirmPhoto
            ).apply { isEnabled = !busy }
            secondaryBtn = button("Chụp lại", false) {
                if (!busy) {
                    errorBannerMessage = null
                    discardPhoto()
                    render()
                }
            }
        }
        body.addView(frame, LinearLayout.LayoutParams(-1, 0, 1f))
        footer.addView(actionRow(secondary = secondaryBtn, primary = action), LinearLayout.LayoutParams(-1, -2))
        footer.addView(
            label("Ảnh chỉ kiểm tra tạm thời trên máy rồi xóa ngay.", 11.5f, muted).apply { gravity = Gravity.CENTER },
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) }
        )
    }

    private fun bindBackCamera(view: PreviewView, generation: Int) {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            if (generation != screenGeneration || isFinishing || isDestroyed) return@addListener
            try {
                val provider = future.get()
                cameraProvider = provider
                val preview = Preview.Builder().build().apply { setSurfaceProvider(view.surfaceProvider) }
                val capture = ImageCapture.Builder().setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY).build()
                provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, preview, capture)
                imageCapture = capture
                view.previewStreamState.observe(this) { stream ->
                    if (generation == screenGeneration && !busy) {
                        action.isEnabled = stream == PreviewView.StreamState.STREAMING
                    }
                }
            } catch (_: Exception) {
                status.text = "Không mở được camera sau. Hãy đóng màn hình này và thử lại."
            }
        }, cameraExecutor)
    }

    private fun captureSide() {
        val capture = imageCapture ?: return
        if (busy) return
        val file = try {
            File.createTempFile("cineplex-card-", ".jpg", cacheDir)
        } catch (_: Exception) {
            status.text = "Không tạo được tệp ảnh tạm. Hãy thử lại."
            return
        }
        pendingPhoto = file
        errorBannerMessage = null
        action.isEnabled = false
        busy = true
        status.text = "Đang chụp ảnh…"
        capture.targetRotation = window.decorView.display?.rotation ?: Surface.ROTATION_0
        capture.takePicture(
            ImageCapture.OutputFileOptions.Builder(file).build(),
            cameraExecutor,
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                    if (isDestroyed || isFinishing) { file.delete(); return }
                    busy = false
                    reviewImage = runCatching { decodeUprightBitmap(file, maxDimension = 1000) }.getOrNull()
                    if (reviewImage == null) captureFailed() else render()
                }

                override fun onError(exception: ImageCaptureException) {
                    file.delete()
                    if (!isDestroyed && !isFinishing) captureFailed()
                }
            }
        )
    }

    private fun decodeUprightBitmap(file: File, maxDimension: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sampleSize = 1
        while (max(bounds.outWidth / sampleSize, bounds.outHeight / sampleSize) > maxDimension * 2) {
            sampleSize *= 2
        }
        val bitmap = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sampleSize })
            ?: return null
        val exif = ExifInterface(file.path)
        val degrees = exif.rotationDegrees
        if (!exif.isFlipped && degrees == 0) return bitmap
        val transform = Matrix().apply {
            if (exif.isFlipped) postScale(-1f, 1f)
            postRotate(degrees.toFloat())
        }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, transform, true)
            .also { if (it !== bitmap) bitmap.recycle() }
    }

    private fun captureFailed() {
        busy = false
        discardPhoto()
        action.isEnabled = true
        errorBannerMessage = "Chưa chụp được ảnh. Hãy giữ điện thoại ổn định và thử lại."
        render()
    }

    private fun discardPhoto() {
        pendingPhoto?.delete()
        pendingPhoto = null
        reviewImage?.recycle()
        reviewImage = null
    }

    private fun confirmPhoto() {
        val file = pendingPhoto ?: return
        val currentSessionId = sessionId ?: return
        if (busy) return
        busy = true
        action.isEnabled = false
        errorBannerMessage = null
        status.text = if (step == Step.FRONT) {
            "Đang kiểm tra độ nét, ánh sáng và thông tin mặt trước CCCD…"
        } else {
            "Đang đọc MRZ, đối khớp 2 mặt thẻ và kiểm tra trạng thái thẻ…"
        }

        lifecycleScope.launch {
            var fullBitmap: Bitmap? = null
            try {
                fullBitmap = withContext(Dispatchers.Default) { decodeUprightBitmap(file, maxDimension = 1600) }
                val bmp = fullBitmap ?: throw ApiFailure("DECODE_ERROR", "Không đọc được ảnh vừa chụp. Vui lòng chụp lại.")

                // 1. Run quality metrics + ML Kit OCR / QR / Face Detection together so empty
                // corners/desks report "card not found" accurately rather than confusing blur text.
                val quality = withContext(Dispatchers.Default) { CardImageValidator.checkPhotoQuality(bmp) }
                val inputImage = InputImage.fromBitmap(bmp, 0)
                val (ocrText, qrRaw, faces) = runCardAnalyzers(inputImage)

                if (step == Step.FRONT) {
                    val frontRes = CardImageValidator.parseFrontCard(ocrText, qrRaw, faces.size, vietnamDate())
                    if (frontRes is ValidationResult.Rejected) {
                        val msg = if (frontRes.code == "NOT_VN_CCCD" && quality is ValidationResult.Rejected && quality.code != "LOW_RESOLUTION") {
                            "Không nhận diện được thẻ CCCD Việt Nam trong khung hình (hoặc ảnh bị mờ/tối/lóa). Hãy đặt thẳng mặt trước thẻ vào giữa khung trắng."
                        } else {
                            frontRes.message
                        }
                        rejectPhoto(msg)
                        return@launch
                    }
                    // Portrait quality matters on Step 1 for 1:1 matching with chip EF.DG2
                    if (quality is ValidationResult.Rejected) {
                        rejectPhoto(quality.message)
                        return@launch
                    }
                    val frontData = (frontRes as ValidationResult.Ok).value
                    val cropBytes = withContext(Dispatchers.Default) {
                        CardImageValidator.cropFaceToJpegBytes(bmp, faces.first().boundingBox)
                    }
                    frontCard = frontData
                    frontFaceCropBase64 = Base64.encodeToString(cropBytes, Base64.NO_WRAP)
                    cropBytes.fill(0)
                    busy = false
                    discardPhoto()
                    step = Step.BACK
                    render()
                } else {
                    val existingFront = frontCard ?: run {
                        rejectPhoto("Thiếu dữ liệu mặt trước. Hãy chụp lại từ Bước 1.")
                        step = Step.FRONT
                        render()
                        return@launch
                    }
                    val backRes = CardImageValidator.parseBackCard(
                        ocrText = ocrText,
                        qrRaw = qrRaw,
                        faceCount = faces.size,
                        todayVietnamIso = vietnamDate(),
                        frontHintId12 = existingFront.id12,
                    )
                    if (backRes is ValidationResult.Rejected) {
                        if (backRes.code == "CCCD_EXPIRED") {
                            fatalCardError = true
                            rejectPhoto(backRes.message)
                            return@launch
                        }
                        val msg = when {
                            backRes.code == "WRONG_SIDE_FRONT" -> backRes.message
                            backRes.code == "BACK_MRZ_NOT_FOUND" ->
                                "Không thấy mặt sau thẻ CCCD trong khung hình (không đọc được 3 dòng ký tự MRZ). Hãy đặt thẳng mặt sau thẻ vào khung trắng rồi chụp lại."
                            quality is ValidationResult.Rejected -> quality.message
                            else -> backRes.message
                        }
                        rejectPhoto(msg)
                        return@launch
                    }
                    val backData = (backRes as ValidationResult.Ok).value

                    // 3. Front <-> Back strict cross-matching
                    val matchRes = CardImageValidator.matchFrontAndBack(existingFront, backData)
                    if (matchRes is ValidationResult.Rejected) {
                        rejectPhoto(matchRes.message)
                        return@launch
                    }

                    // 4. Early server precheck: catch already-used / expired cards BEFORE NFC
                    val precheckRes = withContext(Dispatchers.IO) {
                        sessionClient.precheck(
                            sessionId = currentSessionId,
                            id12 = backData.id12,
                            birthDate = backData.birthDateIso,
                            expiryDate = backData.expiryDateIso,
                            sex = backData.sex,
                        )
                    }
                    if (isFinishing || isDestroyed) return@launch
                    chipChallengeBytes = Base64.decode(precheckRes.chipChallenge, Base64.DEFAULT)
                    livenessChallenges = precheckRes.livenessChallenges.ifEmpty { livenessChallenges }
                    backCard = backData
                    bacKey = BACKey(backData.doc9, backData.dob6, backData.expiry6)
                    busy = false
                    discardPhoto()
                    step = Step.NFC
                    render()
                    beginScan()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiFailure) {
                if (isFinishing || isDestroyed) return@launch
                if (e.code == "CCCD_ALREADY_USED" || e.code == "CCCD_EXPIRED") {
                    fatalCardError = true
                } else if (e.code == "CCCD_SESSION_EXPIRED" || e.code == "CCCD_SESSION_NOT_FOUND" || e.code == "CCCD_MAX_ATTEMPTS") {
                    sessionId = null
                }
                rejectPhoto(e.message)
            } catch (_: Exception) {
                if (isFinishing || isDestroyed) return@launch
                rejectPhoto("Không thể phân tích ảnh vừa chụp. Hãy chụp lại rõ nét và đủ sáng hơn.")
            } finally {
                fullBitmap?.recycle()
            }
        }
    }

    private suspend fun runCardAnalyzers(image: InputImage): Triple<String, String?, List<Face>> {
        val textClient = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        val qrClient = BarcodeScanning.getClient(
            BarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build()
        )
        val faceClient = FaceDetection.getClient(
            FaceDetectorOptions.Builder()
                .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_ACCURATE)
                .setMinFaceSize(0.08f)
                .build()
        )
        return try {
            val ocrText = runCatching { textClient.process(image).awaitResult().text }.getOrDefault("")
            val qrRaw = runCatching {
                qrClient.process(image).awaitResult()
                    .mapNotNull { it.rawValue }
                    .firstOrNull { CardImageValidator.parseVietnamCccdQr(it) != null }
            }.getOrNull()
            val faces = runCatching { faceClient.process(image).awaitResult() }.getOrDefault(emptyList())
            Triple(ocrText, qrRaw, faces)
        } finally {
            runCatching { textClient.close() }
            runCatching { qrClient.close() }
            runCatching { faceClient.close() }
        }
    }

    private fun rejectPhoto(message: String) {
        busy = false
        discardPhoto()
        errorBannerMessage = message
        render()
    }

    private fun showNfc(body: LinearLayout, footer: LinearLayout) {
        val disabled = adapter?.isEnabled != true
        status.text = when {
            disabled -> "Bật NFC trong cài đặt rồi quay lại. Ứng dụng sẽ tự động chờ đọc chip."
            busy -> "Đang đọc chip NFC và xác thực mật mã với máy chủ. Giữ thẻ yên…"
            else -> "Áp sát mặt sau thẻ CCCD vào lưng điện thoại và giữ yên 3–5 giây đến khi đọc xong."
        }
        val card = label(if (busy) "Đang xác thực chip…" else "▤  NFC", if (busy) 19f else 32f, blue, bold = true).apply {
            gravity = Gravity.CENTER
            minHeight = dp(156)
            background = shape(pale, 18, Color.rgb(191, 219, 254))
            contentDescription = "Áp thẻ vào lưng điện thoại"
        }
        body.gravity = Gravity.CENTER_VERTICAL
        body.addView(card, LinearLayout.LayoutParams(-1, dp(190)))

        val primaryBtn = when {
            disabled -> button("Mở cài đặt NFC", true) {
                runCatching { startActivity(Intent(Settings.ACTION_NFC_SETTINGS)) }
                    .onFailure { startActivity(Intent(Settings.ACTION_WIRELESS_SETTINGS)) }
            }
            errorBannerMessage != null && !busy -> button("Quét NFC lại", true) {
                errorBannerMessage = null
                render()
                beginScan()
            }
            else -> null
        }
        val secondaryBtn = if (!busy) {
            button("Chụp lại mặt sau", false) {
                stopReader()
                bacKey = null
                backCard = null
                errorBannerMessage = null
                step = Step.BACK
                render()
            }
        } else null
        if (primaryBtn != null || secondaryBtn != null) {
            footer.addView(actionRow(secondary = secondaryBtn, primary = primaryBtn), LinearLayout.LayoutParams(-1, -2))
        }
    }

    private fun beginScan() {
        val nfc = adapter ?: return
        val accessKey = bacKey ?: return
        if (!nfc.isEnabled || scanning || busy || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        val generation = ++scanGeneration
        val reading = AtomicBoolean(false)
        scanning = true
        try {
            nfc.enableReaderMode(
                this,
                { tag -> if (reading.compareAndSet(false, true)) readTag(tag, accessKey, generation) },
                NfcAdapter.FLAG_READER_NFC_A or NfcAdapter.FLAG_READER_NFC_B or NfcAdapter.FLAG_READER_SKIP_NDEF_CHECK,
                null
            )
        } catch (_: RuntimeException) {
            nfcFailed(generation, "Không bật được chế độ đọc NFC. Hãy thử lại.")
        }
    }

    private fun readTag(tag: Tag, key: BACKey, generation: Int) {
        val isoDep = IsoDep.get(tag) ?: return nfcFailed(generation, "Không nhận diện được chip trên thẻ. Hãy áp sát lại.")
        val currentSessionId = sessionId ?: return nfcFailed(generation, "Phiên xác thực đã hết hạn. Vui lòng bắt đầu lại.")
        val front = frontCard ?: return nfcFailed(generation, "Thiếu dữ liệu mặt trước thẻ.")
        val back = backCard ?: return nfcFailed(generation, "Thiếu dữ liệu mặt sau thẻ.")
        val frontCrop = frontFaceCropBase64 ?: return nfcFailed(generation, "Thiếu ảnh chân dung mặt trước.")
        val challenge = chipChallengeBytes ?: return nfcFailed(generation, "Thiếu mã thử thách bảo mật từ máy chủ.")

        runOnUiThread {
            if (generation == scanGeneration && !isFinishing) {
                busy = true
                errorBannerMessage = null
                status.text = "Đang đọc dữ liệu và ảnh trên chip CCCD. Đừng di chuyển thẻ…"
            }
        }

        var passport: PassportService? = null
        var dg1Bytes: ByteArray? = null
        var dg2Bytes: ByteArray? = null
        var sodBytes: ByteArray? = null
        var dg13Bytes: ByteArray? = null
        var dg15Bytes: ByteArray? = null
        var aaSigBytes: ByteArray? = null

        try {
            val service = IsoDepCardService(isoDep)
            passport = PassportService(service, 256, 224, false, false)
            passport.open()
            isoDep.timeout = 20_000

            val pace = runCatching {
                passport.getInputStream(PassportService.EF_CARD_ACCESS, 224).use {
                    CardAccessFile(it).securityInfos.filterIsInstance<PACEInfo>().firstOrNull()
                }
            }.getOrNull()
            if (pace != null) {
                passport.doPACE(
                    PACEKeySpec.createMRZKey(key),
                    pace.objectIdentifier,
                    PACEInfo.toParameterSpec(pace.parameterId),
                    pace.parameterId
                )
                passport.sendSelectApplet(true)
            } else {
                passport.sendSelectApplet(false)
                passport.doBAC(key)
            }

            dg1Bytes = passport.getInputStream(PassportService.EF_DG1, 224).use { it.readBytes() }
            sodBytes = passport.getInputStream(PassportService.EF_SOD, 224).use { it.readBytes() }
            dg2Bytes = passport.getInputStream(PassportService.EF_DG2, 224).use { it.readBytes() }
            dg13Bytes = runCatching {
                passport.getInputStream(PassportService.EF_DG13, 224).use { it.readBytes() }
            }.getOrNull()
            dg15Bytes = runCatching {
                passport.getInputStream(PassportService.EF_DG15, 224).use { it.readBytes() }
            }.getOrNull()

            if (dg15Bytes != null) {
                val pubKey = DG15File(ByteArrayInputStream(dg15Bytes)).publicKey
                aaSigBytes = passport.doAA(pubKey, null, null, challenge).response
            }

            // Immediate 3-way match on device: Chip <-> Front <-> Back
            val chipMrz = DG1File(ByteArrayInputStream(dg1Bytes)).mrzInfo
            val chipSex = chipMrz.gender?.toString()?.take(1)?.uppercase()
            val chipBirthIso = CitizenIdAge.resolveBirthDateIso(
                chipMrz.dateOfBirth,
                chipSex,
                chipMrz.documentNumber,
                chipMrz.optionalData1,
                vietnamDate(),
            ) ?: throw ApiFailure("CCCD_INVALID_DOB", "Không đọc được ngày sinh hợp lệ trên chip CCCD.")

            val threeWay = CardImageValidator.matchChipWithCards(
                front = front,
                back = back,
                chipDoc9 = chipMrz.documentNumber,
                chipId12 = chipMrz.optionalData1,
                chipBirthDateIso = chipBirthIso,
                chipSex = chipSex,
            )
            if (threeWay is ValidationResult.Rejected) {
                nfcFailed(generation, threeWay.message)
                return
            }

            val dg1B64 = Base64.encodeToString(dg1Bytes, Base64.NO_WRAP)
            val dg2B64 = Base64.encodeToString(dg2Bytes, Base64.NO_WRAP)
            val sodB64 = Base64.encodeToString(sodBytes, Base64.NO_WRAP)
            val dg13B64 = dg13Bytes?.let { Base64.encodeToString(it, Base64.NO_WRAP) }
            val dg15B64 = dg15Bytes?.let { Base64.encodeToString(it, Base64.NO_WRAP) }
            val aaSigB64 = aaSigBytes?.let { Base64.encodeToString(it, Base64.NO_WRAP) }

            runOnUiThread {
                if (generation != scanGeneration || isFinishing) return@runOnUiThread
                stopReader()
                status.text = "Đã đọc xong chip. Đang xác thực chữ ký số và ảnh chân dung trên máy chủ…"
                lifecycleScope.launch {
                    try {
                        val chipRes = withContext(Dispatchers.IO) {
                            sessionClient.verifyChip(
                                sessionId = currentSessionId,
                                dg1Base64 = dg1B64,
                                dg2Base64 = dg2B64,
                                sodBase64 = sodB64,
                                dg13Base64 = dg13B64,
                                dg15Base64 = dg15B64,
                                aaSignatureBase64 = aaSigB64,
                                frontFaceCropBase64 = frontCrop,
                            )
                        }
                        if (isFinishing || isDestroyed) return@launch
                        // Wipe card/chip data immediately before entering face step
                        bacKey = null
                        frontFaceCropBase64 = null
                        livenessChallenges = chipRes.livenessChallenges.ifEmpty { livenessChallenges }
                        livenessPhase = LivenessPhase.CHALLENGE_1
                        livenessHoldFrames = 0
                        blinkSawOpen = false
                        blinkSawClosed = false
                        challengeFrameBase64 = null
                        busy = false
                        errorBannerMessage = null
                        step = Step.FACE
                        render()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: ApiFailure) {
                        if (isFinishing || isDestroyed) return@launch
                        busy = false
                        if (e.code == "CCCD_ALREADY_USED" || e.code == "CCCD_EXPIRED") {
                            fatalCardError = true
                        } else if (e.code == "CCCD_SESSION_EXPIRED" || e.code == "CCCD_SESSION_NOT_FOUND" || e.code == "CCCD_MAX_ATTEMPTS") {
                            sessionId = null
                        }
                        errorBannerMessage = e.message
                        render()
                    } catch (_: Exception) {
                        if (isFinishing || isDestroyed) return@launch
                        busy = false
                        errorBannerMessage = "Không thể gửi dữ liệu chip lên máy chủ. Hãy kiểm tra mạng và quét lại."
                        render()
                    }
                }
            }
        } catch (e: ApiFailure) {
            nfcFailed(generation, e.message)
        } catch (_: Exception) {
            nfcFailed(
                generation,
                "Không đọc trọn vẹn được chip NFC (thẻ có thể bị lệch hoặc rời sớm). Hãy giữ sát thẻ vào lưng máy 3–5 giây rồi thử lại."
            )
        } finally {
            dg1Bytes?.fill(0)
            dg2Bytes?.fill(0)
            sodBytes?.fill(0)
            dg13Bytes?.fill(0)
            dg15Bytes?.fill(0)
            aaSigBytes?.fill(0)
            runCatching { passport?.close() }
            runCatching { isoDep.close() }
        }
    }

    private fun nfcFailed(generation: Int, message: String) = runOnUiThread {
        if (generation != scanGeneration || isFinishing) return@runOnUiThread
        stopReader()
        busy = false
        errorBannerMessage = message
        render()
    }

    private fun stopReader() {
        scanGeneration++
        if (scanning) runCatching { adapter?.disableReaderMode(this) }
        scanning = false
    }

    private fun showFaceStep(body: LinearLayout, footer: LinearLayout, generation: Int) {
        status.text = "Đưa khuôn mặt vào khung bầu dục để đối khớp với chip CCCD (tối đa 3 lần thử)."

        val prompt = label(currentLivenessInstruction(), 15f, blue, bold = true).apply {
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = shape(pale, 10, Color.rgb(191, 219, 254))
        }
        facePromptView = prompt
        body.addView(prompt, LinearLayout.LayoutParams(-1, -2))

        val frame = FrameLayout(this).apply {
            background = shape(ink, 18)
            clipToOutline = true
        }
        val previewView = PreviewView(this).apply {
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }
        frame.addView(previewView, FrameLayout.LayoutParams(-1, -1))
        frame.addView(View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.TRANSPARENT)
                setStroke(dp(3), Color.WHITE)
            }
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, FrameLayout.LayoutParams(dp(185), dp(235)).apply { gravity = Gravity.CENTER })
        body.addView(frame, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = dp(8) })

        if (errorBannerMessage != null && !busy) {
            footer.addView(
                button("Quét khuôn mặt lại", true) {
                    errorBannerMessage = null
                    livenessPhase = LivenessPhase.CHALLENGE_1
                    livenessHoldFrames = 0
                    blinkSawOpen = false
                    blinkSawClosed = false
                    challengeFrameBase64 = null
                    render()
                },
                LinearLayout.LayoutParams(-1, dp(48))
            )
        } else if (!busy) {
            bindFrontFaceCamera(previewView, generation)
        }

        footer.addView(
            label("Khuôn mặt chỉ đối khớp 1:1 với chip CCCD rồi xóa ngay, không lưu ảnh.", 11.5f, muted).apply { gravity = Gravity.CENTER },
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) }
        )
    }

    private fun currentLivenessInstruction(): String {
        val c1 = livenessChallenges.getOrNull(0) ?: "TURN_LEFT"
        val c2 = livenessChallenges.getOrNull(1) ?: "BLINK"
        return when (livenessPhase) {
            LivenessPhase.CHALLENGE_1 -> when (c1) {
                "TURN_RIGHT" -> "Bước 1/3: Quay nhẹ đầu sang PHẢI"
                else -> "Bước 1/3: Quay nhẹ đầu sang TRÁI"
            }
            LivenessPhase.CHALLENGE_2 -> when (c2) {
                "SMILE" -> "Bước 2/3: Nhìn thẳng và MỈM CƯỜI"
                else -> "Bước 2/3: Nhìn thẳng và NHÁY MẮT"
            }
            LivenessPhase.NEUTRAL_SELFIE -> "Bước 3/3: Nhìn thẳng vào camera và giữ yên…"
            LivenessPhase.VERIFYING -> "Đang đối khớp khuôn mặt với ảnh trên chip CCCD…"
        }
    }

    private fun bindFrontFaceCamera(view: PreviewView, generation: Int) {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            if (generation != screenGeneration || isFinishing || isDestroyed) return@addListener
            try {
                val provider = future.get()
                cameraProvider = provider
                val preview = Preview.Builder().build().apply { setSurfaceProvider(view.surfaceProvider) }
                val detector = FaceDetection.getClient(
                    FaceDetectorOptions.Builder()
                        .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
                        .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_ALL)
                        .setMinFaceSize(0.20f)
                        .build()
                )
                liveFaceDetector = detector

                val analysis = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                analysis.setAnalyzer(analysisExecutor) { proxy ->
                    analyzeLiveFaceFrame(proxy, detector, generation)
                }

                provider.bindToLifecycle(this, CameraSelector.DEFAULT_FRONT_CAMERA, preview, analysis)
            } catch (_: Exception) {
                errorBannerMessage = "Không mở được camera trước để quét khuôn mặt. Hãy kiểm tra quyền camera."
                render()
            }
        }, cameraExecutor)
    }

    @OptIn(ExperimentalGetImage::class)
    private fun analyzeLiveFaceFrame(proxy: ImageProxy, detector: FaceDetector, generation: Int) {
        if (generation != screenGeneration || busy || livenessPhase == LivenessPhase.VERIFYING || !processingFrame.compareAndSet(false, true)) {
            proxy.close()
            return
        }
        val mediaImage = proxy.image
        if (mediaImage == null) {
            processingFrame.set(false)
            proxy.close()
            return
        }
        val rotation = proxy.imageInfo.rotationDegrees
        val input = InputImage.fromMediaImage(mediaImage, rotation)
        detector.process(input)
            .addOnSuccessListener { faces ->
                if (generation != screenGeneration || isFinishing || isDestroyed) return@addOnSuccessListener
                handleLiveFaces(faces, proxy, rotation, generation)
            }
            .addOnCompleteListener {
                processingFrame.set(false)
                proxy.close()
            }
    }

    private fun handleLiveFaces(faces: List<Face>, proxy: ImageProxy, rotation: Int, generation: Int) {
        if (faces.isEmpty()) {
            livenessHoldFrames = 0
            updateFacePrompt("Không thấy khuôn mặt. Hãy đưa mặt vào giữa khung bầu dục.")
            return
        }
        if (faces.size > 1) {
            livenessHoldFrames = 0
            updateFacePrompt("Có nhiều hơn một khuôn mặt. Hãy chỉ để một mình bạn trước camera.")
            return
        }
        val face = faces.first()
        val yaw = face.headEulerAngleY
        val roll = face.headEulerAngleZ
        val leftEye = face.leftEyeOpenProbability ?: -1f
        val rightEye = face.rightEyeOpenProbability ?: -1f
        val smile = face.smilingProbability ?: -1f

        when (livenessPhase) {
            LivenessPhase.CHALLENGE_1 -> {
                val expected = livenessChallenges.getOrNull(0) ?: "TURN_LEFT"
                // Note: front camera sensor orientation can vary; yaw > 14 or < -14 verifies clear head turn
                val turned = when (expected) {
                    "TURN_RIGHT" -> yaw < -13f
                    else -> yaw > 13f
                }
                if (turned) {
                    livenessHoldFrames++
                    if (livenessHoldFrames >= 2) {
                        val b64 = encodeProxyToJpegBase64(proxy, rotation)
                        if (b64 != null) {
                            challengeFrameBase64 = b64
                            livenessPhase = LivenessPhase.CHALLENGE_2
                            livenessHoldFrames = 0
                            blinkSawOpen = false
                            blinkSawClosed = false
                            updateFacePrompt(currentLivenessInstruction())
                        }
                    }
                } else {
                    livenessHoldFrames = 0
                    updateFacePrompt(currentLivenessInstruction())
                }
            }
            LivenessPhase.CHALLENGE_2 -> {
                val expected = livenessChallenges.getOrNull(1) ?: "BLINK"
                val passed = if (expected == "SMILE") {
                    if (smile > 0.65f) {
                        livenessHoldFrames++
                        livenessHoldFrames >= 2
                    } else {
                        livenessHoldFrames = 0
                        false
                    }
                } else {
                    if (leftEye > 0.60f && rightEye > 0.60f) {
                        if (blinkSawClosed) true
                        else {
                            blinkSawOpen = true
                            false
                        }
                    } else if (blinkSawOpen && leftEye in 0f..0.32f && rightEye in 0f..0.32f) {
                        blinkSawClosed = true
                        false
                    } else {
                        false
                    }
                }
                if (passed) {
                    livenessPhase = LivenessPhase.NEUTRAL_SELFIE
                    livenessHoldFrames = 0
                    updateFacePrompt(currentLivenessInstruction())
                } else {
                    updateFacePrompt(currentLivenessInstruction())
                }
            }
            LivenessPhase.NEUTRAL_SELFIE -> {
                val centered = abs(yaw) < 10f && abs(roll) < 10f
                val eyesOpen = leftEye < 0f || (leftEye > 0.50f && rightEye > 0.50f)
                if (centered && eyesOpen) {
                    livenessHoldFrames++
                    if (livenessHoldFrames >= 2) {
                        val bmp = uprightProxyBitmap(proxy, rotation)
                        val blur = bmp?.let { CardImageValidator.computeLaplacianForSelfie(it) } ?: 0.0
                        if (bmp != null && blur >= 28.0) {
                            val selfieB64 = bitmapToJpegBase64(bmp)
                            bmp.recycle()
                            val challengeB64 = challengeFrameBase64
                            if (challengeB64 != null) {
                                livenessPhase = LivenessPhase.VERIFYING
                                submitLiveFace(selfieB64, challengeB64, generation)
                            }
                        } else {
                            bmp?.recycle()
                            livenessHoldFrames = 0
                            updateFacePrompt("Ảnh hơi nhòe, giữ yên điện thoại nhìn thẳng camera…")
                        }
                    }
                } else {
                    livenessHoldFrames = 0
                    updateFacePrompt("Bước 3/3: Nhìn thẳng vào camera và mở mắt tự nhiên…")
                }
            }
            LivenessPhase.VERIFYING -> Unit
        }
    }

    private fun updateFacePrompt(text: String) {
        runOnUiThread {
            facePromptView?.text = text
        }
    }

    private fun uprightProxyBitmap(proxy: ImageProxy, rotationDegrees: Int): Bitmap? = runCatching {
        val raw = proxy.toBitmap()
        val matrix = Matrix().apply {
            if (rotationDegrees != 0) postRotate(rotationDegrees.toFloat())
        }
        val rotated = if (rotationDegrees != 0) {
            Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, matrix, true).also { raw.recycle() }
        } else {
            raw
        }
        val maxSide = max(rotated.width, rotated.height)
        if (maxSide > 720) {
            val scale = 720f / maxSide.toFloat()
            Bitmap.createScaledBitmap(
                rotated,
                max(1, (rotated.width * scale).roundToInt()),
                max(1, (rotated.height * scale).roundToInt()),
                true,
            ).also { rotated.recycle() }
        } else {
            rotated
        }
    }.getOrNull()

    private fun bitmapToJpegBase64(bitmap: Bitmap): String {
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, 86, out)
        val bytes = out.toByteArray()
        return Base64.encodeToString(bytes, Base64.NO_WRAP).also { bytes.fill(0) }
    }

    private fun encodeProxyToJpegBase64(proxy: ImageProxy, rotationDegrees: Int): String? {
        val bmp = uprightProxyBitmap(proxy, rotationDegrees) ?: return null
        return try {
            bitmapToJpegBase64(bmp)
        } finally {
            bmp.recycle()
        }
    }

    private fun submitLiveFace(selfieB64: String, challengeB64: String, generation: Int) {
        val currentSessionId = sessionId ?: return
        runOnUiThread {
            if (generation != screenGeneration || isFinishing) return@runOnUiThread
            busy = true
            cameraProvider?.unbindAll()
            closeLiveFaceDetector()
            facePromptView?.text = "Đang đối khớp khuôn mặt với ảnh trên chip CCCD…"
            status.text = "Vui lòng đợi trong giây lát…"
            lifecycleScope.launch {
                try {
                    val res = withContext(Dispatchers.IO) {
                        sessionClient.verifyFace(
                            sessionId = currentSessionId,
                            selfieBase64 = selfieB64,
                            challengeFrameBase64 = challengeB64,
                        )
                    }
                    if (isFinishing || isDestroyed) return@launch
                    clearSensitiveState()
                    verifiedToken = res.cccdVerificationToken
                    verifiedBirthDateIso = res.birthDate
                    verifiedAge = res.age
                    busy = false
                    errorBannerMessage = null
                    step = Step.DONE
                    render()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: ApiFailure) {
                    if (isFinishing || isDestroyed) return@launch
                    busy = false
                    challengeFrameBase64 = null
                    livenessPhase = LivenessPhase.CHALLENGE_1
                    if (e.code == "CCCD_SESSION_EXPIRED" || e.code == "CCCD_SESSION_NOT_FOUND" || e.code == "CCCD_MAX_ATTEMPTS") {
                        clearSensitiveState()
                        step = Step.FRONT
                    }
                    errorBannerMessage = e.message
                    render()
                } catch (_: Exception) {
                    if (isFinishing || isDestroyed) return@launch
                    busy = false
                    challengeFrameBase64 = null
                    livenessPhase = LivenessPhase.CHALLENGE_1
                    errorBannerMessage = "Không kết nối được dịch vụ đối khớp khuôn mặt. Vui lòng thử lại."
                    render()
                }
            }
        }
    }

    private fun showDone(body: LinearLayout, footer: LinearLayout) {
        val token = verifiedToken ?: return
        val dobIso = verifiedBirthDateIso ?: return
        val displayDob = runCatching { displayCalendarDate(dobIso) }.getOrDefault(dobIso)
        val ageVal = verifiedAge ?: CitizenIdAge.ageOnDate(dobIso, vietnamDate())
        status.text = "Danh tính và độ tuổi của bạn đã được xác thực chính chủ qua chip CCCD và khuôn mặt."

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(16))
            background = shape(greenBg, 16, greenText)
        }
        box.addView(label("✓ Xác thực thành công", 18f, greenText, bold = true))
        box.addView(label("Ngày sinh trên CCCD: $displayDob", 15.5f, ink, bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) }
        })
        if (ageVal != null) {
            box.addView(label("Độ tuổi hiện tại (UTC+7): $ageVal tuổi", 15.5f, ink, bold = true).apply {
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) }
            })
        }
        box.addView(
            label("Mọi ảnh chụp và dữ liệu khuôn mặt đã được xóa khỏi thiết bị và máy chủ.", 13f, muted).apply {
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) }
            }
        )
        body.gravity = Gravity.CENTER_VERTICAL
        body.addView(box, LinearLayout.LayoutParams(-1, -2))

        footer.addView(
            button("Hoàn tất", true) {
                setResult(
                    RESULT_OK,
                    Intent()
                        .putExtra(EXTRA_VERIFICATION_TOKEN, token)
                        .putExtra(EXTRA_BIRTH_DATE_ISO, dobIso)
                        .putExtra(EXTRA_BIRTH_DATE, dobIso)
                )
                finish()
            },
            LinearLayout.LayoutParams(-1, dp(48))
        )
    }

    private fun closeLiveFaceDetector() {
        runCatching { liveFaceDetector?.close() }
        liveFaceDetector = null
    }

    private suspend fun <T> Task<T>.awaitResult(): T = suspendCancellableCoroutine { cont ->
        addOnSuccessListener { value -> if (cont.isActive) cont.resume(value) }
        addOnFailureListener { err -> if (cont.isActive) cont.resumeWithException(err) }
        addOnCanceledListener { if (cont.isActive) cont.cancel() }
    }

    override fun onResume() {
        super.onResume()
        if (step == Step.NFC && !busy) {
            render()
            if (errorBannerMessage == null && !fatalCardError) {
                window.decorView.post { if (step == Step.NFC && !busy) beginScan() }
            }
        } else if (step == Step.FACE && !busy && errorBannerMessage == null && hasCameraPermission()) {
            render()
        } else if ((step == Step.FRONT || step == Step.BACK) && !busy && imageCapture == null && reviewImage == null && hasCameraPermission() && sessionId != null && !fatalCardError) {
            render()
        }
    }

    override fun onPause() {
        stopReader()
        super.onPause()
    }

    override fun onDestroy() {
        stopReader()
        closeLiveFaceDetector()
        cameraProvider?.unbindAll()
        analysisExecutor.shutdownNow()
        discardPhoto()
        cleanupTempPhotos()
        clearSensitiveState()
        verifiedToken = null
        verifiedBirthDateIso = null
        verifiedAge = null
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean("requested_camera", requestedPermission)
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density + 0.5f).toInt()

    private fun shape(color: Int, radius: Int, stroke: Int? = null) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
        if (stroke != null) setStroke(dp(2), stroke)
    }

    private fun label(value: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = value
        textSize = size
        setTextColor(color)
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }

    private fun button(value: String, primary: Boolean, click: () -> Unit) = Button(this).apply {
        text = value
        isAllCaps = false
        textSize = 15.5f
        setTextColor(if (primary) Color.WHITE else blue)
        minHeight = dp(48)
        background = shape(if (primary) blue else pale, 14)
        backgroundTintList = ColorStateList(
            arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
            intArrayOf(Color.rgb(148, 163, 184), if (primary) blue else pale)
        )
        setOnClickListener { click() }
    }

    private fun add(parent: LinearLayout, child: View, top: Int) {
        parent.addView(child, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(top) })
    }

    companion object {
        const val EXTRA_PURPOSE = "citizen_id_purpose"
        const val PURPOSE_SIGNUP = "SIGNUP"
        const val PURPOSE_PROFILE_VERIFY = "PROFILE_VERIFY"

        const val EXTRA_VERIFICATION_TOKEN = "citizen_id_verification_token"
        const val EXTRA_BIRTH_DATE = "citizen_id_birth_date"
        const val EXTRA_BIRTH_DATE_ISO = "citizen_id_birth_date_iso"
        const val EXTRA_ERROR = "citizen_id_nfc_error"
    }
}
