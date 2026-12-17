package dev.memegrep

import org.junit.Assert.*
import org.junit.Test

class IntegrationTest {
    @Test fun sharingAdvertisesOnlyTheCommonMimeType() {
        assertEquals("image/jpeg",commonType(listOf("image/jpeg","image/jpeg")))
        assertEquals("image/*",commonType(listOf("image/jpeg","image/png")))
        assertEquals("video/*",commonType(listOf("video/mp4","video/webm")))
        assertEquals("*/*",commonType(listOf("video/mp4","image/png")))
        assertThrows(IllegalArgumentException::class.java) { commonType(emptyList()) }
    }

    @Test fun undoRequiresTheSameUntouchedFile() {
        val old=FileStamp(123456,987,55)
        assertTrue(mayRestore(old,old))
        assertFalse(mayRestore(old,old.copy(size=988)))
        assertFalse(mayRestore(old,old.copy(inode=56)))
        assertFalse(mayRestore(old,old.copy(time=98765)))
    }

    @Test fun pickerRespectsBothMimeFilters() {
        val allowed=listOf("image/jpeg","video/*")
        assertTrue(matchesPicker("image/jpeg","image/*",allowed))
        assertFalse(matchesPicker("image/gif","image/*",allowed))
        assertFalse(matchesPicker("video/mp4","image/*",allowed))
        assertTrue(matchesPicker("video/mp4","*/*",allowed))
        assertFalse(matchesPicker("text/plain","*/*",emptyList()))
    }
}
