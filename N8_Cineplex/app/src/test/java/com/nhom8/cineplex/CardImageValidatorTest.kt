package com.nhom8.cineplex

import com.nhom8.cineplex.ui.nfc.CardImageValidator
import com.nhom8.cineplex.ui.nfc.QualityMetrics
import com.nhom8.cineplex.ui.nfc.ValidationResult
import org.junit.Assert.*
import org.junit.Test

class CardImageValidatorTest {
    private val today = "2026-12-06"

    private fun buildValidMrz(
        id12: String = "079208012345",
        dob6: String = "081206",
        sex: Char = 'M',
        expiry6: String = "331206",
        nameLine: String = "NGUYEN<<VAN<AN<<<<<<<<<<<<<<<<",
        withOpt1CheckDigit: Boolean = true,
    ): String {
        val doc9 = id12.substring(3)
        val docCheck = CardImageValidator.icaoCheckDigit(doc9)!!
        val dobCheck = CardImageValidator.icaoCheckDigit(dob6)!!
        val expCheck = CardImageValidator.icaoCheckDigit(expiry6)!!
        val opt1 = if (withOpt1CheckDigit) "${id12}<<${CardImageValidator.icaoCheckDigit(id12)!!}" else "${id12}<<<"
        val opt2 = "<<<<<<<<<<<"
        val line1 = "IDVNM$doc9$docCheck$opt1"
        val compositeInput = "$doc9$docCheck$opt1$dob6$dobCheck$expiry6$expCheck$opt2"
        val composite = CardImageValidator.icaoCheckDigit(compositeInput)!!
        val line2 = "$dob6$dobCheck$sex$expiry6${expCheck}VNM$opt2$composite"
        return "$line1\n$line2\n$nameLine"
    }

    @Test
    fun qualityGateRejectsLowResDarkGlareAndBlurryImages() {
        val good = CardImageValidator.evaluateQualityMetrics(QualityMetrics(1600, 1200, 180.0, 130.0, 0.02))
        assertTrue(good is ValidationResult.Ok)

        val lowRes = CardImageValidator.evaluateQualityMetrics(QualityMetrics(640, 480, 180.0, 130.0, 0.02))
        assertEquals("LOW_RESOLUTION", (lowRes as ValidationResult.Rejected).code)

        val dark = CardImageValidator.evaluateQualityMetrics(QualityMetrics(1600, 1200, 180.0, 28.0, 0.0))
        assertEquals("TOO_DARK", (dark as ValidationResult.Rejected).code)

        val glare = CardImageValidator.evaluateQualityMetrics(QualityMetrics(1600, 1200, 180.0, 160.0, 0.22))
        assertEquals("GLARE", (glare as ValidationResult.Rejected).code)

        val blurry = CardImageValidator.evaluateQualityMetrics(QualityMetrics(1600, 1200, 22.0, 130.0, 0.01))
        assertEquals("BLURRY", (blurry as ValidationResult.Rejected).code)

        // Flat uniform grayscale array yields 0 Laplacian variance -> blurry
        val flatGray = IntArray(64 * 64) { 128 }
        val flatMetrics = CardImageValidator.computeMetricsFromGrayscale(flatGray, 64, 64, 1600, 1200)
        assertTrue(flatMetrics.blurVariance < 1.0)
        assertEquals("BLURRY", (CardImageValidator.evaluateQualityMetrics(flatMetrics) as ValidationResult.Rejected).code)

        // Crisp checkerboard grayscale yields high Laplacian variance -> passes
        val crispGray = IntArray(64 * 64) { idx -> if (((idx / 64) + (idx % 64)) % 2 == 0) 80 else 180 }
        val crispMetrics = CardImageValidator.computeMetricsFromGrayscale(crispGray, 64, 64, 1600, 1200)
        assertTrue(crispMetrics.blurVariance > 1000.0)
        assertTrue(CardImageValidator.evaluateQualityMetrics(crispMetrics) is ValidationResult.Ok)
    }

    @Test
    fun frontCardRejectsWrongSideNonCccdNoFaceAndQrOcrMismatch() {
        // Accidentally capturing back side on Step 1
        val wrongSide = CardImageValidator.parseFrontCard(buildValidMrz(), null, faceCount = 0, todayVietnamIso = today)
        assertEquals("WRONG_SIDE_BACK", (wrongSide as ValidationResult.Rejected).code)

        // Random desk / blank paper
        val notCard = CardImageValidator.parseFrontCard("Xin chao day la ban lam viec", null, faceCount = 0, todayVietnamIso = today)
        assertEquals("NOT_VN_CCCD", (notCard as ValidationResult.Rejected).code)

        // Valid text but missing portrait face on front
        val sampleFrontOcr = """
            CỘNG HÒA XÃ HỘI CHỦ NGHĨA VIỆT NAM
            CĂN CƯỚC CÔNG DÂN
            Số / No.: 079208012345
            Họ và tên / Full name:
            NGUYỄN VĂN AN
            Ngày sinh / Date of birth: 06/12/2008
        """.trimIndent()
        val noFace = CardImageValidator.parseFrontCard(sampleFrontOcr, null, faceCount = 0, todayVietnamIso = today)
        assertEquals("FRONT_NO_FACE", (noFace as ValidationResult.Rejected).code)

        // QR from card B vs OCR from card A
        val mismatchedQr = "079208999999||NGUYEN VAN AN|06122008|Nam|TP HCM|01012023"
        val qrMismatch = CardImageValidator.parseFrontCard(sampleFrontOcr, mismatchedQr, faceCount = 1, todayVietnamIso = today)
        assertEquals("FRONT_QR_OCR_MISMATCH", (qrMismatch as ValidationResult.Rejected).code)

        // Valid front with matching 2021 QR + OCR + 1 portrait face
        val validQr = "079208012345||Nguyễn Văn An|06122008|Nam|TP HCM|01012023"
        val ok = CardImageValidator.parseFrontCard(sampleFrontOcr, validQr, faceCount = 1, todayVietnamIso = today)
        assertTrue(ok is ValidationResult.Ok)
        val front = (ok as ValidationResult.Ok).value
        assertEquals("079208012345", front.id12)
        assertEquals("2008-12-06", front.birthDateIso)
        assertEquals("M", front.sex)
        assertEquals("NGUYEN VAN AN", front.fullNameNormalized)
    }

    @Test
    fun backCardValidatesAllFourCheckDigitsBlocksExpiredCardAndVerifies2024Qr() {
        // Accidentally capturing front side on Step 2
        val wrongSide = CardImageValidator.parseBackCard(
            "CĂN CƯỚC CÔNG DÂN\nHọ và tên: NGUYỄN VĂN AN",
            null,
            faceCount = 1,
            todayVietnamIso = today,
        )
        assertEquals("WRONG_SIDE_FRONT", (wrongSide as ValidationResult.Rejected).code)

        // Tampered composite check digit fails
        val goodMrz = buildValidMrz()
        val lastChar = goodMrz.lines()[1].last()
        val flippedLast = if (lastChar == '0') '1' else '0'
        val badCompositeMrz = goodMrz.lines()[0] + "\n" + goodMrz.lines()[1].dropLast(1) + flippedLast + "\n" + goodMrz.lines()[2]
        val badComposite = CardImageValidator.parseBackCard(badCompositeMrz, null, faceCount = 0, todayVietnamIso = today)
        assertEquals("BACK_MRZ_COMPOSITE_CHECKSUM", (badComposite as ValidationResult.Rejected).code)

        // Expired card (expired 2026-12-05 when today is 2026-12-06)
        val expiredMrz = buildValidMrz(expiry6 = "261205")
        val expired = CardImageValidator.parseBackCard(expiredMrz, null, faceCount = 0, todayVietnamIso = today)
        assertEquals("CCCD_EXPIRED", (expired as ValidationResult.Rejected).code)

        // 2024 back QR mismatch with MRZ fails
        val mismatchedBackQr = "079208999999||NGUYEN VAN AN|06122008|Nam|TP HCM|01012024"
        val qrBad = CardImageValidator.parseBackCard(goodMrz, mismatchedBackQr, faceCount = 0, todayVietnamIso = today)
        assertEquals("BACK_QR_MRZ_MISMATCH", (qrBad as ValidationResult.Rejected).code)

        // Valid back with matching 2024 QR succeeds
        val validBackQr = "079208012345||NGUYEN VAN AN|06122008|Nam|TP HCM|01012024"
        val ok = CardImageValidator.parseBackCard(goodMrz, validBackQr, faceCount = 0, todayVietnamIso = today)
        assertTrue(ok is ValidationResult.Ok)
        val back = (ok as ValidationResult.Ok).value
        assertEquals("079208012345", back.id12)
        assertEquals("2008-12-06", back.birthDateIso)
        assertEquals("2033-12-06", back.expiryDateIso)
        assertEquals("NGUYEN VAN AN", back.mrzName)
    }

    @Test
    fun frontBackAndChipThreeWayCrossMatchBlocksSwappedCards() {
        val frontA = (CardImageValidator.parseFrontCard(
            "CĂN CƯỚC CÔNG DÂN\nSố: 079208012345\nHọ và tên:\nNGUYỄN VĂN AN\nNgày sinh: 06/12/2008",
            "079208012345||Nguyễn Văn An|06122008|Nam|TP HCM|01012023",
            faceCount = 1,
            todayVietnamIso = today,
        ) as ValidationResult.Ok).value

        val backA = (CardImageValidator.parseBackCard(
            buildValidMrz(id12 = "079208012345", dob6 = "081206", sex = 'M', nameLine = "NGUYEN<<VAN<AN<<<<<<<<<<<<<<<<"),
            null,
            faceCount = 0,
            todayVietnamIso = today,
        ) as ValidationResult.Ok).value

        val backB = (CardImageValidator.parseBackCard(
            buildValidMrz(id12 = "079205654321", dob6 = "050510", sex = 'M', nameLine = "TRAN<<MINH<DUC<<<<<<<<<<<<<<<<"),
            null,
            faceCount = 0,
            todayVietnamIso = today,
        ) as ValidationResult.Ok).value

        // Same card A front + back passes
        assertTrue(CardImageValidator.matchFrontAndBack(frontA, backA) is ValidationResult.Ok)

        // Swapped front A + back B fails immediately
        val swapped = CardImageValidator.matchFrontAndBack(frontA, backB)
        assertEquals("FRONT_BACK_ID_MISMATCH", (swapped as ValidationResult.Rejected).code)

        // Same ID & DOB but completely different person's name fails
        val backWrongName = backA.copy(mrzName = "TRAN THI BINH")
        val nameBad = CardImageValidator.matchFrontAndBack(frontA, backWrongName)
        assertEquals("FRONT_BACK_NAME_MISMATCH", (nameBad as ValidationResult.Rejected).code)

        // 3-way check: tapping chip A (both <<C and <<< opt1 formats) passes, tapping chip B fails
        val id12ChkA = CardImageValidator.icaoCheckDigit("079208012345")!!
        assertTrue(
            CardImageValidator.matchChipWithCards(
                frontA, backA,
                chipDoc9 = "208012345",
                chipId12 = "079208012345<<$id12ChkA",
                chipBirthDateIso = "2008-12-06",
                chipSex = "M",
            ) is ValidationResult.Ok
        )
        assertTrue(
            CardImageValidator.matchChipWithCards(
                frontA, backA,
                chipDoc9 = "208012345",
                chipId12 = "079208012345<<<",
                chipBirthDateIso = "2008-12-06",
                chipSex = "M",
            ) is ValidationResult.Ok
        )
        val wrongChip = CardImageValidator.matchChipWithCards(
            frontA, backA,
            chipDoc9 = "205654321",
            chipId12 = "079205654321<<<",
            chipBirthDateIso = "2005-05-10",
            chipSex = "M",
        )
        assertEquals("CHIP_CARD_MISMATCH", (wrongChip as ValidationResult.Rejected).code)
    }

    @Test
    fun backCardHandlesMlKitAngleBracketMiscountsAndOcrNoiseWithoutBreakingCompositeValidation() {
        val canonical = buildValidMrz()
        val lines = canonical.lines()
        val line1 = lines[0]
        val line2 = lines[1]
        val line3 = lines[2]
        val compositeDigit = line2.last()
        val line2Prefix = line2.substring(0, 18) // up to VNM

        // 1. ML Kit drops 1..5 '<' characters on line 2 (lengths 29..25)
        for (fillerCount in listOf(10, 9, 8, 6)) {
            val shortLine2 = line2Prefix + "<".repeat(fillerCount) + compositeDigit
            val res = CardImageValidator.parseBackCard("$line1\n$shortLine2\n$line3", null, 0, today)
            assertTrue("Expected Ok for fillerCount=$fillerCount", res is ValidationResult.Ok)
            assertEquals("079208012345", (res as ValidationResult.Ok).value.id12)
        }

        // 2. ML Kit adds 1..2 extra '<' characters on line 2 (lengths 31..32)
        val longLine2 = line2Prefix + "<".repeat(13) + compositeDigit
        val longRes = CardImageValidator.parseBackCard("$line1\n$longLine2\n$line3", null, 0, today)
        assertTrue(longRes is ValidationResult.Ok)

        // 3. ML Kit misreads '<' inside opt2 as 'K'/'C' and adds a stray trailing '<'
        val noisyLine2 = "${line2Prefix}<<<<K<<<C<<<${compositeDigit}<"
        val noisyRes = CardImageValidator.parseBackCard("$line1\n$noisyLine2\n$line3", null, 0, today)
        assertTrue(noisyRes is ValidationResult.Ok)

        // 4. ML Kit misreads trailing '<<<' on line 1 as 'KK' and misreads one digit in repeated opt1 tail
        val noisyLine1 = line1.substring(0, 15) + "079208012349KK"
        val line1NoiseRes = CardImageValidator.parseBackCard("$noisyLine1\n$line2\n$line3", null, 0, today)
        assertTrue(line1NoiseRes is ValidationResult.Ok)
        assertEquals("079208012345", (line1NoiseRes as ValidationResult.Ok).value.id12)

        // 5. Genuinely tampered composite check digit is STILL rejected even with short filler
        val wrongDigit = if (compositeDigit == '0') '1' else '0'
        val badShortLine2 = line2Prefix + "<".repeat(9) + wrongDigit
        val badRes = CardImageValidator.parseBackCard("$line1\n$badShortLine2\n$line3", null, 0, today)
        assertEquals("BACK_MRZ_COMPOSITE_CHECKSUM", (badRes as ValidationResult.Rejected).code)

        // 6. Both real VN "<<C" (non-zero C) and legacy "<<<" opt1 formats parse cleanly
        val vnRealStyle = buildValidMrz(id12 = "079208012345", withOpt1CheckDigit = true)
        assertNotEquals('0', vnRealStyle.lines()[0].last()) // ensures non-zero id12 check digit
        assertTrue(CardImageValidator.parseBackCard(vnRealStyle, null, 0, today) is ValidationResult.Ok)

        val legacyFillerStyle = buildValidMrz(id12 = "079208012345", withOpt1CheckDigit = false)
        assertTrue(CardImageValidator.parseBackCard(legacyFillerStyle, null, 0, today) is ValidationResult.Ok)

        // 7. Empty corner / desk photo with no MRZ returns BACK_MRZ_NOT_FOUND
        val emptyDesk = CardImageValidator.parseBackCard("", null, 0, today)
        assertEquals("BACK_MRZ_NOT_FOUND", (emptyDesk as ValidationResult.Rejected).code)
    }
}
