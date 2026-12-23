package io.personal.gallery.data.face

import android.graphics.*
import kotlin.math.*

/** Procedural QA faces, entirely fabricated here: no camera, downloads, photos or real identities. */
internal object ProceduralPortraits {
    fun render(person: Int, tilt: Float): Bitmap {
        val b=Bitmap.createBitmap(320,384,Bitmap.Config.ARGB_8888)
        val c=Canvas(b); c.drawColor(Color.rgb(114,122,128));c.save();c.rotate(tilt,160f,182f)
        val p=Paint(Paint.ANTI_ALIAS_FLAG)
        fun col(s:String)=Color.parseColor(s)
        fun oval(l:Float,t:Float,r:Float,bt:Float,s:String) {p.shader=null;p.color=col(s);c.drawOval(l,t,r,bt,p)}
        fun shape(s:String, func:Path.()->Unit){p.shader=null;p.color=col(s);c.drawPath(Path().apply(func),p)}
        val wide=if(person==0)1f else .88f; c.scale(wide,1f,160f,182f)
        val skin=if(person==0)"#e2af88" else "#aa7455"; val shadow=if(person==0)"#996d53" else "#744939"
        shape("#344456"){moveTo(28f,384f);quadTo(42f,326f,119f,314f);lineTo(205f,314f);quadTo(288f,333f,301f,384f);close()}
        oval(122f,250f,200f,334f,shadow)
        oval(54f,134f,85f,211f,shadow);oval(236f,134f,267f,211f,shadow)
        val head=Path().apply {moveTo(160f,37f);cubicTo(225f,34f,251f,90f,246f,159f);cubicTo(242f,228f,218f,277f,169f,294f);quadTo(144f,300f,119f,278f);cubicTo(80f,246f,65f,202f,68f,143f);cubicTo(65f,76f,97f,40f,160f,37f);close()}
        p.color=Color.WHITE;p.shader=RadialGradient(135f,139f,166f,intArrayOf(col(skin),col(skin),col(shadow)),floatArrayOf(0f,.52f,1f),Shader.TileMode.CLAMP)
        c.drawPath(head,p);p.shader=null
        shape(if(person==0)"#372920" else "#201c1a"){moveTo(65f,156f);cubicTo(39f,10f,138f,9f,177f,24f);cubicTo(246f,11f,268f,96f,247f,161f);quadTo(230f,152f,227f,98f);quadTo(195f,94f,170f,72f);quadTo(130f,91f,87f,99f);lineTo(76f,158f);close()}
        val y=if(person==0)148f else 154f
        for(side in listOf(-1,1)){
            val x=160f+side*(if(person==0)40f else 34f)
            oval(x-25,y-15,x+24,y+12,shadow)
            shape("#e5d6c6"){moveTo(x-23,y);quadTo(x-2,y-19,x+22,y-1);quadTo(x+3,y+14,x-23,y);close()}
            oval(x-8,y-9,x+8,y+7,if(person==0)"#5f5545" else "#514437");oval(x-4,y-6,x+4,y+3,"#25221f");oval(x-1,y-6,x+2,y-3,"#f1e9e3")
            shape("#46352c"){moveTo(x-25,y-19);quadTo(x-8,y-35,x+22,y-25);lineTo(x+22,y-19);quadTo(x+1,y-25,x-25,y-17);close()}
        }
        shape(shadow){moveTo(159f,y+4);quadTo(152f,179f,143f,195f);quadTo(147f,207f,164f,207f);quadTo(178f,206f,181f,197f);quadTo(173f,187f,173f,182f);quadTo(176f,200f,161f,200f);quadTo(150f,199f,150f,194f);close()}
        oval(146f,198f,154f,202f,"#604438");oval(170f,197f,177f,201f,"#604438")
        shape(if(person==0)"#9b6158" else "#88524b"){moveTo(129f,238f);quadTo(147f,227f,158f,231f);quadTo(169f,226f,190f,236f);quadTo(163f,250f,129f,238f);close()}
        shape("#653f37"){moveTo(129f,237f);quadTo(160f,240f,190f,235f);quadTo(162f,245f,129f,237f);close()}
        if(person!=0){shape("#41362e"){moveTo(84f,206f);quadTo(104f,275f,136f,280f);quadTo(157f,267f,179f,281f);quadTo(218f,264f,232f,206f);quadTo(227f,278f,169f,299f);quadTo(114f,307f,84f,232f);close()}}
        c.restore();return b
    }
}
