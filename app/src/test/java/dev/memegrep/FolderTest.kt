package dev.memegrep

import org.junit.Assert.*
import org.junit.Test

class FolderTest {
    @Test fun selectedTreeMatchesMediaStore() {
        assertEquals(mediaPath("external_primary","Pictures/Memes/","x.jpg"),
            mediaPath("primary","Pictures/Memes","x.jpg"))
        assertEquals(mediaPath("18b1-2209","Memes/","x.gif"),mediaPath("18B1-2209","Memes","x.gif"))
        assertNotEquals(mediaPath("primary","Memes","a.gif"),mediaPath("primary","Backup","a.gif"))
    }
    @Test fun mediaInExplicitHiddenFolder() {
        assertFalse(supportedMedia(".nomedia","image/png"))
        assertFalse(supportedMedia("notes.txt","text/plain"))
        assertFalse(supportedMedia(".trashed-1794882441-cat.png","image/png"))
        assertFalse(supportedMedia(".pending-12255-file.mp4","video/mp4"))
        assertTrue(supportedMedia(".hidden.jpg","image/jpeg"))
        assertTrue(supportedMedia("loop.gif","image/gif"))
        assertTrue(supportedMedia("clip.mp4","video/mp4"))
    }
    @Test fun resolveMediaStoreAndTreePaths() {
        val image=locationFromMedia("external_primary","Pictures/Мемы/","кот #1.jpg")!!
        assertEquals("primary:Pictures/Мемы",image.parentId)
        assertEquals("Pictures/Мемы/кот #1.jpg",image.relative)
        assertEquals(image,locationFromDocument("primary:Pictures/Мемы/кот #1.jpg"))
        val video=locationFromDocument("1AC3-2BC4:.hidden/клипы/test.mp4")!!
        assertEquals("1AC3-2BC4:.hidden/клипы",video.parentId)
        assertEquals(video,locationFromMedia("1ac3-2bc4",".hidden/клипы/","test.mp4"))
        assertEquals("primary:",locationFromDocument("primary:clip.gif")!!.parentId)
        assertEquals("clip.gif",locationFromMedia("external_primary","/","clip.gif")!!.relative)
    }
    @Test fun doNotGuessUnknownOrUnsafePaths() {
        for(id in listOf("primary:","opaque",":a.jpg","primary:Pictures/../file.jpg","primary:/a/1")) {
            assertNull(locationFromDocument(id))
        }
        assertNull(locationFromMedia("external", "DCIM/","x.jpg"))
        assertNull(locationFromMedia("external_primary",null,"x.jpg"))
        assertNull(locationFromMedia("external_primary","Camera/","../x.jpg"))
    }
}
