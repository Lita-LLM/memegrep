package dev.memegrep

import kotlin.math.*

// Large white lettering with a dark outline is often missed or split by DB.
// Find rows of outlined strokes, join the gaps, invert and add a clean margin.
data class Strip(val width:Int,val height:Int,val pixels:IntArray)

fun outlinedText(pixels:IntArray,w:Int,h:Int):List<Strip> {
    if(w<48 || h<48) return emptyList()
    val gray=IntArray(pixels.size) { i ->
        val p=pixels[i]
        minOf(p shr 16 and 255,p shr 8 and 255,p and 255)
    }
    val reach=max(3,w/40)
    val rows=BooleanArray(h)
    for(y in 0 until h) {
        val start=y*w
        var runs=0
        var whites=0
        var dark=false
        var bright=false
        for(x in 0 until w) {
            val v=gray[start+x]
            if(v<90) {
                dark=true
                bright=false
            } else if(v>=190) {
                if(dark && !bright) runs++
                whites++
                dark=false
                bright=true
            }
        }
        rows[y]=runs>=3 && whites in w/12..w*4/5
    }
    val bands=mutableListOf<IntRange>()
    var top=-1
    var bottom=0
    for(y in 0..h) {
        if(y<h && rows[y]) {
            if(top<0) top=y
            bottom=y
        } else if(top>=0 && (y==h || y-bottom>max(2,h/30))) {
            if(bottom-top in max(10,h/18)..h/2 && (top<h/3 || bottom>h*2/3)) bands+=top..bottom
            top=-1
        }
    }
    return bands.sortedByDescending { it.last-it.first }.take(2).mapNotNull { band ->
        val size=band.last-band.first+1
        val start=max(0,band.first-size/4)
        val end=min(h,band.last+1+size/6)
        var left=w
        var right=-1
        for(x in 0 until w) {
            if(band.count { y->gray[y*w+x]>=190 }>=size/8) {
                left=min(left,x)
                right=x
            }
        }
        if(right-left<w/4) return@mapNotNull null
        val pad=max(reach,size/10)
        val width=right-left+1+pad*2
        val height=end-start+pad*2
        val line=IntArray(width*height) { -1 }
        for(y in start until end) for(x in left..right) {
            val l=((217-gray[y*w+x])*4).coerceIn(0,255)
            line[(y-start+pad)*width+x-left+pad]=0xff000000.toInt() or (l*0x010101)
        }
        Strip(width,height,line)
    }
}
