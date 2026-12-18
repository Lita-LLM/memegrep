package dev.memegrep

import org.junit.Assert.*
import org.junit.Test

class SearchTest {
    fun score(q:String,s:String,smart:Boolean=true) = Words.score(Words.tokens(q),Words.tokens(s),smart)
    @Test fun similarGlyphs() = assertEquals(listOf("работа","еж"),Words.tokens("рaб0та Ёж"))
    @Test fun wordForms() = assertTrue(score("кот","коты") > 0)
    @Test fun typo() = assertTrue(score("понедельник","понедлеьник") > 0)
    @Test fun phrase() = assertTrue(score("кот устал","кот устал") > score("кот устал","устал наш кот"))
    @Test fun strict() = assertEquals(0.0,score("кот спит","кот",false),0.0)
    @Test fun weakPartial() = assertTrue(score("кот дома","кот дома") > score("кот дома","кот"))
    @Test fun agreement() {
        val r = fuse(listOf(Ranking("a",1.0,listOf(1,1,2)),Ranking("b",1.0,listOf(3,2))))
        assertEquals(2L,r.first().id)
        assertEquals(1,r.last().evidence.size)
    }
    @Test fun weight() = assertEquals(3L, fuse(listOf(Ranking("a",.5,listOf(1)),Ranking("b",1.0,listOf(3)))).first().id)
    @Test fun unit() = assertEquals(1f,floatArrayOf(3f,4f).unit().cosine(floatArrayOf(3f,4f).unit()),.0001f)
}
