package app.snaptok.security

import org.junit.Assert.*
import org.junit.Test

class CustomArgsPolicyTest {
    @Test fun allowsOnlyExactAllowlistedFlagsAndCanonicalisesShortAliases() {
        assertEquals(CustomArgsPolicy.Result.Valid(emptyList()), CustomArgsPolicy.parse("   "))
        val result = CustomArgsPolicy.parse(
            """--sponsorblock-remove sponsor,intro -r 5M -4 --embed-chapters --sleep-requests 2 --geo-bypass"""
        )
        assertTrue(result is CustomArgsPolicy.Result.Valid)
        val tokens = (result as CustomArgsPolicy.Result.Valid).tokens
        assertEquals(
            listOf(
                "--sponsorblock-remove", "sponsor,intro",
                "--limit-rate", "5M",
                "--force-ipv4",
                "--embed-chapters",
                "--sleep-requests", "2",
                "--geo-bypass",
            ),
            tokens,
        )
    }

    @Test fun blocksPrefixAbbreviationsUrlSmugglingInlinePathsProxiesAndTlsDisabling() {
        val blockedInputs = listOf(
            // Boolean-flag positional URL smuggling (P0-1)
            "--geo-bypass https://127.0.0.1/secret",
            "--force-ipv4 http://169.254.169.254/latest/meta-data/",
            "-4 https://evil.example/video",
            "--geo-bypass=true",
            // Python optparse prefix abbreviation bypasses (P0-1)
            "--use-postp CustomPP",
            "--outp=/sdcard/evil.mp4",
            "--pat=/data/local/tmp",
            "--ffmpeg-loc /tmp/fake-ffmpeg",
            "--js-run node",
            "--load-info-j /tmp/info.json",
            "--batch-f /tmp/urls.txt",
            "--no-check-cert",
            // Newly blocked dangerous flags
            "--no-check-certificates",
            "--proxy http://127.0.0.1:8080",
            "--geo-verification-proxy socks5://127.0.0.1:1080",
            "--ppa \"ffmpeg:-i /data/user/0/app.snaptok/secret\"",
            "--postprocessor-args ffmpeg:-i",
            "--add-header \"Authorization: Bearer secret\"",
            "--add-headers \"Cookie: sid=123\"",
            "--no-match-filter",
            "-t mp4",
            // Inline path / out-of-bounds value checks
            "--limit-rate=/data/secret",
            "--sponsorblock-remove=../../etc/passwd",
            "--concurrent-fragments 99",
            "--retries 50",
            "--socket-timeout 1",
            "--sleep-requests 999",
            // Classic blocked flags & syntax errors
            "--exec 'id'",
            "--exec-before-download=whoami",
            "--plugin-dirs /tmp/plugins",
            "--config-locations /data/local/tmp/yt.conf",
            "-o /sdcard/evil.mp4",
            "--cookies /data/secret.txt",
            "--netrc",
            "-u alice -p secret",
            "--downloader aria2c",
            "-xo /tmp/evil",
            "--geo-bypass -- https://evil.example/video",
            "https://evil.example/video",
            "--limit-rate 5M https://evil.example/video",
            "--limit-rate \"unclosed quote",
            "--geo-bypass\n--force-ipv4",
        )
        for (input in blockedInputs) {
            val result = CustomArgsPolicy.parse(input)
            assertTrue("Expected rejection for: $input", result is CustomArgsPolicy.Result.Rejected)
        }
    }

    @Test fun togglesSafePresetsAndProducesRedactedSummary() {
        val sponsor = CustomArgsPolicy.PRESETS.first { it.id == "sponsorblock" }
        val speed = CustomArgsPolicy.PRESETS.first { it.id == "limit-rate" }
        val withOne = CustomArgsPolicy.togglePreset("", sponsor)
        assertTrue(CustomArgsPolicy.isPresetActive(withOne, sponsor))
        val withTwo = CustomArgsPolicy.togglePreset(withOne, speed)
        assertTrue(CustomArgsPolicy.isPresetActive(withTwo, sponsor))
        assertTrue(CustomArgsPolicy.isPresetActive(withTwo, speed))
        assertEquals("Active · Skip sponsors, Cap speed 5 MB/s", CustomArgsPolicy.summarize(withTwo))
        val removed = CustomArgsPolicy.togglePreset(withTwo, sponsor)
        assertFalse(CustomArgsPolicy.isPresetActive(removed, sponsor))
        assertTrue(CustomArgsPolicy.isPresetActive(removed, speed))
        // Toggling a preset when raw input is invalid must preserve the user's text instead of wiping it.
        val invalid = "--bad-unknown-flag"
        assertEquals(invalid, CustomArgsPolicy.togglePreset(invalid, sponsor))
    }

    @Test fun enforcesLengthAndTokenCaps() {
        val tooLong = "--geo-bypass ".repeat(60)
        assertTrue(CustomArgsPolicy.parse(tooLong) is CustomArgsPolicy.Result.Rejected)
        val tooManyTokens = (1..21).joinToString(" ") { "--geo-bypass" }
        assertTrue(CustomArgsPolicy.parse(tooManyTokens) is CustomArgsPolicy.Result.Rejected)
        val inlineExpandedOverflow = (1..11).joinToString(" ") { "--retries=1" }
        assertTrue(CustomArgsPolicy.parse(inlineExpandedOverflow) is CustomArgsPolicy.Result.Rejected)
    }
}
