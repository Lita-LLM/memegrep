package dev.memegrep

import org.junit.Assert.*
import org.junit.Test

class ReaderTest {
    @Test fun catalogueHasAPinnedGraphAndAlphabetForEveryReader() {
        val lock=java.io.File("../tools/models.lock").readLines().associate { line ->
            val (name,url,sha)=line.split(" ")
            assertTrue(url.matches(Regex("https://huggingface[.]co/.+/resolve/[a-f0-9]{40}/.+")))
            assertTrue(sha.matches(Regex("[a-f0-9]{64}")))
            assertFalse(name.startsWith("mobile/"))
            name to sha
        }
        for(k in readers) for(ext in listOf("onnx","yml"))
            assertTrue("${packId(k)}/$k.$ext" in lock)
        assertTrue("ocr/det.onnx" in lock)
    }

    @Test fun logicalOrderPreservesLatinAndNumbers() {
        assertEquals("مرحبا 12.34",logicalText("arabic","12.34 ابحرم"))
        assertEquals("ABC 123",logicalText("arabic","ABC 123"))
        assertEquals("مرحبا",logicalText("arabic","ابحرم"))
    }
    @Test fun dictionaryAndCtc() {
        val letters=alphabetFrom("  character_dict:\n  - 'a'\n  - ''''\n  - 星\n")
        assertEquals(listOf("","a","'","星"," "),letters)
        val ids=listOf(1,1,0,1,4,3)
        val out=FloatArray(ids.size*letters.size) { if(ids[it/letters.size]==it%letters.size) 1f else 0f }
        assertEquals("aa 星",decodeLine("cjk",out,letters))
        assertThrows(IllegalArgumentException::class.java) { decodeLine("cjk",out.copyOf(29),letters) }
    }
    @Test fun readersShareTheDetectorAndKeepTheOldBundle() {
        for(k in extraReaders) {
            assertFalse(packReady(k,true){false})
            assertFalse(packReady(k,false){it==k})
            for(folder in listOf("det","ocr"))
                assertTrue(packReady(k,false){it==k || it==folder})
            assertTrue(packReady(k,true){it==k})
        }
        assertEquals(1,localKeys(readers).count { it=="det" })
    }
}
