package io.personal.gallery.data.face

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import io.personal.gallery.core.FaceGrouping
import io.personal.gallery.core.FaceBounds
import io.personal.gallery.data.smart.SmartAssets
import java.io.Closeable
import java.nio.FloatBuffer
import kotlin.math.*

/** YuNet and SFace via the existing CPU runtime. No file reads except packaged model assets,
 * no persistence, and no UI, networking or access to the owner's media. */
internal class OfflineFaces private constructor(
    private val detection: OrtSession,
    private val feature: OrtSession,
) : Closeable {
    private val env = OrtEnvironment.getEnvironment()
    private val detectorInput = detection.inputNames.single()
    private val embedInput = feature.inputNames.single()
    private val dims = (detection.inputInfo.getValue(detectorInput).info as TensorInfo).shape
    private val h = dims[2].toInt().let { if (it <= 0) 320 else it }
    private val w = dims[3].toInt().let { if (it <= 0) 320 else it }
    init { require(w in 160..1024 && h in 160..1024 && w % 32 == 0 && h % 32 == 0) }
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private data class Face(val box: RectF, val points: FloatArray, val score: Float)
    private fun pixels(b: Bitmap, rgb: Boolean): FloatArray {
        val n = b.width * b.height
        val argb = IntArray(n); b.getPixels(argb, 0, b.width, 0, 0, b.width, b.height)
        val out = FloatArray(3*n)
        for (i in argb.indices) {
            val v = argb[i]; val r = ((v ushr 16) and 255).toFloat(); val g = ((v ushr 8) and 255).toFloat(); val blue = (v and 255).toFloat()
            out[i] = if (rgb) r else blue; out[i+n] = g; out[i+2*n] = if (rgb) blue else r
        }
        return out
    }
    private fun flatten(result: OrtSession.Result, name: String): FloatArray {
        val value = result.get(name).orElseThrow { IllegalStateException("Неподдерживаемая модель детектора") } as OnnxTensor
        val buf = value.floatBuffer; val arr = FloatArray(buf.remaining()); buf.get(arr); return arr
    }
    private fun detect(src: Bitmap): List<Face> {
        val scale = min(w.toFloat()/src.width, h.toFloat()/src.height)
        val target = Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888)
        val x0 = (w-src.width*scale)*.5f; val y0 = (h-src.height*scale)*.5f
        val input = try { Canvas(target).drawBitmap(src,null,RectF(x0,y0,x0+src.width*scale,y0+src.height*scale),paint); pixels(target,false) } finally { target.recycle() }
        val candidates = mutableListOf<Face>()
        OnnxTensor.createTensor(env,FloatBuffer.wrap(input),longArrayOf(1,3,h.toLong(),w.toLong())).use { t ->
            detection.run(mapOf(detectorInput to t)).use { result ->
                for (s in listOf(8,16,32)) {
                    val cols = w/s; val n = cols*(h/s)
                    val cls = flatten(result,"cls_"+s); val obj = flatten(result,"obj_"+s); val box=flatten(result,"bbox_"+s); val kpt = flatten(result,"kps_"+s)
                    require(cls.size == n && obj.size == n && box.size == 4*n && kpt.size == 10*n)
                    for (i in 0 until n) {
                        val score=sqrt(cls[i].coerceIn(0f,1f)*obj[i].coerceIn(0f,1f))
                        if (!score.isFinite() || score < .88f) continue
                        val c=i%cols; val r=i/cols; val off=4*i; val cx=(c+box[off])*s; val cy=(r+box[off+1])*s
                        val bw=exp(box[off+2])*s; val bh=exp(box[off+3])*s
                        if (!bw.isFinite() || !bh.isFinite() || min(bw,bh) < 14f) continue
                        val landmarks = FloatArray(10) { j -> if(j%2==0) ((c+kpt[10*i+j])*s-x0)/scale else ((r+kpt[10*i+j])*s-y0)/scale }
                        if (landmarks.any { !it.isFinite() }) continue
                        candidates.add(Face(RectF(cx-bw/2,cy-bh/2,cx+bw/2,cy+bh/2),landmarks,score))
                    }
                }
            }
        }
        val out=mutableListOf<Face>()
        for (face in candidates.sortedByDescending { it.score }) {
            if (out.none { prior ->
                val a=face.box; val b=prior.box
                val intersection=max(0f,min(a.right,b.right)-max(a.left,b.left))*max(0f,min(a.bottom,b.bottom)-max(a.top,b.top))
                intersection > .30f*(a.width()*a.height()+b.width()*b.height()-intersection)
            }) out.add(face)
        }
        return out
    }
    private val template = floatArrayOf(38.2946f,51.6963f,73.5318f,51.5014f,56.0252f,71.7366f,41.5493f,92.3655f,70.7299f,92.2041f)
    /** Least-squares similarity transform, source landmarks to the canonical 112px frame. */
    private fun align(src: Bitmap, pts: FloatArray): Bitmap? {
        var sx=0f;var sy=0f;var tx=0f;var ty=0f
        for(i in 0..4){sx+=pts[2*i]/5f;sy+=pts[2*i+1]/5f;tx+=template[2*i]/5f;ty+=template[2*i+1]/5f}
        var den=0f;var aa=0f;var bb=0f
        for(i in 0..4){val x=pts[2*i]-sx;val y=pts[2*i+1]-sy;val u=template[2*i]-tx;val v=template[2*i+1]-ty
          den+=x*x+y*y; aa+=x*u+y*v; bb+=x*v-y*u}
        if(den < 1f || !den.isFinite()) return null
        val a=aa/den;val b=bb/den
        val m=Matrix().apply{setValues(floatArrayOf(a,-b,tx-a*sx+b*sy,b,a,ty-b*sx-a*sy,0f,0f,1f))}
        return Bitmap.createBitmap(112,112,Bitmap.Config.ARGB_8888).also { Canvas(it).drawBitmap(src,m,paint) }
    }
    data class Observation(val descriptor: FloatArray, val bounds: FaceBounds)
    fun descriptors(src: Bitmap): List<FloatArray> = observations(src).map { it.descriptor }

    fun observations(src: Bitmap): List<Observation> = detect(src).mapNotNull { face ->
        val crop = align(src,face.points) ?: return@mapNotNull null
        val input = try { pixels(crop,true) } finally { crop.recycle() }
        OnnxTensor.createTensor(env,FloatBuffer.wrap(input),longArrayOf(1,3,112,112)).use { t ->
            feature.run(mapOf(embedInput to t)).use { result ->
                val buf=(result[0] as OnnxTensor).floatBuffer
                require(buf.remaining()==128)
                val vector = FaceGrouping.normalize(FloatArray(128).also { buf.get(it) }) ?: return@mapNotNull null
                val scale = min(w.toFloat()/src.width, h.toFloat()/src.height)
                val x0 = (w-src.width*scale)*.5f
                val y0 = (h-src.height*scale)*.5f
                val box = FaceBounds(
                    ((face.box.left-x0)/scale/src.width).coerceIn(0f,1f),
                    ((face.box.top-y0)/scale/src.height).coerceIn(0f,1f),
                    ((face.box.right-x0)/scale/src.width).coerceIn(0f,1f),
                    ((face.box.bottom-y0)/scale/src.height).coerceIn(0f,1f),
                )
                if (box.crop(src.width,src.height) == null) null else Observation(vector,box)
            }
        }
    }
    override fun close() { try { feature.close() } finally { detection.close() } }
    companion object {
        fun open(context: Context): OfflineFaces {
            val d=SmartAssets.session(context,"models/face_yunet.onnx",threads=1)
            return try {
                val f=SmartAssets.session(context,"models/face_sface_int8.onnx",threads=1)
                try { OfflineFaces(d,f) } catch(e: Exception){f.close();throw e}
            } catch(e: Exception){d.close();throw e}
        }
    }
}
