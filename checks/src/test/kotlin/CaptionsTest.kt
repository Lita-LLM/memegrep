package dev.memegrep

import java.awt.*
import java.awt.image.BufferedImage
import org.junit.Assert.*
import org.junit.Test

class CaptionsTest {
    @Test fun solidBackground() {
        assertTrue(outlinedText(IntArray(128*128) { -1 },128,128).isEmpty())
    }
    @Test fun outlineAtEdge() {
        val image=BufferedImage(400,400,BufferedImage.TYPE_INT_RGB)
        val g=image.createGraphics()
        g.color=Color(96,134,42)
        g.fillRect(0,0,400,400)
        g.font=Font("SansSerif",Font.BOLD,88)
        val line=g.font.createGlyphVector(g.fontRenderContext,"ГОЙДА").getOutline(24f,383f)
        g.stroke=BasicStroke(10f)
        g.color=Color.BLACK
        g.draw(line)
        g.color=Color.WHITE
        g.fill(line)
        g.dispose()
        val strip=outlinedText(image.getRGB(0,0,400,400,null,0,400),400,400).single()
        assertTrue(strip.width>300)
        assertTrue(strip.pixels.first()==-1)
        assertTrue(strip.pixels.any { it==Color.BLACK.rgb })
    }
}
