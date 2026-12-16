// Ported from ios/Packages/Discovery/Tests/DiscoveryTests/XMLTreeTests.swift.
package app.telemote.discovery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class XmlTreeTest {
    private fun parse(text: String, limits: XmlParserLimits = XmlParserLimits()): XmlNode =
        XmlTree.parse(text.toByteArray(Charsets.UTF_8), limits)

    private fun error(bytes: ByteArray, limits: XmlParserLimits = XmlParserLimits()): XmlParseError? = try {
        XmlTree.parse(bytes, limits)
        null
    } catch (exception: XmlParseException) {
        exception.error
    }

    private fun error(text: String, limits: XmlParserLimits = XmlParserLimits()): XmlParseError? =
        error(text.toByteArray(Charsets.UTF_8), limits)

    @Test
    fun parsesElementsAttributesAndText() {
        val xml = """<?xml version="1.0"?><root a="1" b='two'>""" + "<child>  x &amp; y </child><child>2</child><empty/></root>"
        val root = parse(xml)
        assertEquals("root", root.name)
        assertEquals(mapOf("a" to "1", "b" to "two"), root.attributes)
        assertEquals("x & y", root.value("child"))
        assertEquals(2, root.children(named = "child").size)
        assertEquals("", root.child("empty")?.text)
        assertNull(root.value("empty"))
        assertNull(root.value("missing"))
    }

    @Test
    fun decodesEntitiesAndCharacterReferences() {
        val root = parse("<a>&lt;&gt;&amp;&quot;&apos;&#65;&#x1F4FA;&#xE9;</a>")
        assertEquals("<>&\"'A📺é", root.text)
    }

    @Test
    fun keepsCdataVerbatimAndSkipsCommentsAndInstructions() {
        val xml = "<?xml version='1.0'?><!-- a --><a><?pi x?><![CDATA[<b>&amp;</b>]]><!-- <c/> --></a><!-- end -->\n"
        val root = parse(xml)
        assertEquals("<b>&amp;</b>", root.text)
        assertTrue(root.children.isEmpty())
    }

    @Test
    fun looksUpNamesWithoutTheirNamespacePrefix() {
        val root = parse("<s:root xmlns:s='urn:x'><s:device><s:name>N</s:name></s:device></s:root>")
        assertEquals("root", root.localName)
        assertEquals("N", root.child("device")?.value("name"))
    }

    @Test
    fun skipsAByteOrderMark() {
        val root = XmlTree.parse(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "<a>x</a>".toByteArray())
        assertEquals("x", root.text)
    }

    @Test
    fun acceptsWhitespaceInsideTags() {
        assertEquals("1", parse("<a  b = \"1\"\n></a >").attributes["b"])
    }

    @Test
    fun rejectsMalformedDocuments() {
        val documents = listOf(
            "", "   ", "text", "<a>", "<a></b>", "<a/><b/>", "text<a/>", "<a/>text", "<a></a>trailing",
            "<a b='1' b='2'/>", "<a b=\"<\"/>", "<a b=1/>", "<a b='1'c='2'/>", "<a b/>", "<1a/>", "<-a/>",
            "<a>&nbsp;</a>", "<a>& b</a>", "<a>&#0;</a>", "<a>&#xD800;</a>", "<a>&#x110000;</a>", "<a>&#xG;</a>",
            "<a>&#;</a>", "<a>&;</a>", "<a>&verylongentityname;</a>", "<!DOCTYPE a><a/>",
            "<a><!ENTITY x 'y'></a>", "<a><![CDATA[x</a>", "<a><!-- x</a>", "<?xml version='1.0'",
            "<![CDATA[x]]><a/>", "<a>\u0001</a>", "<a>\u007F</a>", "<a></a></a>", "</a>", "<a",
            "<a>&#x١;</a>", "<a>&#١;</a>",
        )
        for (document in documents) {
            if (error(document) == null) fail("accepted \"$document\"")
        }
    }

    @Test
    fun rejectsInvalidUtf8() {
        val bytes = byteArrayOf(0x3C, 0x61, 0x3E, 0xC3.toByte(), 0x28, 0x3C, 0x2F, 0x61, 0x3E)
        assertEquals(XmlParseError.InvalidEncoding, error(bytes))
        // A UTF-8 encoded surrogate (CESU-8) is not UTF-8 either.
        val surrogate = "<a>".toByteArray() + byteArrayOf(0xED.toByte(), 0xA0.toByte(), 0x80.toByte()) + "</a>".toByteArray()
        assertEquals(XmlParseError.InvalidEncoding, error(surrogate))
    }

    @Test
    fun stopsAtTheLimits() {
        val deep = "<a>".repeat(65) + "</a>".repeat(65)
        assertEquals(XmlParseError.TooDeep, error(deep))
        val nested = "<a>".repeat(64) + "</a>".repeat(64)
        assertNotNull(XmlTree.parseOrNull(nested.toByteArray()))

        val wide = "<r>" + "<a/>".repeat(20_000) + "</r>"
        assertEquals(XmlParseError.TooManyElements, error(wide))
        assertEquals(XmlParseError.TooLarge, error(ByteArray(1_048_577) { 'a'.code.toByte() }))
        val limits = XmlParserLimits(maximumAttributes = 2, maximumNameLength = 8)
        assertEquals(XmlParseError.Malformed, error("<a x='1' y='2' z='3'/>", limits))
        assertEquals(XmlParseError.Malformed, error("<abcdefghi/>", limits))
    }
}
