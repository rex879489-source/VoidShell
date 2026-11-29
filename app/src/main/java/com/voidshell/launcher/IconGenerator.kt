package com.voidshell.launcher

import android.graphics.*
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs

object IconGenerator {

    fun generateDefaultIcon(name: String, outFile: File) {
        val size = 256
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)

        val hash = abs(name.hashCode())
        val hue1 = (hash % 360).toFloat()
        val hue2 = ((hash + 55) % 360).toFloat()

        val c1 = Color.HSVToColor(floatArrayOf(hue1, 0.72f, 0.24f))
        val c2 = Color.HSVToColor(floatArrayOf(hue2, 0.85f, 0.42f))

        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(0f, 0f, size.toFloat(), size.toFloat(), c1, c2, Shader.TileMode.CLAMP)
        }
        canvas.drawRoundRect(RectF(0f, 0f, size.toFloat(), size.toFloat()), 64f, 64f, bgPaint)

        val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 3f
            color = Color.argb(55, 255, 255, 255)
        }
        canvas.drawRoundRect(RectF(6f, 6f, size - 6f, size - 6f), 58f, 58f, ringPaint)

        val words = name.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        val letters = when {
            words.size >= 2 -> "${words[0][0]}${words[1][0]}".uppercase()
            words.size == 1 -> words[0].take(2).uppercase()
            else -> "AP"
        }

        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 94f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        val fm = textPaint.fontMetrics
        val y = size / 2f - (fm.ascent + fm.descent) / 2f
        canvas.drawText(letters, size / 2f, y, textPaint)

        outFile.parentFile?.mkdirs()
        FileOutputStream(outFile).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bmp.recycle()
    }

    fun saveScaledBitmap(input: Bitmap, outFile: File) {
        val size = 256
        val scaled = Bitmap.createScaledBitmap(input, size, size, true)
        outFile.parentFile?.mkdirs()
        FileOutputStream(outFile).use { scaled.compress(Bitmap.CompressFormat.PNG, 95, it) }
        if (scaled != input) scaled.recycle()
    }
}
