package app.snaptok.security

import org.junit.Assert.*
import org.junit.Test

class CustomArgsPolicyTest {
    @Test fun allowsSafePowerUserFlagsIncludingQuotedValues() {
        assertEquals(CustomArgsPolicy.Result.Valid(emptyList()), CustomArgsPolicy.parse("   "))
        val result = CustomArgsPolicy.parse("""--sponsorblock-remove sponsor,intro --limit-rate 5M --add-header "Referer: https://example.org" --geo-bypass""")
        assertTrue(result is CustomArgsPolicy.Result.Valid)
        val tokens = (result as CustomArgsPolicy.Result.Valid).tokens
        assertEquals(
            listOf("--sponsorblock-remove", "sponsor,intro", "--limit-rate", "5M", "--add-header", "Referer: https://example.org", "--geo-bypass"),
            tokens,
        )
    }

    @Test fun rejectsDangerousOrManagedFlagsAndPositionalSmuggling() {
        val blockedInputs = listOf(
            "--exec 'id'",
            "--exec-before-download=whoami",
            "--use-postprocessor CustomPP",
            "--plugin-dirs /tmp/plugins",
            "--config-locations /data/local/tmp/yt.conf",
            "-o /sdcard/evil.mp4",
            "--output=/sdcard/evil.mp4",
            "--cookies /data/secret.txt",
            "--cookies-from-browser chrome",
            "--netrc",
            "-u alice -p secret",
            "--ffmpeg-location /tmp/fake-ffmpeg",
            "--js-runtimes node",
            "--downloader aria2c",
            "-xo /tmp/evil",
            "--geo-bypass -- https://evil.example/video",
            "https://evil.example/video",
            "--limit-rate 5M https://evil.example/video",
            "--add-header /data/data/app.snaptok/secret",
            "--add-header \"unclosed quote",
            "--geo-bypass\n--exec id",
        )
        for (input in blockedInputs) {
            val result = CustomArgsPolicy.parse(input)
            assertTrue("Expected rejection for: $input", result is CustomArgsPolicy.Result.Rejected)
        }
    }

    @Test fun enforcesLengthAndTokenCaps() {
        val tooLong = "--geo-bypass ".repeat(100)
        assertTrue(CustomArgsPolicy.parse(tooLong) is CustomArgsPolicy.Result.Rejected)
        val tooManyTokens = (1..25).joinToString(" ") { "--geo-bypass" }
        assertTrue(CustomArgsPolicy.parse(tooManyTokens) is CustomArgsPolicy.Result.Rejected)
    }
}
