package io.personal.gallery.ui.editor.video

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.opengl.GLES20
import android.opengl.GLUtils
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.Size
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import io.personal.gallery.core.edit.BoxBlur
import io.personal.gallery.core.edit.CanvasMath
import io.personal.gallery.core.edit.CanvasState
import io.personal.gallery.core.edit.MosaicMath
import io.personal.gallery.core.edit.MosaicRegion
import io.personal.gallery.core.edit.MosaicShape
import io.personal.gallery.core.edit.TextItem
import io.personal.gallery.ui.editor.TextRenderer
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Что делает [ComposerEffect]: холст, надписи и мозаика. Время — исходного файла; [trimStartMs] — начало обрезки. */
data class ComposerSpec(
    val canvas: CanvasState,
    val texts: List<TextItem>,
    val mosaics: List<MosaicRegion>,
    val trimStartMs: Long,
)

/**
 * Обработка кадра видео при экспорте (OpenGL ES 2), повторяющая предпросмотр:
 * 1) мозаика — настоящая пикселизация по сетке блоков, привязанной к кадру, с мягким краем маски;
 * 2) холст — кадр выбранного формата, фон из текущего кадра ([BoxBlur.params]: усреднение до 64–480 px и
 *    до трёх проходов блочного размытия по силе; сила 0 — сам кадр без размытия) и само видео в заданном положении;
 * 3) надписи — растр [TextRenderer] в своём интервале времени.
 */
class ComposerEffect(private val spec: ComposerSpec) : GlEffect {
    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram = ComposerProgram(spec, useHdr)
}

private class ComposerProgram(private val spec: ComposerSpec, useHdr: Boolean) : BaseGlShaderProgram(useHdr, 1) {
    private var inW = 0
    private var inH = 0
    private var outW = 0
    private var outH = 0
    private var smallW = 1
    private var smallH = 1

    private var quadProgram = 0
    private var downProgram = 0
    private var blurProgram = 0
    private var blurParams = BoxBlur.params(1f)
    private var mosaicProgram = 0

    private var mosaicTex = 0
    private var mosaicFbo = 0
    private val smallTex = IntArray(2)
    private val smallFbo = IntArray(2)

    private class TextTexture(val item: TextItem, val tex: Int, val left: Float, val top: Float, val width: Float, val height: Float)
    private val textTextures = mutableListOf<TextTexture>()
    private val maskTextures = HashMap<Long, Int>()

    /** Метка первого кадра: по ней определяется, от чего отсчитывает время конвейер (от начала обрезки или файла). */
    private var firstPtsUs = Long.MIN_VALUE

    override fun configure(inputWidth: Int, inputHeight: Int): Size {
        releaseGl()
        inW = inputWidth
        inH = inputHeight
        val (fw, fh) = if (spec.canvas.isIdentity) inputWidth to inputHeight
        else CanvasMath.frameSize(inputWidth, inputHeight, spec.canvas.aspect, even = true)
        outW = fw
        outH = fh
        val (sw, sh) = BoxBlur.smallSize(inputWidth, inputHeight, spec.canvas.blur)
        blurParams = BoxBlur.params(spec.canvas.blur)
        smallW = sw
        smallH = sh
        try {
            quadProgram = program(VERTEX, FRAG_QUAD)
            downProgram = program(VERTEX, FRAG_DOWN)
            blurProgram = program(VERTEX, FRAG_BLUR)
            mosaicProgram = program(VERTEX, FRAG_MOSAIC)
            if (spec.mosaics.isNotEmpty()) {
                mosaicTex = texture(inW, inH)
                mosaicFbo = fbo(mosaicTex)
            }
            for (i in 0..1) {
                smallTex[i] = texture(smallW, smallH)
                smallFbo[i] = fbo(smallTex[i])
            }
            for (t in spec.texts) uploadText(t)
            for (m in spec.mosaics) if (m.shape == MosaicShape.BRUSH) uploadMask(m)
        } catch (e: RuntimeException) {
            throw VideoFrameProcessingException(e)
        }
        return Size(outW, outH)
    }

    override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
        try {
            if (firstPtsUs == Long.MIN_VALUE) firstPtsUs = presentationTimeUs
            val trimUs = spec.trimStartMs * 1000
            // Если конвейер отдаёт метки исходного файла, первая метка близка к началу обрезки.
            val base = if (trimUs > 500_000 && firstPtsUs >= trimUs - 500_000) 0L else trimUs
            val timeMs = (presentationTimeUs + base) / 1000

            val saved = IntArray(1)
            GLES20.glGetIntegerv(GLES20.GL_FRAMEBUFFER_BINDING, saved, 0)
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
            GLES20.glDisable(GLES20.GL_BLEND)

            var source = inputTexId
            val active = spec.mosaics.mapNotNull { r -> MosaicMath.pose(r, timeMs)?.let { r to it } }
            if (active.isNotEmpty() && mosaicFbo != 0) {
                bind(mosaicFbo, inW, inH)
                drawQuad(quadProgram, inputTexId, 0f, 0f, inW.toFloat(), inH.toFloat(), inW, inH, 0f, 1f, 1f, 0f)
                GLES20.glEnable(GLES20.GL_BLEND)
                GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA)
                for ((region, pose) in active) {
                    val b = MosaicMath.bounds(region, pose, inW.toFloat(), inH.toFloat())
                    val l = b.left * inW
                    val t = b.top * inH
                    val r = b.right * inW
                    val btm = b.bottom * inH
                    if (r <= l || btm <= t) continue
                    GLES20.glUseProgram(mosaicProgram)
                    uniform2(mosaicProgram, "uSize", inW.toFloat(), inH.toFloat())
                    uniform1(mosaicProgram, "uBlock", MosaicMath.blockPx(region.block, inW.toFloat(), inH.toFloat()))
                    uniform4(mosaicProgram, "uRect", l, t, r, btm)
                    val mask = maskTextures[region.id]
                    uniformInt(mosaicProgram, "uUseMask", if (mask != null) 1 else 0)
                    bindTexture(mosaicProgram, "uMask", mask ?: inputTexId, 1)
                    bindTexture(mosaicProgram, "uTex", inputTexId, 0)
                    drawRect(mosaicProgram, l, t, r, btm, inW, inH, 0f, 1f, 1f, 0f)
                }
                GLES20.glDisable(GLES20.GL_BLEND)
                source = mosaicTex
            }

            val placement = CanvasMath.placement(inW.toFloat(), inH.toFloat(), outW.toFloat(), outH.toFloat(), spec.canvas)
            val needBlur = !spec.canvas.isIdentity && !placement.covers(outW.toFloat(), outH.toFloat())
            val sharp = BoxBlur.isSharp(spec.canvas.blur)
            if (needBlur && !sharp) {
                // Усреднение до маленького кадра, затем проходы размытия по каждой оси (BoxBlur.params).
                bind(smallFbo[0], smallW, smallH)
                GLES20.glUseProgram(downProgram)
                uniform2(downProgram, "uCell", 1f / smallW, 1f / smallH)
                bindTexture(downProgram, "uTex", source, 0)
                drawRect(downProgram, 0f, 0f, smallW.toFloat(), smallH.toFloat(), smallW, smallH, 0f, 1f, 1f, 0f)
                repeat(blurParams.passes) {
                    blurPass(smallTex[0], smallFbo[1], 1f / smallW, 0f)
                    blurPass(smallTex[1], smallFbo[0], 0f, 1f / smallH)
                }
            }

            bind(saved[0], outW, outH)
            if (needBlur) {
                // Фон закрывает кадр без полей (обрезка по центру), как BlurBackground.drawCover.
                val frameRatio = outW.toFloat() / outH
                val bw = if (sharp) inW.toFloat() else smallW.toFloat()
                val bh = if (sharp) inH.toFloat() else smallH.toFloat()
                val ratio = bw / bh
                var u0 = 0f; var u1 = 1f; var vTop = 0f; var vBottom = 1f
                if (ratio > frameRatio) {
                    val w = bh * frameRatio / bw
                    u0 = (1 - w) / 2; u1 = (1 + w) / 2
                } else {
                    val h = bw / frameRatio / bh
                    vTop = (1 - h) / 2; vBottom = (1 + h) / 2
                }
                // Сила 0 — сам кадр без размытия, в полном разрешении.
                val bg = if (sharp) source else smallTex[0]
                drawQuad(quadProgram, bg, 0f, 0f, outW.toFloat(), outH.toFloat(), outW, outH, u0, 1 - vTop, u1, 1 - vBottom)
            }
            drawQuad(quadProgram, source, placement.left, placement.top, placement.right, placement.bottom, outW, outH, 0f, 1f, 1f, 0f)

            if (textTextures.isNotEmpty()) {
                GLES20.glEnable(GLES20.GL_BLEND)
                GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA)
                for (t in textTextures) {
                    if (!t.item.visibleAt(timeMs)) continue
                    // Растр надписи загружен сверху вниз: v = 0 — верхняя строка.
                    drawQuad(quadProgram, t.tex, t.left, t.top, t.left + t.width, t.top + t.height, outW, outH, 0f, 0f, 1f, 1f)
                }
                GLES20.glDisable(GLES20.GL_BLEND)
            }
            checkGl("drawFrame")
        } catch (e: RuntimeException) {
            throw VideoFrameProcessingException(e, presentationTimeUs)
        }
    }

    override fun release() {
        super.release()
        releaseGl()
    }

    private fun releaseGl() {
        val textures = (listOf(mosaicTex) + smallTex.toList() + textTextures.map { it.tex } + maskTextures.values).filter { it != 0 }
        if (textures.isNotEmpty()) GLES20.glDeleteTextures(textures.size, textures.toIntArray(), 0)
        val fbos = (listOf(mosaicFbo) + smallFbo.toList()).filter { it != 0 }
        if (fbos.isNotEmpty()) GLES20.glDeleteFramebuffers(fbos.size, fbos.toIntArray(), 0)
        for (p in listOf(quadProgram, downProgram, blurProgram, mosaicProgram)) if (p != 0) GLES20.glDeleteProgram(p)
        quadProgram = 0; downProgram = 0; blurProgram = 0; mosaicProgram = 0
        mosaicTex = 0; mosaicFbo = 0
        smallTex.fill(0); smallFbo.fill(0)
        textTextures.clear()
        maskTextures.clear()
    }

    private fun blurPass(src: Int, dstFbo: Int, dx: Float, dy: Float) {
        bind(dstFbo, smallW, smallH)
        GLES20.glUseProgram(blurProgram)
        uniform2(blurProgram, "uStep", dx, dy)
        GLES20.glUniform1f(GLES20.glGetUniformLocation(blurProgram, "uRadius"), blurParams.radius.toFloat())
        bindTexture(blurProgram, "uTex", src, 0)
        drawRect(blurProgram, 0f, 0f, smallW.toFloat(), smallH.toFloat(), smallW, smallH, 0f, 1f, 1f, 0f)
    }

    private fun uploadText(t: TextItem) {
        val bounds = TextRenderer.rotatedBounds(t, outW.toFloat(), outH.toFloat())
        val w = ceil(bounds.width()).toInt().coerceIn(1, 4096)
        val h = ceil(bounds.height()).toInt().coerceIn(1, 4096)
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        try {
            val c = Canvas(bitmap)
            c.translate(-bounds.left, -bounds.top)
            TextRenderer.draw(c, t, outW.toFloat(), outH.toFloat())
            val tex = texture(w, h, bitmap)
            textTextures += TextTexture(t, tex, bounds.left, bounds.top, w.toFloat(), h.toFloat())
        } finally {
            bitmap.recycle()
        }
    }

    /** Маска кисти: мазки в габарите области при scale = 1; при другом масштабе растягивается со сглаживанием. */
    private fun uploadMask(m: MosaicRegion) {
        val (hx, hy) = MosaicMath.brushExtent(m, inW.toFloat(), inH.toFloat())
        val wPx = hx * 2 * inW
        val hPx = hy * 2 * inH
        if (wPx < 1 || hPx < 1) return
        val k = min(1f, 1024f / max(wPx, hPx))
        val w = max(1, (wPx * k).roundToInt())
        val h = max(1, (hPx * k).roundToInt())
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        try {
            val c = Canvas(bitmap)
            val long = max(inW, inH).toFloat()
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = 0xFFFFFFFF.toInt()
                style = Paint.Style.STROKE
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
            }
            for (s in m.strokes) {
                if (s.points.isEmpty()) continue
                paint.strokeWidth = s.width * long * k
                val path = Path()
                fun px(x: Float) = (x + hx) * inW * k
                fun py(y: Float) = (y + hy) * inH * k
                path.moveTo(px(s.points[0].x), py(s.points[0].y))
                if (s.points.size == 1) path.lineTo(px(s.points[0].x) + 0.01f, py(s.points[0].y))
                for (i in 1 until s.points.size) path.lineTo(px(s.points[i].x), py(s.points[i].y))
                c.drawPath(path, paint)
            }
            maskTextures[m.id] = texture(w, h, bitmap)
        } finally {
            bitmap.recycle()
        }
    }

    // --- GL ---

    private fun bind(fbo: Int, w: Int, h: Int) {
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo)
        GLES20.glViewport(0, 0, w, h)
    }

    private fun drawQuad(program: Int, tex: Int, l: Float, t: Float, r: Float, b: Float, w: Int, h: Int,
        u0: Float, v0: Float, u1: Float, v1: Float) {
        GLES20.glUseProgram(program)
        bindTexture(program, "uTex", tex, 0)
        drawRect(program, l, t, r, b, w, h, u0, v0, u1, v1)
    }

    /**
     * Прямоугольник в пикселях цели (y вниз) → NDC. [u0],[v0] — координаты текстуры в левом верхнем углу,
     * [u1],[v1] — в правом нижнем. Атрибут aPx — пиксель цели (y вниз) для шейдеров мозаики.
     */
    private fun drawRect(program: Int, l: Float, t: Float, r: Float, b: Float, w: Int, h: Int,
        u0: Float, v0: Float, u1: Float, v1: Float) {
        fun nx(x: Float) = 2f * x / w - 1f
        fun ny(y: Float) = 1f - 2f * y / h
        val pos = floats(nx(l), ny(b), nx(r), ny(b), nx(l), ny(t), nx(r), ny(t))
        val uv = floats(u0, v1, u1, v1, u0, v0, u1, v0)
        val px = floats(l, b, r, b, l, t, r, t)
        val enabled = listOf(attribute(program, "aPos", pos), attribute(program, "aUv", uv), attribute(program, "aPx", px))
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        // Массивы вершин из памяти приложения не должны оставаться включёнными для программ Media3.
        for (loc in enabled) if (loc >= 0) GLES20.glDisableVertexAttribArray(loc)
    }

    private fun attribute(program: Int, name: String, data: FloatBuffer): Int {
        val loc = GLES20.glGetAttribLocation(program, name)
        if (loc < 0) return loc
        GLES20.glEnableVertexAttribArray(loc)
        GLES20.glVertexAttribPointer(loc, 2, GLES20.GL_FLOAT, false, 0, data)
        return loc
    }

    private fun bindTexture(program: Int, name: String, tex: Int, unit: Int) {
        val loc = GLES20.glGetUniformLocation(program, name)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + unit)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex)
        if (loc >= 0) GLES20.glUniform1i(loc, unit)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
    }

    private fun uniform1(p: Int, name: String, v: Float) = GLES20.glGetUniformLocation(p, name).let { if (it >= 0) GLES20.glUniform1f(it, v) }
    private fun uniform2(p: Int, name: String, a: Float, b: Float) = GLES20.glGetUniformLocation(p, name).let { if (it >= 0) GLES20.glUniform2f(it, a, b) }
    private fun uniform4(p: Int, name: String, a: Float, b: Float, c: Float, d: Float) =
        GLES20.glGetUniformLocation(p, name).let { if (it >= 0) GLES20.glUniform4f(it, a, b, c, d) }
    private fun uniformInt(p: Int, name: String, v: Int) = GLES20.glGetUniformLocation(p, name).let { if (it >= 0) GLES20.glUniform1i(it, v) }

    private fun floats(vararg v: Float): FloatBuffer =
        ByteBuffer.allocateDirect(v.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(v); position(0) }

    private fun texture(w: Int, h: Int, bitmap: Bitmap? = null): Int {
        val ids = IntArray(1)
        GLES20.glGenTextures(1, ids, 0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, ids[0])
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        if (bitmap != null) GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0)
        else GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, h, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
        checkGl("texture")
        return ids[0]
    }

    private fun fbo(tex: Int): Int {
        val ids = IntArray(1)
        GLES20.glGenFramebuffers(1, ids, 0)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, ids[0])
        GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, tex, 0)
        val status = GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        if (status != GLES20.GL_FRAMEBUFFER_COMPLETE) throw IllegalStateException("Буфер кадра не готов: $status")
        return ids[0]
    }

    private fun program(vertex: String, fragment: String): Int {
        fun shader(type: Int, src: String): Int {
            val s = GLES20.glCreateShader(type)
            GLES20.glShaderSource(s, src)
            GLES20.glCompileShader(s)
            val ok = IntArray(1)
            GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0)
            if (ok[0] == 0) {
                val log = GLES20.glGetShaderInfoLog(s)
                GLES20.glDeleteShader(s)
                throw IllegalStateException("Шейдер не скомпилирован: $log")
            }
            return s
        }
        val vs = shader(GLES20.GL_VERTEX_SHADER, vertex)
        val fs = shader(GLES20.GL_FRAGMENT_SHADER, fragment)
        val p = GLES20.glCreateProgram()
        GLES20.glAttachShader(p, vs)
        GLES20.glAttachShader(p, fs)
        GLES20.glLinkProgram(p)
        GLES20.glDeleteShader(vs)
        GLES20.glDeleteShader(fs)
        val ok = IntArray(1)
        GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, ok, 0)
        if (ok[0] == 0) {
            val log = GLES20.glGetProgramInfoLog(p)
            GLES20.glDeleteProgram(p)
            throw IllegalStateException("Программа не собрана: $log")
        }
        return p
    }

    private fun checkGl(where: String) {
        val e = GLES20.glGetError()
        if (e != GLES20.GL_NO_ERROR) throw IllegalStateException("Ошибка OpenGL $e ($where)")
    }

    companion object {
        private const val VERTEX = """
            attribute vec2 aPos;
            attribute vec2 aUv;
            attribute vec2 aPx;
            varying vec2 vUv;
            varying vec2 vPx;
            void main() {
                vUv = aUv;
                vPx = aPx;
                gl_Position = vec4(aPos, 0.0, 1.0);
            }
        """

        private const val FRAG_QUAD = """
            precision highp float;
            uniform sampler2D uTex;
            varying vec2 vUv;
            void main() { gl_FragColor = texture2D(uTex, vUv); }
        """

        /** Усреднение по площади: 8×8 выборок внутри ячейки маленького кадра. */
        private const val FRAG_DOWN = """
            precision highp float;
            uniform sampler2D uTex;
            uniform vec2 uCell;
            varying vec2 vUv;
            void main() {
                vec2 origin = (floor(vUv / uCell)) * uCell;
                vec4 sum = vec4(0.0);
                for (int i = 0; i < 8; i++) {
                    for (int j = 0; j < 8; j++) {
                        sum += texture2D(uTex, origin + (vec2(float(i), float(j)) + 0.5) * uCell / 8.0);
                    }
                }
                gl_FragColor = vec4((sum / 64.0).rgb, 1.0);
            }
        """

        /** Блочное размытие радиусом uRadius ≤ 3 (BoxBlur.params) по одной оси; края — повтор крайнего пикселя. */
        private const val FRAG_BLUR = """
            precision highp float;
            uniform sampler2D uTex;
            uniform vec2 uStep;
            uniform float uRadius;
            varying vec2 vUv;
            void main() {
                vec4 sum = vec4(0.0);
                for (int i = -3; i <= 3; i++) {
                    if (abs(float(i)) <= uRadius) sum += texture2D(uTex, vUv + uStep * float(i));
                }
                gl_FragColor = vec4((sum / (2.0 * uRadius + 1.0)).rgb, 1.0);
            }
        """

        /**
         * Пикселизация: цвет блока — среднее 4×4 выборок в нём; сетка от левого верхнего угла кадра.
         * Край прямоугольника сглажен на 1 пиксель; кисть — по маске.
         */
        private const val FRAG_MOSAIC = """
            precision highp float;
            uniform sampler2D uTex;
            uniform sampler2D uMask;
            uniform vec2 uSize;
            uniform float uBlock;
            uniform vec4 uRect;
            uniform int uUseMask;
            varying vec2 vPx;
            void main() {
                vec2 cell = floor(vPx / uBlock) * uBlock;
                vec4 sum = vec4(0.0);
                for (int i = 0; i < 4; i++) {
                    for (int j = 0; j < 4; j++) {
                        vec2 p = clamp(cell + (vec2(float(i), float(j)) + 0.5) * uBlock / 4.0, vec2(0.5), uSize - 0.5);
                        sum += texture2D(uTex, vec2(p.x / uSize.x, 1.0 - p.y / uSize.y));
                    }
                }
                float a;
                if (uUseMask == 1) {
                    vec2 m = (vPx - uRect.xy) / (uRect.zw - uRect.xy);
                    a = texture2D(uMask, m).a;
                } else {
                    vec2 d = min(vPx - uRect.xy, uRect.zw - vPx);
                    a = clamp(min(d.x, d.y) + 0.5, 0.0, 1.0);
                }
                gl_FragColor = vec4((sum / 16.0).rgb, 1.0) * a;
            }
        """
    }
}
