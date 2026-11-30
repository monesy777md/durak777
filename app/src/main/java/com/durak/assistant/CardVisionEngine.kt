package com.durak.assistant

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Rect
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import org.opencv.android.OpenCVLoader
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.Mat
import org.opencv.imgproc.Imgproc
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs

data class VisionFrameResult(
    val trumpCard: Card?,
    val myHand: List<Card>,
    val tableCards: List<Card>,
    val isStable: Boolean
)

class CardVisionEngine(private val context: Context) {

    private val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    private val templates = mutableMapOf<Card, Mat>()
    private var lastSignature: String = ""
    private var stableCounter: Int = 0

    val loadedTemplateCount: Int get() = templates.size

    init {
        OpenCVLoader.initLocal()
        loadAllTemplates()
    }

    private fun loadAllTemplates() {
        templates.clear()
        try {
            val assetList = context.assets.list("templates") ?: emptyArray()
            for (fileName in assetList) {
                if (fileName.endsWith(".png")) {
                    val base = fileName.removeSuffix(".png")
                    val card = Card.FULL_36_DECK.find { it.assetKey == base }
                    if (card != null) {
                        context.assets.open("templates/$fileName").use { stream ->
                            val bmp = BitmapFactory.decodeStream(stream)
                            if (bmp != null) {
                                templates[card] = bitmapToGrayMat(bmp)
                                bmp.recycle()
                            }
                        }
                    }
                }
            }
        } catch (_: Exception) {
        }

        val dir = File(context.filesDir, "card_templates")
        if (dir.exists()) {
            for (card in Card.FULL_36_DECK) {
                val f = File(dir, "${card.assetKey}.png")
                if (f.exists()) {
                    val bmp = BitmapFactory.decodeFile(f.absolutePath)
                    if (bmp != null) {
                        templates[card] = bitmapToGrayMat(bmp)
                        bmp.recycle()
                    }
                }
            }
        }
    }

    fun saveCardTemplate(card: Card, cornerBitmap: Bitmap) {
        val dir = File(context.filesDir, "card_templates").apply { mkdirs() }
        val file = File(dir, "${card.assetKey}.png")
        FileOutputStream(file).use { out ->
            cornerBitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
        templates[card] = bitmapToGrayMat(cornerBitmap)
    }

    private fun bitmapToGrayMat(bmp: Bitmap): Mat {
        val rgba = Mat()
        Utils.bitmapToMat(bmp, rgba)
        val gray = Mat()
        Imgproc.cvtColor(rgba, gray, Imgproc.COLOR_RGBA2GRAY)
        rgba.release()
        return gray
    }

    fun processFrame(
        screen: Bitmap,
        trumpRoi: RoiRect,
        tableRoi: RoiRect,
        handRoi: RoiRect
    ): VisionFrameResult {
        val trumpCards = detectCardsInZone(screen, trumpRoi, maxCards = 1)
        val tableCards = detectCardsInZone(screen, tableRoi, maxCards = 12)
        val handCards = detectCardsInZone(screen, handRoi, maxCards = 18)

        val trump = trumpCards.firstOrNull()
        val sig = "${trump?.label}|${handCards.sorted().joinToString(",")}\vert{}${tableCards.sorted().joinToString(",")}"
        if (sig == lastSignature) {
            stableCounter++
        } else {
            lastSignature = sig
            stableCounter = 1
        }

        return VisionFrameResult(
            trumpCard = trump,
            myHand = handCards.distinct(),
            tableCards = tableCards.distinct(),
            isStable = stableCounter >= 2
        )
    }

    private fun detectCardsInZone(screen: Bitmap, roi: RoiRect, maxCards: Int): List<Card> {
        val x = (roi.leftPct * screen.width).toInt().coerceIn(0, screen.width - 10)
        val y = (roi.topPct * screen.height).toInt().coerceIn(0, screen.height - 10)
        val w = ((roi.rightPct - roi.leftPct) * screen.width).toInt().coerceIn(10, screen.width - x)
        val h = ((roi.bottomPct - roi.topPct) * screen.height).toInt().coerceIn(10, screen.height - y)

        val crop = Bitmap.createBitmap(screen, x, y, w, h)
        return try {
            if (templates.size >= 36) {
                detectViaTemplates(crop, maxCards)
            } else {
                val auto = detectViaAutoOcrAndGeometry(crop, maxCards)
                if (auto.isNotEmpty()) auto else detectViaTemplates(crop, maxCards)
            }
        } finally {
            crop.recycle()
        }
    }

    private fun detectViaAutoOcrAndGeometry(zone: Bitmap, maxCards: Int): List<Card> {
        val detected = mutableListOf<Pair<Int, Card>>()
        try {
            val scaled = Bitmap.createScaledBitmap(zone, zone.width * 2, zone.height * 2, true)
            val input = InputImage.fromBitmap(scaled, 0)
            val visionText = Tasks.await(recognizer.process(input))

            for (block in visionText.textBlocks) {
                for (line in block.lines) {
                    for (el in line.elements) {
                        val raw = el.text.uppercase().trim()
                        val box = el.boundingBox
                        val rank = parseRankToken(raw)
                        if (box != null && rank != null) {
                            val suit = classifySuitBelowRank(scaled, box)
                            if (suit != null) {
                                detected.add(box.left to Card(rank, suit))
                            }
                        }
                    }
                }
            }
            scaled.recycle()
        } catch (_: Exception) {
        }

        return detected
            .sortedBy { it.first }
            .map { it.second }
            .distinct()
            .take(maxCards)
    }

    private fun parseRankToken(token: String): Rank? {
        val clean = token.replace("O", "0").replace("I", "1").replace("L", "1")
        return when {
            clean.startsWith("10") -> Rank.TEN
            clean.startsWith("6") -> Rank.SIX
            clean.startsWith("7") -> Rank.SEVEN
            clean.startsWith("8") -> Rank.EIGHT
            clean.startsWith("9") -> Rank.NINE
            clean.startsWith("J") || clean.startsWith("В") -> Rank.JACK
            clean.startsWith("Q") || clean.startsWith("Д") -> Rank.QUEEN
            clean.startsWith("K") || clean.startsWith("К") -> Rank.KING
            clean.startsWith("A") || clean.startsWith("Т") -> Rank.ACE
            else -> null
        }
    }

    private fun classifySuitBelowRank(bmp: Bitmap, rankBox: Rect): Suit? {
        val padX = (rankBox.width() * 0.25f).toInt()
        val sx = (rankBox.left - padX).coerceIn(0, bmp.width - 4)
        val sy = (rankBox.bottom + 1).coerceIn(0, bmp.height - 4)
        val sw = (rankBox.width() + padX * 2).coerceIn(4, bmp.width - sx)
        val sh = (rankBox.height() * 1.25f).toInt().coerceIn(4, bmp.height - sy)

        var redPixels = 0
        var blackPixels = 0
        val mask = BooleanArray(sw * sh)

        for (yy in 0 until sh) {
            for (xx in 0 until sw) {
                val c = bmp.getPixel(sx + xx, sy + yy)
                val r = Color.red(c)
                val g = Color.green(c)
                val b = Color.blue(c)
                val isRed = (r > 135 && r > g + 45 && r > b + 45)
                val isBlack = (r < 95 && g < 95 && b < 95)
                if (isRed) {
                    redPixels++
                    mask[yy * sw + xx] = true
                } else if (isBlack) {
                    blackPixels++
                    mask[yy * sw + xx] = true
                }
            }
        }

        if (redPixels + blackPixels < 8) return null
        val isRedSuit = redPixels > blackPixels

        var topWidthSum = 0
        var bottomWidthSum = 0
        val midY = sh / 2
        for (yy in 0 until sh) {
            var minX = sw
            var maxX = -1
            for (xx in 0 until sw) {
                if (mask[yy * sw + xx]) {
                    if (xx < minX) minX = xx
                    if (xx > maxX) maxX = xx
                }
            }
            val rowW = if (maxX >= minX) (maxX - minX + 1) else 0
            if (yy < midY) topWidthSum += rowW else bottomWidthSum += rowW
        }

        return if (isRedSuit) {
            if (topWidthSum > bottomWidthSum * 1.18) Suit.HEARTS else Suit.DIAMONDS
        } else {
            if (topWidthSum >= bottomWidthSum * 0.95) Suit.CLUBS else Suit.SPADES
        }
    }

    private fun detectViaTemplates(zone: Bitmap, maxCards: Int): List<Card> {
        if (templates.isEmpty()) return emptyList()
        val zoneGray = bitmapToGrayMat(zone)
        val matches = mutableListOf<Triple<Int, Float, Card>>()

        for ((card, tpl) in templates) {
            if (tpl.cols() < zoneGray.cols() && tpl.rows() < zoneGray.rows()) {
                val res = Mat()
                Imgproc.matchTemplate(zoneGray, tpl, res, Imgproc.TM_CCOEFF_NORMED)
                val mm = Core.minMaxLoc(res)
                if (mm.maxVal >= 0.78) {
                    matches.add(Triple(mm.maxLoc.x.toInt(), mm.maxVal.toFloat(), card))
                }
                res.release()
            }
        }
        zoneGray.release()

        val filtered = mutableListOf<Pair<Int, Card>>()
        for (m in matches.sortedByDescending { it.second }) {
            if (filtered.none { abs(it.first - m.first) < 22 }) {
                filtered.add(m.first to m.third)
            }
        }
        return filtered.sortedBy { it.first }.map { it.second }.take(maxCards)
    }
}
