package id.kemon.connection

import org.junit.Assert.assertEquals
import org.junit.Test

class ManualConnectionParserTest {
    @Test
    fun `a valid IPv4 address and port produce a manual connection target`() {
        val result = ManualConnectionParser.parse("192.168.1.20", "47840")

        assertEquals(
            ManualConnectionParse.Valid(ManualConnectionTarget("192.168.1.20", 47840)),
            result,
        )
    }

    @Test
    fun `surrounding whitespace is ignored and leading zero octets are canonicalised`() {
        val result = ManualConnectionParser.parse(" 192.168.001.2 ", " 47840 ")

        assertEquals(
            ManualConnectionParse.Valid(ManualConnectionTarget("192.168.1.2", 47840)),
            result,
        )
    }

    @Test
    fun `a blank address is rejected without a port error`() {
        assertEquals(
            ManualConnectionParse.Invalid(ManualHostError.Blank, null),
            ManualConnectionParser.parse("  ", "47840"),
        )
    }

    @Test
    fun `a hostname is not accepted as an address`() {
        // No DNS lookup is attempted: 'localhost' would resolve if it were.
        assertEquals(
            ManualConnectionParse.Invalid(ManualHostError.NotIpv4Literal, null),
            ManualConnectionParser.parse("localhost", "47840"),
        )
    }

    @Test
    fun `malformed IPv4 addresses are rejected`() {
        listOf("192.168.1", "192.168.1.20.3", "192.168.1.256", "192.168.-1.2", "192.168.1.a")
            .forEach { host ->
                assertEquals(
                    "expected '$host' to be rejected",
                    ManualConnectionParse.Invalid(ManualHostError.NotIpv4Literal, null),
                    ManualConnectionParser.parse(host, "47840"),
                )
            }
    }

    @Test
    fun `a blank port is rejected with a valid address`() {
        assertEquals(
            ManualConnectionParse.Invalid(null, ManualPortError.Blank),
            ManualConnectionParser.parse("192.168.1.20", ""),
        )
    }

    @Test
    fun `a non numeric port is rejected`() {
        assertEquals(
            ManualConnectionParse.Invalid(null, ManualPortError.NotANumber),
            ManualConnectionParser.parse("192.168.1.20", "kemon"),
        )
    }

    @Test
    fun `ports outside 1 to 65535 are rejected`() {
        listOf("0", "65536", "-1").forEach { port ->
            assertEquals(
                "expected port '$port' to be rejected",
                ManualConnectionParse.Invalid(null, ManualPortError.OutOfRange),
                ManualConnectionParser.parse("192.168.1.20", port),
            )
        }
    }

    @Test
    fun `both fields report their errors at once`() {
        assertEquals(
            ManualConnectionParse.Invalid(ManualHostError.NotIpv4Literal, ManualPortError.OutOfRange),
            ManualConnectionParser.parse("not-an-ip", "70000"),
        )
    }
}
