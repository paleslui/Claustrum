package ch.novusopus.claustrum

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CodeTest {

    @Test
    fun alphabetHas32UnambiguousSymbols() {
        assertEquals(32, Code.ALPHABET.length)
        assertEquals(32, Code.ALPHABET.toSet().size)
        for (c in "0O1Il") assertFalse("$c must not be in the alphabet", c in Code.ALPHABET)
    }

    @Test
    fun generatedCodesAreWellFormedAndDiffer() {
        val codes = List(200) { Code.generate() }
        for (code in codes) {
            assertEquals(Code.LENGTH, code.length)
            assertTrue(Code.isWellFormed(code))
        }
        assertEquals(codes.size, codes.toSet().size)
    }

    @Test
    fun generatorUsesEverySymbol() {
        val seen = List(500) { Code.generate() }.joinToString("").toSet()
        assertEquals(Code.ALPHABET.toSet(), seen)
    }

    @Test
    fun normalizeIgnoresCaseSpacesAndDashes() {
        val code = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        assertEquals(code, Code.normalize("abcd efgh-jklm\tnpqr–stuv—wxyz\n2345 6789 "))
        assertEquals(code, Code.normalize(Code.grouped(code)))
        assertEquals(code, Code.normalize(code.lowercase()))
    }

    @Test
    fun wellFormedRejectsWrongLengthAndLookAlikes() {
        val code = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        assertTrue(Code.isWellFormed(code))
        assertFalse(Code.isWellFormed(code.dropLast(1)))
        assertFalse(Code.isWellFormed(code + "A"))
        assertFalse(Code.isWellFormed(code.replace('A', 'O')))
        assertFalse(Code.isWellFormed(code.replace('2', '0')))
        assertFalse(Code.isWellFormed(code.replace('B', '1')))
        assertFalse(Code.isWellFormed(code.replace('C', 'I')))
    }

    @Test
    fun groupedIsBlocksOfFour() {
        val grouped = Code.grouped("ABCDEFGHJKLMNPQRSTUVWXYZ23456789")
        assertEquals("ABCD EFGH JKLM NPQR STUV WXYZ 2345 6789", grouped)
    }

    // Reference values from Python's hashlib.pbkdf2_hmac('sha256', …); the
    // first two are the RFC 7914 §11 PBKDF2-HMAC-SHA256 vectors (first 32 bytes).
    @Test
    fun deriveMatchesPbkdf2HmacSha256() {
        assertArrayEquals(hex("55ac046e56e3089fec1691c22544b605f94185216dde0465e68b9d57c20dacbc"),
            CodeHash.derive("passwd", "salt".toByteArray(), 1))
        assertArrayEquals(hex("4ddcd8f60b98be21830cee5ef22701f9641a4418d04c0414aeff08876b34ab56"),
            CodeHash.derive("Password", "NaCl".toByteArray(), 80_000))
    }

    @Test
    fun hashMatchesOnlyItsOwnCode() {
        val salt = ByteArray(16) { it.toByte() }
        val code = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        val hash = CodeHash(salt, CodeHash.ITERATIONS,
            hex("925defcac71c14dde3870d618c5b078dbab0a90d79d24f513737ac2f589bc486"))
        assertTrue(hash.matches(code))
        assertFalse(hash.matches(code.replace('Z', 'Y')))
    }

    @Test
    fun createUsesFreshSaltAndAtLeast600kIterations() {
        val code = Code.generate()
        val a = CodeHash.create(code)
        val b = CodeHash.create(code)
        assertTrue(a.iterations >= 600_000)
        assertEquals(16, a.salt.size)
        assertEquals(32, a.hash.size)
        assertFalse(a.salt.contentEquals(b.salt))
        assertTrue(a.matches(code))
    }

    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
}
