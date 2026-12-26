package dev.aigw.gateway

import org.junit.Assert.*
import org.junit.Test

class ImageEditTest {
    private fun part(name: String, value: String) = "--b\r\nContent-Disposition: form-data; name=\"$name\"\r\n\r\n$value\r\n"
    private val image = part("image", "\u0000ÿ\r\nContent-Disposition: form-data; name=\"model\"\r\n\r\nother/fake\r\n--b_\u0082")
    private val end = "--b--\r\n"
    private fun raw(body: String) = body.toByteArray(Charsets.ISO_8859_1)

    @Test fun boundaryParameter() {
        assertEquals("b", ImageEdit.boundary("multipart/form-data; boundary=b"))
        assertEquals("b", ImageEdit.boundary("Multipart/Form-Data; boundary=\"b\""))
        assertNull(ImageEdit.boundary("multipart/form-data"))
        assertNull(ImageEdit.boundary("application/json; boundary=b"))
    }

    @Test fun onlyTheRealModelFieldChanges() {
        val prompt = part("prompt", "mengma/gpt-image-2")
        val request = raw(image + part("model", "mengma/gpt-image-2.6") + prompt + end)
        val expected = raw(image + part("model", "gpt-image-2.6") + prompt + end)
        assertArrayEquals(expected, ImageEdit.prepare("b", request))
        assertNull(ImageEdit.prepare("foreign", request))
    }

    @Test fun rejectsMalformedParts() {
        val model = part("model", "mengma/gpt-image-2")
        for (body in listOf(image + end, model + end, image + model, image + model + model + end,
            image + part("model", "mengma/") + end, image + part("model", "other/name") + end)) {
            assertNull(ImageEdit.prepare("b", raw(body)))
        }
    }
}
