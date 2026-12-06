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
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.exifinterface.media.ExifInterface
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.nhom8.cineplex.data.CitizenIdAge
import com.nhom8.cineplex.data.displayCalendarDate
import com.nhom8.cineplex.data.vietnamDate
import net.sf.scuba.smartcards.IsoDepCardService
import org.jmrtd.BACKey
import org.jmrtd.PACEKeySpec
import org.jmrtd.PassportService
import org.jmrtd.lds.CardAccessFile
import org.jmrtd.lds.PACEInfo
import org.jmrtd.lds.icao.DG1File
import java.io.ByteArrayInputStream
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

class CitizenIdNfcActivity : ComponentActivity() {
    private enum class Step { FRONT, BACK, NFC }

    private val ink = Color.rgb(30, 41, 59)
    private val muted = Color.rgb(71, 85, 105)
    private val blue = Color.rgb(30, 64, 175)
    private val pale = Color.rgb(239, 246, 255)
    private val cameraExecutor by lazy { ContextCompat.getMainExecutor(this) }
    private var adapter: NfcAdapter? = null
    private var step = Step.FRONT
    private var pendingPhoto: File? = null
    private var reviewImage: Bitmap? = null
    private var busy = false
    private var requestedPermission = false
    private var key: BACKey? = null
    private var chipBirthDateIso: String? = null
    private var chipDg1Base64: String? = null
    private var chipSodBase64: String? = null
    private var scanGeneration = 0
    private var screenGeneration = 0
    private var scanning = false
    private var scanError: String? = null
    private var cameraProvider: ProcessCameraProvider? = null
    private var imageCapture: ImageCapture? = null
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
        adapter = NfcAdapter.getDefaultAdapter(this)
        requestedPermission = savedInstanceState?.getBoolean("requested_camera") == true
        cacheDir.listFiles { _, name -> name.startsWith("cineplex-card-") && name.endsWith(".jpg") }
            ?.forEach { it.delete() }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = closeFlow()
        })
        render()
        if (adapter != null && !hasCameraPermission() && !requestedPermission) {
            requestCamera()
        }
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
        setResult(RESULT_CANCELED, Intent().putExtra(EXTRA_ERROR, "Đã hủy quét NFC. Bạn có thể thử lại."))
        finish()
    }

    private fun render() {
        val generation = ++screenGeneration
        cameraProvider?.unbindAll()
        imageCapture = null
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(16), dp(24), dp(24))
            setBackgroundColor(Color.rgb(248, 250, 252))
        }
        root.addView(button("Đóng", primary = false, ::closeFlow).apply {
            layoutParams = LinearLayout.LayoutParams(-2, dp(48)).also { it.gravity = Gravity.END }
        })
        val progress = LinearLayout(this)
        listOf("Mặt trước", "Mặt sau", "NFC").forEachIndexed { index, label ->
            val selected = index == step.ordinal
            val chip = label(label, 13f, if (selected) Color.WHITE else muted, bold = selected).apply {
                gravity = Gravity.CENTER
                background = shape(if (selected) blue else pale, 12)
            }
            progress.addView(chip, LinearLayout.LayoutParams(0, dp(40), 1f).apply {
                if (index > 0) marginStart = dp(8)
            })
        }
        root.addView(progress)
        val reviewing = reviewImage != null
        val side = if (step == Step.FRONT) "mặt trước" else "mặt sau"
        val title = when {
            chipBirthDateIso != null -> "Đã đọc chip Căn cước"
            step == Step.NFC -> "Áp thẻ để quét NFC"
            reviewing -> "Kiểm tra ảnh $side"
            else -> "Chụp $side thẻ Căn cước"
        }
        add(root, label(title, 26f, ink, bold = true), 20)
        status = label("", 15f, muted)
        add(root, status, 10)
        when {
            adapter == null -> {
                status.text = "Thiết bị này không có NFC. Hãy dùng điện thoại Android có NFC để xác minh tuổi."
                add(root, button("Bắt đầu quét NFC", true) {}.apply { isEnabled = false }, 20)
            }
            step == Step.NFC -> showNfc(root)
            !hasCameraPermission() -> {
                status.text = "Cho phép dùng camera để chụp hai mặt thẻ."
                add(root, button("Cho phép camera", true, ::requestCamera), 20)
            }
            else -> showPhotoStep(root, side, generation)
        }
        setContentView(ScrollView(this).apply {
            isFillViewport = true
            setBackgroundColor(Color.rgb(248, 250, 252))
            addView(root)
            ViewCompat.setOnApplyWindowInsetsListener(this) { view, insets ->
                val safe = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
                view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
                insets
            }
            ViewCompat.requestApplyInsets(this)
        })
    }

    private fun showPhotoStep(root: LinearLayout, side: String, generation: Int) {
        val frame = FrameLayout(this).apply {
            background = shape(ink, 20)
            clipToOutline = true
        }
        val image = reviewImage
        if (image == null) {
            status.text = if (step == Step.FRONT) "Đặt toàn bộ mặt trước thẻ vào khung. Canh đủ bốn góc và tránh lóa."
                else "Lật thẻ và đặt mặt sau vào khung. Giữ rõ ba dòng ký tự ở cạnh dưới."
            val view = PreviewView(this).apply { implementationMode = PreviewView.ImplementationMode.COMPATIBLE }
            frame.addView(view, FrameLayout.LayoutParams(-1, -1))
            frame.addView(View(this).apply {
                background = shape(Color.TRANSPARENT, 12, Color.WHITE)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, FrameLayout.LayoutParams(-1, -1).apply { setMargins(dp(24), dp(35), dp(24), dp(35)) })
            action = button("Chụp $side", true, ::captureSide).apply { isEnabled = false }
            bindCamera(view, generation)
        } else {
            status.text = if (step == Step.FRONT) "Nhìn lại ảnh. Nếu thấy đủ bốn góc và ảnh rõ, bấm Tiếp tục."
                else "Kiểm tra ba dòng ký tự có rõ và không bị cắt, rồi dùng ảnh để mở màn NFC."
            frame.addView(ImageView(this).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                contentDescription = "Ảnh $side vừa chụp"
                setImageBitmap(image)
            }, FrameLayout.LayoutParams(-1, -1))
            action = button(if (step == Step.FRONT) "Tiếp tục" else "Dùng ảnh này", true, ::confirmPhoto)
        }
        root.addView(frame, LinearLayout.LayoutParams(-1, dp(230)).apply { topMargin = dp(18) })
        add(root, action, 18)
        if (image != null) add(root, button("Chụp lại", false) {
            if (!busy) { discardPhoto(); render() }
        }, 8)
        add(root, label("Ảnh được xử lý trên thiết bị và xóa sau khi dùng.", 13f, muted), 14)
    }

    private fun bindCamera(view: PreviewView, generation: Int) {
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
                    if (generation == screenGeneration && !busy) action.isEnabled = stream == PreviewView.StreamState.STREAMING
                }
            } catch (_: Exception) {
                status.text = "Không mở được camera sau. Đóng màn hình này và thử lại."
            }
        }, cameraExecutor)
    }

    private fun captureSide() {
        val capture = imageCapture ?: return
        if (busy) return
        val file = try {
            File.createTempFile("cineplex-card-", ".jpg", cacheDir)
        } catch (_: Exception) {
            status.text = "Không tạo được ảnh. Hãy thử lại."
            return
        }
        pendingPhoto = file
        action.isEnabled = false
        busy = true
        status.text = "Đang chụp ảnh…"
        capture.targetRotation = window.decorView.display?.rotation ?: Surface.ROTATION_0
        capture.takePicture(ImageCapture.OutputFileOptions.Builder(file).build(), cameraExecutor,
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                    if (isDestroyed || isFinishing) { file.delete(); return }
                    busy = false
                    reviewImage = runCatching { previewBitmap(file) }.getOrNull()
                    if (reviewImage == null) captureFailed() else render()
                }

                override fun onError(exception: ImageCaptureException) {
                    file.delete()
                    if (!isDestroyed && !isFinishing) captureFailed()
                }
            })
    }

    private fun previewBitmap(file: File): Bitmap? {
        val bitmap = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = 4 }) ?: return null
        val exif = ExifInterface(file.path)
        val degrees = exif.rotationDegrees
        if (!exif.isFlipped && degrees == 0) return bitmap
        val transform = Matrix().apply {
            if (exif.isFlipped) postScale(-1f, 1f)
            postRotate(degrees.toFloat())
        }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, transform, true)
    }

    private fun captureFailed() {
        busy = false
        discardPhoto()
        action.isEnabled = true
        status.text = "Chưa chụp được ảnh. Hãy thử lại."
    }

    private fun discardPhoto() {
        pendingPhoto?.delete()
        pendingPhoto = null
        reviewImage = null
    }

    private fun confirmPhoto() {
        val file = pendingPhoto ?: return
        if (busy) return
        if (step == Step.FRONT) {
            discardPhoto()
            step = Step.BACK
            render()
            return
        }
        busy = true
        action.isEnabled = false
        status.text = "Đang đọc ảnh mặt sau…"
        val image = try {
            InputImage.fromFilePath(this, Uri.fromFile(file))
        } catch (_: Exception) {
            rejectBackPhoto()
            return
        }
        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        recognizer.process(image).addOnCompleteListener { result ->
            recognizer.close()
            if (isDestroyed || isFinishing) return@addOnCompleteListener
            key = if (result.isSuccessful) keyFromPhoto(result.result.text) else null
            if (key == null) {
                rejectBackPhoto()
            } else {
                busy = false
                discardPhoto()
                step = Step.NFC
                render()
                beginScan()
            }
        }
    }

    private fun rejectBackPhoto() {
        busy = false
        discardPhoto()
        render()
        status.text = "Chưa đọc được ký tự. Chụp lại mặt sau, tránh lóa và giữ đủ ba dòng trong khung."
    }

    private fun showNfc(root: LinearLayout) {
        val birthDateIso = chipBirthDateIso
        val dg1 = chipDg1Base64
        val sod = chipSodBase64
        if (birthDateIso != null && dg1 != null && sod != null) {
            val today = vietnamDate()
            val age = CitizenIdAge.ageOnDate(birthDateIso, today)
            val displayDob = runCatching { displayCalendarDate(birthDateIso) }.getOrDefault(birthDateIso)
            status.text = "Bạn có thể lấy thẻ ra."
            val ageLine = if (age != null) "\nĐộ tuổi hiện tại (UTC+7): $age tuổi" else ""
            val message = "Ngày sinh trên chip: $displayDob$ageLine\n\nBấm Xác nhận để gửi máy chủ xác thực độ tuổi một lần cho tài khoản của bạn."
            add(root, label(message, 17f, ink, bold = true), 16)
            add(root, button("Xác nhận", true) {
                setResult(RESULT_OK, Intent()
                    .putExtra(EXTRA_DG1_BASE64, dg1)
                    .putExtra(EXTRA_SOD_BASE64, sod)
                    .putExtra(EXTRA_BIRTH_DATE_ISO, birthDateIso)
                    .putExtra(EXTRA_BIRTH_DATE, birthDateIso))
                finish()
            }, 20)
            return
        }
        val disabled = adapter?.isEnabled != true
        status.text = when {
            disabled -> "Bật NFC rồi quay lại. App sẽ tự chờ thẻ."
            else -> scanError ?: "Áp thẻ vào lưng điện thoại và giữ yên đến khi đọc xong."
        }
        val card = label("▤  NFC", 34f, blue, bold = true).apply {
            gravity = Gravity.CENTER
            minHeight = dp(156)
            background = shape(pale, 20, Color.rgb(191, 219, 254))
            contentDescription = "Áp thẻ vào lưng điện thoại"
        }
        add(root, card, 20)
        when {
            disabled -> add(root, button("Mở cài đặt NFC", true) {
                runCatching { startActivity(Intent(Settings.ACTION_NFC_SETTINGS)) }
                    .onFailure { startActivity(Intent(Settings.ACTION_WIRELESS_SETTINGS)) }
            }, 18)
            scanError != null -> add(root, button("Thử quét lại", true) {
                scanError = null
                render()
                beginScan()
            }, 18)
        }
        add(root, button("Chụp lại mặt sau", false) {
            stopReader()
            key = null
            scanError = null
            step = Step.BACK
            render()
        }, 10)
    }

    private fun beginScan() {
        val nfc = adapter ?: return
        val accessKey = key ?: return
        if (!nfc.isEnabled || scanning || !lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) return
        val generation = ++scanGeneration
        val reading = AtomicBoolean(false)
        scanning = true
        try {
            nfc.enableReaderMode(this, { tag ->
                if (reading.compareAndSet(false, true)) readTag(tag, accessKey, generation)
            }, NfcAdapter.FLAG_READER_NFC_A or NfcAdapter.FLAG_READER_NFC_B or NfcAdapter.FLAG_READER_SKIP_NDEF_CHECK, null)
        } catch (_: RuntimeException) {
            finishWithError(generation, "Không bật được chế độ đọc NFC. Hãy thử lại.")
        }
    }

    private fun keyFromPhoto(text: String): BACKey? {
        val lines = text.uppercase().lineSequence().map { line ->
            line.replace('‹', '<').replace('«', '<').replace(Regex("\\s+"), "")
        }.filter { it.isNotEmpty() }.toList()
        val numberLine = Regex("^IDVNM([0-9]{9})([0-9])")
        val dateLine = Regex("^([0-9]{6})([0-9])[MF<]([0-9]{6})([0-9])VNM")
        val number = lines.firstNotNullOfOrNull { numberLine.find(it) } ?: return null
        val dates = lines.firstNotNullOfOrNull { dateLine.find(it) } ?: return null
        val (document, documentDigit) = number.destructured
        val (birth, birthDigit, expiry, expiryDigit) = dates.destructured
        if (!validDigit(document, documentDigit) || !validDigit(birth, birthDigit) || !validDigit(expiry, expiryDigit)) {
            return null
        }
        return BACKey(document, birth, expiry)
    }

    private fun validDigit(number: String, digit: String): Boolean {
        val weights = intArrayOf(7, 3, 1)
        return number.mapIndexed { index, value -> value.digitToInt() * weights[index % weights.size] }.sum() % 10 == digit.toInt()
    }

    private fun readTag(tag: Tag, key: BACKey, generation: Int) {
        val isoDep = IsoDep.get(tag) ?: return finishWithError(generation, "Không nhận diện được chip trên thẻ. Hãy thử lại.")
        runOnUiThread {
            if (generation == scanGeneration && !isFinishing) status.text = "Đang đọc chip. Giữ thẻ yên…"
        }
        var passport: PassportService? = null
        try {
            val service = IsoDepCardService(isoDep)
            passport = PassportService(service, 256, 224, false, false)
            passport.open()
            isoDep.timeout = 12_000
            val pace = runCatching {
                passport.getInputStream(PassportService.EF_CARD_ACCESS, 224).use {
                    CardAccessFile(it).securityInfos.filterIsInstance<PACEInfo>().firstOrNull()
                }
            }.getOrNull()
            if (pace != null) {
                passport.doPACE(PACEKeySpec.createMRZKey(key), pace.objectIdentifier, PACEInfo.toParameterSpec(pace.parameterId), pace.parameterId)
                passport.sendSelectApplet(true)
            } else {
                passport.sendSelectApplet(false)
                passport.doBAC(key)
            }
            val dg1Bytes = passport.getInputStream(PassportService.EF_DG1, 224).use { it.readBytes() }
            val sodBytes = passport.getInputStream(PassportService.EF_SOD, 224).use { it.readBytes() }
            val birthIso = try {
                val chip = DG1File(ByteArrayInputStream(dg1Bytes)).mrzInfo
                require((chip.documentCode == "ID" || chip.documentCode == "I<") && chip.issuingState == "VNM")
                require(chip.documentNumber == key.documentNumber && chip.dateOfBirth == key.dateOfBirth)
                CitizenIdAge.resolveBirthDateIso(
                    chip.dateOfBirth,
                    chip.gender?.toString()?.take(1),
                    chip.documentNumber,
                    chip.optionalData1,
                    vietnamDate(),
                ) ?: error("Invalid chip DOB")
            } catch (e: Exception) {
                dg1Bytes.fill(0)
                sodBytes.fill(0)
                throw e
            }
            val dg1B64 = Base64.encodeToString(dg1Bytes, Base64.NO_WRAP)
            val sodB64 = Base64.encodeToString(sodBytes, Base64.NO_WRAP)
            dg1Bytes.fill(0)
            sodBytes.fill(0)
            runOnUiThread {
                if (generation != scanGeneration || isFinishing) return@runOnUiThread
                stopReader()
                this@CitizenIdNfcActivity.key = null
                chipBirthDateIso = birthIso
                chipDg1Base64 = dg1B64
                chipSodBase64 = sodB64
                render()
            }
        } catch (_: Exception) {
            finishWithError(generation, "Không mở được chip. Giữ thẻ yên và thử lại, hoặc chụp lại mặt sau.")
        } finally {
            runCatching { passport?.close() }
            runCatching { isoDep.close() }
        }
    }

    private fun finishWithError(generation: Int, message: String) = runOnUiThread {
        if (generation != scanGeneration || isFinishing) return@runOnUiThread
        stopReader()
        scanError = message
        render()
    }

    private fun stopReader() {
        scanGeneration++
        if (scanning) runCatching { adapter?.disableReaderMode(this) }
        scanning = false
    }

    override fun onResume() {
        super.onResume()
        if (step == Step.NFC) {
            render()
            if (scanError == null) window.decorView.post { if (step == Step.NFC) beginScan() }
        } else if (!busy && imageCapture == null && reviewImage == null && hasCameraPermission()) {
            render()
        }
    }

    override fun onPause() {
        stopReader()
        super.onPause()
    }

    override fun onDestroy() {
        cameraProvider?.unbindAll()
        discardPhoto()
        key = null
        chipBirthDateIso = null
        chipDg1Base64 = null
        chipSodBase64 = null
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
        textSize = 16f
        setTextColor(if (primary) Color.WHITE else blue)
        minHeight = dp(50)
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
        const val EXTRA_BIRTH_DATE = "citizen_id_birth_date"
        const val EXTRA_BIRTH_DATE_ISO = "citizen_id_birth_date_iso"
        const val EXTRA_DG1_BASE64 = "citizen_id_dg1_base64"
        const val EXTRA_SOD_BASE64 = "citizen_id_sod_base64"
        const val EXTRA_ERROR = "citizen_id_nfc_error"
    }
}
