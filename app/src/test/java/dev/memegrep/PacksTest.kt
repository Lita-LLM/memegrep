package dev.memegrep

import org.junit.Assert.*
import org.junit.Test

class PacksTest {
    @Test fun liteUsesExistingPackagesAndWaitsForMissingModels() {
        val keys=listOf("clip","eslav","cyrillic","det","mobile","siglip","caption")
        fun ready(vararg installed:String)=keys.filter { k->packReady(k,false) { it in installed } }
        assertEquals(listOf("caption"),ready())
        assertEquals(listOf("eslav","cyrillic","det","caption"),ready("ocr"))
        assertEquals(keys,ready("clip","ocr","mobile","siglip"))
    }
    @Test fun fullBuildOnlyBundlesCorePacks() {
        for(k in listOf("clip","det","eslav","cyrillic")) assertTrue(packReady(k,true) { false })
        for(k in listOf("mobile","siglip")) assertFalse(packReady(k,true) { false })
    }
}
