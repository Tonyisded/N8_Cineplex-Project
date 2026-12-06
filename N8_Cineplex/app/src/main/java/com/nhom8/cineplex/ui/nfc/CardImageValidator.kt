package com.nhom8.cineplex.ui.nfc

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import com.nhom8.cineplex.data.CitizenIdAge
import com.nhom8.cineplex.data.calendarDateMillis
import com.nhom8.cineplex.data.vietnamDate
import java.io.ByteArrayOutputStream
import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class QualityMetrics(
    val origWidth: Int,
    val origHeight: Int,
    val blurVariance: Double,
    val meanLuminance: Double,
    val overexposedRatio: Double,
)

sealed interface ValidationResult<out T> {
    data class Ok<T>(val value: T) : ValidationResult<T>
    data class Rejected(val code: String, val message: String) : ValidationResult<Nothing>
}

data class ParsedCccdQr(
    val id12: String,
    val fullNameNormalized: String,
    val birthDateIso: String,
    val sex: String, // "M" or "F"
)

data class FrontCardData(
    val id12: String,
    val birthDateIso: String,
    val sex: String, // "M" or "F"
    val fullNameNormalized: String?,
    val hasQr: Boolean,
)

data class BackCardData(
    val doc9: String,
    val id12: String,
    val dob6: String,
    val expiry6: String,
    val birthDateIso: String,
    val expiryDateIso: String,
    val sex: String, // "M" or "F"
    val mrzName: String,
)

object CardImageValidator {
    private const val MIN_LONG_SIDE = 900
    private const val MIN_SHORT_SIDE = 600
    private const val MIN_CARD_BLUR = 65.0
    private const val MIN_MEAN_LUMA = 45.0
    private const val MAX_MEAN_LUMA = 225.0
    private const val MAX_OVEREXPOSED_RATIO = 0.14

    private val FRONT_KEYWORDS = listOf(
        "CAN CUOC",
        "CONG DAN",
        "IDENTITY CARD",
        "CONG HOA",
        "VIET NAM",
        "HO VA TEN",
        "NGAY SINH",
        "DATE OF BIRTH",
        "SO DINH DANH",
        "PERSONAL IDENTIFICATION",
    )

    fun stripDiacriticsUpper(input: String): String {
        val replaced = input.replace('Đ', 'D').replace('đ', 'd')
        val decomposed = Normalizer.normalize(replaced, Normalizer.Form.NFD)
        val noMarks = decomposed.replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
        return noMarks.uppercase(Locale.ROOT).replace(Regex("[^A-Z0-9\\s/<|.-]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    fun evaluateQualityMetrics(m: QualityMetrics): ValidationResult<Unit> {
        val longSide = max(m.origWidth, m.origHeight)
        val shortSide = min(m.origWidth, m.origHeight)
        if (longSide < MIN_LONG_SIDE || shortSide < MIN_SHORT_SIDE) {
            return ValidationResult.Rejected(
                "LOW_RESOLUTION",
                "Ảnh chụp độ phân giải quá thấp. Hãy đưa camera lại gần thẻ CCCD và chụp lại."
            )
        }
        if (m.meanLuminance < MIN_MEAN_LUMA) {
            return ValidationResult.Rejected(
                "TOO_DARK",
                "Ảnh quá tối, không nhìn rõ thông tin trên thẻ. Hãy chụp ở nơi đủ ánh sáng hơn."
            )
        }
        if (m.meanLuminance > MAX_MEAN_LUMA || m.overexposedRatio > MAX_OVEREXPOSED_RATIO) {
            return ValidationResult.Rejected(
                "GLARE",
                "Ảnh bị lóa sáng hoặc phản chiếu bóng đèn trên mặt thẻ. Hãy nghiêng nhẹ thẻ tránh lóa rồi chụp lại."
            )
        }
        if (m.blurVariance < MIN_CARD_BLUR) {
            return ValidationResult.Rejected(
                "BLURRY",
                "Ảnh bị nhòe hoặc rung tay. Hãy giữ chắc điện thoại để lấy nét rõ chữ rồi chụp lại."
            )
        }
        return ValidationResult.Ok(Unit)
    }

    fun computeMetricsFromGrayscale(
        gray: IntArray,
        width: Int,
        height: Int,
        origWidth: Int,
        origHeight: Int,
    ): QualityMetrics {
        if (width < 3 || height < 3 || gray.size < width * height) {
            return QualityMetrics(origWidth, origHeight, 0.0, 0.0, 1.0)
        }
        var sumLuma = 0.0
        var overCount = 0
        val total = width * height
        for (i in 0 until total) {
            val v = gray[i]
            sumLuma += v
            if (v > 245) overCount++
        }

        var lapCount = 0
        var lapSum = 0.0
        var lapSqSum = 0.0
        for (y in 1 until height - 1) {
            val row = y * width
            for (x in 1 until width - 1) {
                val idx = row + x
                val lap = (4 * gray[idx] - gray[idx - 1] - gray[idx + 1] - gray[idx - width] - gray[idx + width]).toDouble()
                lapSum += lap
                lapSqSum += lap * lap
                lapCount++
            }
        }
        val meanLap = if (lapCount > 0) lapSum / lapCount else 0.0
        val blurVar = if (lapCount > 0) max(0.0, lapSqSum / lapCount - meanLap * meanLap) else 0.0
        return QualityMetrics(
            origWidth = origWidth,
            origHeight = origHeight,
            blurVariance = blurVar,
            meanLuminance = sumLuma / total,
            overexposedRatio = overCount.toDouble() / total,
        )
    }

    fun checkPhotoQuality(bitmap: Bitmap): ValidationResult<Unit> {
        val origW = bitmap.width
        val origH = bitmap.height
        val cropX = (origW * 0.125f).roundToInt()
        val cropY = (origH * 0.125f).roundToInt()
        val cropW = max(8, (origW * 0.75f).roundToInt().coerceAtMost(origW - cropX))
        val cropH = max(8, (origH * 0.75f).roundToInt().coerceAtMost(origH - cropY))
        val roi = Bitmap.createBitmap(bitmap, cropX, cropY, cropW, cropH)
        val targetW = min(480, roi.width)
        val scale = targetW.toFloat() / roi.width.toFloat()
        val targetH = max(8, (roi.height * scale).roundToInt())
        val scaled = if (targetW < roi.width) {
            Bitmap.createScaledBitmap(roi, targetW, targetH, true).also { roi.recycle() }
        } else {
            roi
        }
        val pixels = IntArray(scaled.width * scaled.height)
        scaled.getPixels(pixels, 0, scaled.width, 0, 0, scaled.width, scaled.height)
        val gray = IntArray(pixels.size) { i ->
            val p = pixels[i]
            ((77 * Color.red(p) + 150 * Color.green(p) + 29 * Color.blue(p)) shr 8)
        }
        val w = scaled.width
        val h = scaled.height
        scaled.recycle()
        return evaluateQualityMetrics(computeMetricsFromGrayscale(gray, w, h, origW, origH))
    }

    fun computeLaplacianForSelfie(bitmap: Bitmap): Double {
        val targetW = min(200, bitmap.width)
        val scale = targetW.toFloat() / max(1, bitmap.width).toFloat()
        val targetH = max(8, (bitmap.height * scale).roundToInt())
        val scaled = Bitmap.createScaledBitmap(bitmap, targetW, targetH, true)
        val pixels = IntArray(scaled.width * scaled.height)
        scaled.getPixels(pixels, 0, scaled.width, 0, 0, scaled.width, scaled.height)
        val gray = IntArray(pixels.size) { i ->
            val p = pixels[i]
            ((77 * Color.red(p) + 150 * Color.green(p) + 29 * Color.blue(p)) shr 8)
        }
        val w = scaled.width
        val h = scaled.height
        scaled.recycle()
        return computeMetricsFromGrayscale(gray, w, h, bitmap.width, bitmap.height).blurVariance
    }

    fun cropFaceToJpegBytes(bitmap: Bitmap, bounds: Rect, maxSide: Int = 480, quality: Int = 85): ByteArray {
        val padX = (bounds.width() * 0.45f).roundToInt()
        val padY = (bounds.height() * 0.50f).roundToInt()
        val left = (bounds.left - padX).coerceIn(0, max(0, bitmap.width - 1))
        val top = (bounds.top - padY).coerceIn(0, max(0, bitmap.height - 1))
        val right = (bounds.right + padX).coerceIn(left + 1, bitmap.width)
        val bottom = (bounds.bottom + padY).coerceIn(top + 1, bitmap.height)
        val cropped = Bitmap.createBitmap(bitmap, left, top, right - left, bottom - top)
        val maxDim = max(cropped.width, cropped.height)
        val finalBmp = if (maxDim > maxSide) {
            val scale = maxSide.toFloat() / maxDim.toFloat()
            Bitmap.createScaledBitmap(
                cropped,
                max(1, (cropped.width * scale).roundToInt()),
                max(1, (cropped.height * scale).roundToInt()),
                true,
            ).also { cropped.recycle() }
        } else {
            cropped
        }
        val out = ByteArrayOutputStream()
        finalBmp.compress(Bitmap.CompressFormat.JPEG, quality, out)
        finalBmp.recycle()
        return out.toByteArray()
    }

    fun parseVietnamCccdQr(raw: String?): ParsedCccdQr? {
        if (raw.isNullOrBlank()) return null
        val parts = raw.trim().split("|")
        if (parts.size < 5) return null
        val id12 = parts[0].trim()
        if (!Regex("^\\d{12}$").matches(id12)) return null
        val province = id12.substring(0, 3).toIntOrNull() ?: return null
        if (province !in 1..96) return null
        val fullName = stripDiacriticsUpper(parts[2]).replace("|", "").trim()
        val dobRaw = parts[3].trim()
        if (!Regex("^\\d{8}$").matches(dobRaw)) return null
        val dd = dobRaw.substring(0, 2).toInt()
        val mm = dobRaw.substring(2, 4).toInt()
        val yyyy = dobRaw.substring(4, 8).toInt()
        val dobIso = validCalendarIso(yyyy, mm, dd) ?: return null
        val sexNorm = stripDiacriticsUpper(parts[4])
        val sex = when {
            sexNorm.contains("NAM") || sexNorm == "M" -> "M"
            sexNorm.contains("NU") || sexNorm == "F" -> "F"
            else -> if (id12[3].digitToInt() % 2 == 0) "M" else "F"
        }
        return ParsedCccdQr(id12, fullName, dobIso, sex)
    }

    fun icaoCheckDigit(value: String): Int? {
        val weights = intArrayOf(7, 3, 1)
        var sum = 0
        for (i in value.indices) {
            val ch = value[i]
            val d = when {
                ch in '0'..'9' -> ch - '0'
                ch in 'A'..'Z' -> ch - 'A' + 10
                ch == '<' -> 0
                else -> return null
            }
            sum += d * weights[i % 3]
        }
        return sum % 10
    }

    private fun validCalendarIso(year: Int, month: Int, day: Int): String? = runCatching {
        if (month !in 1..12 || day !in 1..31) return null
        val iso = "%04d-%02d-%02d".format(Locale.ROOT, year, month, day)
        calendarDateMillis(iso)
        iso
    }.getOrNull()

    private fun id12MatchesBirthAndSex(id12: String, birthDateIso: String, sex: String?): Boolean {
        if (!Regex("^\\d{12}$").matches(id12)) return false
        val g = id12[3].digitToInt()
        val expectedYear = 1900 + (g / 2) * 100 + id12.substring(4, 6).toInt()
        val actualYear = birthDateIso.substring(0, 4).toIntOrNull() ?: return false
        if (expectedYear != actualYear) return false
        val expectedSex = if (g % 2 == 0) "M" else "F"
        if (sex != null && sex != expectedSex) return false
        return true
    }

    private fun hasMrzPattern(rawText: String): Boolean {
        val compact = rawText.uppercase(Locale.ROOT)
            .replace('‹', '<')
            .replace('«', '<')
            .replace(Regex("\\s+"), "")
        return Regex("I[D<]VNM[0-9O]{9}[0-9O]").containsMatchIn(compact)
    }

    fun parseFrontCard(
        ocrText: String,
        qrRaw: String?,
        faceCount: Int,
        todayVietnamIso: String = vietnamDate(),
    ): ValidationResult<FrontCardData> {
        if (hasMrzPattern(ocrText)) {
            return ValidationResult.Rejected(
                "WRONG_SIDE_BACK",
                "Bạn đang chụp nhầm mặt sau. Hãy lật thẻ sang MẶT TRƯỚC có ảnh chân dung và số định danh."
            )
        }

        val normalized = stripDiacriticsUpper(ocrText)
        val parsedQr = parseVietnamCccdQr(qrRaw)
        val hasFrontKeyword = FRONT_KEYWORDS.any { normalized.contains(it) }
        if (!hasFrontKeyword && parsedQr == null) {
            return ValidationResult.Rejected(
                "NOT_VN_CCCD",
                "Không nhận diện được thẻ CCCD Việt Nam trong khung hình. Hãy đặt thẳng mặt trước thẻ vào khung trắng."
            )
        }

        if (faceCount <= 0) {
            return ValidationResult.Rejected(
                "FRONT_NO_FACE",
                "Không thấy ảnh chân dung trên mặt trước CCCD (ảnh bị che, mờ hoặc không phải mặt trước thẻ). Hãy chụp lại rõ cả khuôn mặt trên thẻ."
            )
        }
        if (faceCount > 1) {
            return ValidationResult.Rejected(
                "FRONT_MULTIPLE_FACES",
                "Phát hiện nhiều hơn một khuôn mặt trong ảnh mặt trước. Hãy chỉ đặt mình thẻ CCCD trên nền phẳng rồi chụp lại."
            )
        }

        // Extract 12-digit Vietnamese ID from OCR
        val ocrIds = Regex("\\b(\\d{12})\\b")
            .findAll(ocrText.replace(Regex("[.\\s-]"), " "))
            .map { it.groupValues[1] }
            .filter { (it.substring(0, 3).toIntOrNull() ?: 0) in 1..96 }
            .toList()
        val ocrId12 = ocrIds.firstOrNull()

        if (parsedQr != null && ocrId12 != null && parsedQr.id12 != ocrId12) {
            return ValidationResult.Rejected(
                "FRONT_QR_OCR_MISMATCH",
                "Mã QR và số định danh 12 chữ số trên mặt trước không khớp nhau. Vui lòng chụp lại rõ nét hơn."
            )
        }
        val id12 = parsedQr?.id12 ?: ocrId12 ?: return ValidationResult.Rejected(
            "FRONT_ID_NOT_FOUND",
            "Không đọc được số định danh 12 chữ số trên mặt trước CCCD. Hãy giữ chắc tay và chụp lại rõ chữ."
        )

        val expectedBirthYear = 1900 + (id12[3].digitToInt() / 2) * 100 + id12.substring(4, 6).toInt()
        val expectedSex = if (id12[3].digitToInt() % 2 == 0) "M" else "F"

        val ocrDates = Regex("\\b(\\d{2})[/.-](\\d{2})[/.-]((19|20)\\d{2})\\b")
            .findAll(ocrText)
            .mapNotNull { m ->
                validCalendarIso(
                    m.groupValues[3].toInt(),
                    m.groupValues[2].toInt(),
                    m.groupValues[1].toInt(),
                )
            }
            .filter { it <= todayVietnamIso }
            .toList()
        val ocrDob = ocrDates.firstOrNull { it.startsWith("$expectedBirthYear-") } ?: ocrDates.firstOrNull()

        if (parsedQr != null && ocrDob != null && parsedQr.birthDateIso != ocrDob && ocrDob.startsWith("$expectedBirthYear-")) {
            return ValidationResult.Rejected(
                "FRONT_QR_OCR_MISMATCH",
                "Ngày sinh trên mã QR và trên mặt trước thẻ không khớp nhau. Hãy chụp lại rõ hơn."
            )
        }
        val birthDateIso = parsedQr?.birthDateIso ?: ocrDob ?: return ValidationResult.Rejected(
            "FRONT_DOB_NOT_FOUND",
            "Không đọc được ngày sinh trên mặt trước CCCD. Hãy chụp lại rõ nét hơn."
        )

        if (!id12MatchesBirthAndSex(id12, birthDateIso, expectedSex)) {
            return ValidationResult.Rejected(
                "FRONT_INCONSISTENT",
                "Số định danh CCCD và ngày sinh trên mặt trước không khớp nhau. Hãy chụp lại rõ nét hơn."
            )
        }

        val ocrName = extractNameFromFrontOcr(ocrText)
        val fullName = parsedQr?.fullNameNormalized?.takeIf { it.isNotBlank() } ?: ocrName

        return ValidationResult.Ok(
            FrontCardData(
                id12 = id12,
                birthDateIso = birthDateIso,
                sex = expectedSex,
                fullNameNormalized = fullName,
                hasQr = parsedQr != null,
            )
        )
    }

    private fun extractNameFromFrontOcr(ocrText: String): String? {
        val rawLines = ocrText.lines().map { stripDiacriticsUpper(it) }.filter { it.isNotBlank() }
        for (i in rawLines.indices) {
            val line = rawLines[i]
            if (line.contains("HO VA TEN") || line.contains("FULL NAME")) {
                val afterColon = line.substringAfter(":", "").trim()
                if (looksLikeName(afterColon)) return afterColon
                if (i + 1 < rawLines.size && looksLikeName(rawLines[i + 1])) return rawLines[i + 1]
            }
        }
        return null
    }

    private fun looksLikeName(candidate: String): Boolean {
        if (candidate.length < 5 || candidate.any { it.isDigit() }) return false
        if (FRONT_KEYWORDS.any { candidate.contains(it) }) return false
        val words = candidate.split(" ").filter { it.length >= 2 }
        return words.size >= 2 && words.all { it.all { ch -> ch in 'A'..'Z' } }
    }

    private fun fixNumericOcr(s: String): String = s
        .replace('O', '0')
        .replace('Q', '0')
        .replace('D', '0')
        .replace('I', '1')
        .replace('L', '1')
        .replace('Z', '2')
        .replace('S', '5')
        .replace('G', '6')
        .replace('B', '8')

    fun extractId12FromOpt1(opt1: String?): String? {
        val raw = opt1?.trim()?.uppercase(Locale.ROOT) ?: return null
        val m = Regex("^(\\d{12})(?:<<(\\d)|<{0,3})$").matchEntire(raw) ?: return null
        val id12 = m.groupValues[1]
        val check = m.groupValues[2]
        if (check.isNotEmpty() && icaoCheckDigit(id12)?.toString() != check) return null
        return id12
    }

    fun parseBackCard(
        ocrText: String,
        qrRaw: String?,
        faceCount: Int,
        todayVietnamIso: String = vietnamDate(),
        frontHintId12: String? = null,
    ): ValidationResult<BackCardData> {
        val normalizedAll = stripDiacriticsUpper(ocrText)
        val compactLines = ocrText.uppercase(Locale.ROOT).lineSequence()
            .map { it.replace('‹', '<').replace('«', '<').replace(Regex("\\s+"), "") }
            .filter { it.isNotEmpty() }
            .toList()

        val num = "0-9OQDILZSGB"
        val l1Idx = compactLines.indexOfFirst { Regex("^I[D<]VNM[$num]{9}[$num]").containsMatchIn(it) }
        val l2Idx = compactLines.indexOfFirst { Regex("^[$num]{6}[$num][MF<][$num]{6}[$num]VNM").containsMatchIn(it) }

        if (l1Idx < 0 || l2Idx < 0) {
            val looksFront = faceCount > 0 || normalizedAll.contains("HO VA TEN") || normalizedAll.contains("CAN CUOC CONG DAN")
            return if (looksFront) {
                ValidationResult.Rejected(
                    "WRONG_SIDE_FRONT",
                    "Bạn đang chụp nhầm mặt trước. Hãy lật thẻ sang MẶT SAU có 3 dòng ký tự ở cạnh dưới."
                )
            } else {
                ValidationResult.Rejected(
                    "BACK_MRZ_NOT_FOUND",
                    "Không đọc được 3 dòng ký tự MRZ ở mặt sau CCCD. Hãy đặt thẳng mặt sau vào khung, tránh lóa sáng và chụp lại."
                )
            }
        }

        val rawLine1 = compactLines[l1Idx]
        val rawLine2 = compactLines[l2Idx]
        if (rawLine1.length < 15 || rawLine2.length < 19) {
            return ValidationResult.Rejected(
                "BACK_MRZ_INCOMPLETE",
                "Ba dòng ký tự MRZ mặt sau bị cắt hoặc thiếu ký tự. Hãy chụp lại đầy đủ mặt sau thẻ."
            )
        }

        val docCode = rawLine1.substring(0, 2)
        val issuer = rawLine1.substring(2, 5)
        val doc9 = fixNumericOcr(rawLine1.substring(5, 14))
        val docCheck = fixNumericOcr(rawLine1.substring(14, 15))

        val dob6 = fixNumericOcr(rawLine2.substring(0, 6))
        val dobCheck = fixNumericOcr(rawLine2.substring(6, 7))
        val sexChar = rawLine2[7]
        val expiry6 = fixNumericOcr(rawLine2.substring(8, 14))
        val expiryCheck = fixNumericOcr(rawLine2.substring(14, 15))
        val nationality = rawLine2.substring(15, 18)

        // ML Kit often miscounts the 11 consecutive '<' fillers on line 2 (producing 26..32 chars)
        // or reads a '<' as 'K'/'C'. Extract the composite check digit from the end of line 2
        // instead of slicing rigidly at index 29.
        val line2Tail = rawLine2.substring(18)
        val line2TailTrimmed = line2Tail.trimEnd('<')
        val compositeCheck = line2TailTrimmed.lastOrNull()
            ?.let { fixNumericOcr(it.toString()) }
            ?.takeIf { Regex("^\\d$").matches(it) }
            ?: line2Tail.reversed().firstNotNullOfOrNull { ch ->
                fixNumericOcr(ch.toString()).takeIf { Regex("^\\d$").matches(it) }
            }
            ?: return ValidationResult.Rejected(
                "BACK_MRZ_INCOMPLETE",
                "Không đọc được chữ số kiểm tra ở cuối dòng MRZ thứ 2. Hãy chụp lại mặt sau rõ hơn."
            )

        if ((docCode != "ID" && docCode != "I<") || issuer != "VNM" || nationality != "VNM") {
            return ValidationResult.Rejected(
                "UNSUPPORTED_DOCUMENT",
                "Chỉ hỗ trợ thẻ Căn cước / CCCD gắn chip của Việt Nam."
            )
        }
        if (!Regex("^\\d{9}$").matches(doc9) || !Regex("^\\d{6}$").matches(dob6) || !Regex("^\\d{6}$").matches(expiry6)) {
            return ValidationResult.Rejected(
                "BACK_MRZ_INVALID",
                "Dữ liệu số thẻ hoặc ngày tháng trên MRZ mặt sau bị mờ. Hãy chụp lại rõ nét hơn."
            )
        }
        if (icaoCheckDigit(doc9)?.toString() != docCheck ||
            icaoCheckDigit(dob6)?.toString() != dobCheck ||
            icaoCheckDigit(expiry6)?.toString() != expiryCheck
        ) {
            return ValidationResult.Rejected(
                "BACK_MRZ_FIELD_CHECKSUM",
                "Mã kiểm tra số thẻ / ngày sinh / ngày hết hạn trên MRZ mặt sau không khớp (ảnh có thể bị mờ hoặc lóa). Vui lòng chụp lại."
            )
        }

        val parsedQr = parseVietnamCccdQr(qrRaw)
        val rawOpt1 = rawLine1.substring(15).trimStart('<')
        val ocrOpt1Prefix12 = fixNumericOcr(rawOpt1.take(12))

        // Build candidate 12-digit IDs that end with the already checksum-verified doc9.
        // Every candidate MUST still satisfy the exact ICAO 9303 composite check digit.
        val candidateIds = linkedSetOf<String>()
        if (Regex("^\\d{12}$").matches(ocrOpt1Prefix12) && ocrOpt1Prefix12.endsWith(doc9)) {
            candidateIds += ocrOpt1Prefix12
        }
        if (ocrOpt1Prefix12.length >= 3 && Regex("^\\d{3}$").matches(ocrOpt1Prefix12.take(3))) {
            candidateIds += (ocrOpt1Prefix12.take(3) + doc9)
        }
        if (parsedQr != null && parsedQr.id12.endsWith(doc9)) {
            candidateIds += parsedQr.id12
        }
        if (!frontHintId12.isNullOrBlank() && Regex("^\\d{12}$").matches(frontHintId12) && frontHintId12.endsWith(doc9)) {
            candidateIds += frontHintId12
        }

        val opt2Candidates = buildList {
            add("<<<<<<<<<<<")
            if (rawLine2.length == 30) {
                val literalOpt2 = rawLine2.substring(18, 29)
                if (literalOpt2 != "<<<<<<<<<<<" && literalOpt2.all { it in '0'..'9' || it in 'A'..'Z' || it == '<' }) {
                    add(literalOpt2)
                }
            }
        }

        // Real Vietnamese CCCD line 1 ends with "<<C" where C = icaoCheckDigit(id12).
        // Support both "<<C" (standard real VN CCCD) and "<<<" (filler-only variant),
        // requiring an exact match on the ICAO 9303 composite check digit.
        val verifiedId12 = candidateIds.firstOrNull { cand ->
            val id12Chk = icaoCheckDigit(cand) ?: return@firstOrNull false
            val opt1Variants = listOf("${cand}<<$id12Chk", "${cand}<<<")
            opt1Variants.any { opt1Norm ->
                opt2Candidates.any { opt2 ->
                    val compositeInput = doc9 + docCheck + opt1Norm + dob6 + dobCheck + expiry6 + expiryCheck + opt2
                    icaoCheckDigit(compositeInput)?.toString() == compositeCheck
                }
            }
        }

        if (verifiedId12 == null) {
            return if (candidateIds.isEmpty()) {
                ValidationResult.Rejected(
                    "BACK_ID12_MISSING",
                    "Không đọc đủ 12 chữ số định danh ở dòng MRZ đầu tiên. Hãy chụp lại mặt sau rõ nét hơn."
                )
            } else {
                ValidationResult.Rejected(
                    "BACK_MRZ_COMPOSITE_CHECKSUM",
                    "Mã kiểm tra tổng hợp cuối dòng 2 MRZ mặt sau không khớp. Vui lòng chụp lại rõ cả 3 dòng ký tự."
                )
            }
        }
        val id12 = verifiedId12

        val sex = when (sexChar) {
            'M' -> "M"
            'F' -> "F"
            else -> if (id12[3].digitToInt() % 2 == 0) "M" else "F"
        }
        val birthDateIso = CitizenIdAge.resolveBirthDateIso(dob6, sex, doc9, id12, todayVietnamIso)
            ?: return ValidationResult.Rejected("BACK_DOB_INVALID", "Ngày sinh trên MRZ mặt sau không hợp lệ.")
        val expiryDateIso = validCalendarIso(
            2000 + expiry6.substring(0, 2).toInt(),
            expiry6.substring(2, 4).toInt(),
            expiry6.substring(4, 6).toInt(),
        ) ?: return ValidationResult.Rejected("BACK_EXPIRY_INVALID", "Ngày hết hạn trên MRZ mặt sau không hợp lệ.")

        if (expiryDateIso < todayVietnamIso) {
            return ValidationResult.Rejected(
                "CCCD_EXPIRED",
                "Thẻ CCCD đã hết hạn sử dụng. Vui lòng sử dụng thẻ còn hạn."
            )
        }

        if (parsedQr != null && (parsedQr.id12 != id12 || parsedQr.birthDateIso != birthDateIso)) {
            return ValidationResult.Rejected(
                "BACK_QR_MRZ_MISMATCH",
                "Mã QR và dòng MRZ trên mặt sau không khớp nhau. Hãy kiểm tra lại thẻ."
            )
        }

        val line3Raw = compactLines.drop(l2Idx + 1).firstOrNull { it.contains("<") && it.any { ch -> ch in 'A'..'Z' } }
            ?: compactLines.firstOrNull { it.contains("<<") && !it.startsWith("IDVNM") && !it.startsWith("I<VNM") }
            ?: ""
        val mrzName = line3Raw.replace(Regex("<+"), " ").trim().replace(Regex("\\s+"), " ")

        return ValidationResult.Ok(
            BackCardData(
                doc9 = doc9,
                id12 = id12,
                dob6 = dob6,
                expiry6 = expiry6,
                birthDateIso = birthDateIso,
                expiryDateIso = expiryDateIso,
                sex = sex,
                mrzName = mrzName,
            )
        )
    }

    fun matchFrontAndBack(front: FrontCardData, back: BackCardData): ValidationResult<Unit> {
        if (front.id12 != back.id12) {
            return ValidationResult.Rejected(
                "FRONT_BACK_ID_MISMATCH",
                "Mặt trước và mặt sau không phải cùng một thẻ CCCD (khác số định danh 12 chữ số). Vui lòng chụp lại đúng hai mặt của cùng một thẻ."
            )
        }
        if (front.birthDateIso != back.birthDateIso) {
            return ValidationResult.Rejected(
                "FRONT_BACK_DOB_MISMATCH",
                "Mặt trước và mặt sau không phải cùng một thẻ CCCD (ngày sinh không khớp). Vui lòng chụp lại."
            )
        }
        if (front.sex != back.sex) {
            return ValidationResult.Rejected(
                "FRONT_BACK_SEX_MISMATCH",
                "Thông tin giới tính giữa mặt trước và mặt sau không khớp nhau."
            )
        }
        val frontName = front.fullNameNormalized?.trim().orEmpty()
        val backName = back.mrzName.trim()
        if (frontName.isNotEmpty() && backName.isNotEmpty() && !namesCompatible(frontName, backName)) {
            return ValidationResult.Rejected(
                "FRONT_BACK_NAME_MISMATCH",
                "Họ tên trên mặt trước và mặt sau không khớp nhau. Hãy chụp đúng hai mặt của cùng một thẻ CCCD."
            )
        }
        return ValidationResult.Ok(Unit)
    }

    fun matchChipWithCards(
        front: FrontCardData,
        back: BackCardData,
        chipDoc9: String,
        chipId12: String?,
        chipBirthDateIso: String,
        chipSex: String?,
    ): ValidationResult<Unit> {
        val cleanChipId12 = extractId12FromOpt1(chipId12)
        val idOk = if (cleanChipId12 != null) {
            cleanChipId12 == front.id12 && cleanChipId12 == back.id12
        } else {
            chipDoc9 == back.doc9 && front.id12.endsWith(chipDoc9)
        }
        if (!idOk || chipBirthDateIso != front.birthDateIso || chipBirthDateIso != back.birthDateIso) {
            return ValidationResult.Rejected(
                "CHIP_CARD_MISMATCH",
                "Thẻ CCCD vừa áp NFC KHÔNG KHỚP với ảnh mặt trước và mặt sau bạn vừa chụp. Hãy áp đúng thẻ bạn đã chụp."
            )
        }
        if (!chipSex.isNullOrBlank() && chipSex != back.sex) {
            return ValidationResult.Rejected(
                "CHIP_CARD_MISMATCH",
                "Dữ liệu chip NFC không khớp giới tính với thẻ bạn đã chụp. Hãy áp đúng thẻ."
            )
        }
        return ValidationResult.Ok(Unit)
    }

    internal fun namesCompatible(frontName: String, mrzName: String): Boolean {
        val a = stripDiacriticsUpper(frontName)
        val b = stripDiacriticsUpper(mrzName)
        if (a == b) return true
        // MRZ line 3 truncates long Vietnamese names at 30 chars
        if (a.startsWith(b) && b.length >= 6) return true
        if (b.startsWith(a) && a.length >= 6) return true
        if (levenshtein(a, b) <= 2) return true
        val tokensA = a.split(" ").filter { it.isNotEmpty() }
        val tokensB = b.split(" ").filter { it.isNotEmpty() }
        if (tokensA.size >= 2 && tokensB.size >= 2) {
            val shared = tokensA.count { ta -> tokensB.any { tb -> levenshtein(ta, tb) <= 1 } }
            return shared >= min(tokensA.size, tokensB.size) - 1 && shared >= 2
        }
        return false
    }

    private fun levenshtein(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        var prev = IntArray(b.length + 1) { it }
        var curr = IntArray(b.length + 1)
        for (i in 1..a.length) {
            curr[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                curr[j] = minOf(curr[j - 1] + 1, prev[j] + 1, prev[j - 1] + cost)
            }
            val tmp = prev; prev = curr; curr = tmp
        }
        return prev[b.length]
    }
}
