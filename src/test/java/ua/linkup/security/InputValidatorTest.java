package ua.linkup.security;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class InputValidatorTest {

    @Test
    void extractsUrlFromMessageText() {
        assertEquals("https://www.tiktok.com/@u/video/1?lang=uk",
                InputValidator.extractUrl("глянь https://www.tiktok.com/@u/video/1?lang=uk кльово"));
    }

    @Test
    void acceptsLinkWithoutScheme() {
        assertEquals("https://vm.tiktok.com/ZMabc/", InputValidator.extractUrl("vm.tiktok.com/ZMabc/"));
    }

    @Test
    void optionInjectionIsNotAUrl() {
        assertNull(InputValidator.extractUrl("--exec=touch /tmp/pwned tiktok.com"));
        assertNull(InputValidator.validateUrl("--exec=calc"));
    }

    @Test
    void onlyHttpSchemes() {
        assertNull(InputValidator.extractUrl("file:///etc/passwd tiktok.com"));
        assertNull(InputValidator.validateUrl("ftp://tiktok.com/x"));
    }

    @Test
    void rejectsControlCharsAndHugeUrls() {
        assertNull(InputValidator.validateUrl("https://tiktok.com/\u0007"));
        assertNull(InputValidator.validateUrl("https://tiktok.com/" + "a".repeat(InputValidator.MAX_URL_LENGTH)));
    }

    @Test
    void hostMatchingIsExactOrSubdomain() {
        assertTrue(InputValidator.hostMatches("https://vm.tiktok.com/x", "tiktok.com"));
        assertTrue(InputValidator.hostMatches("https://x.com/u/status/1", "twitter.com", "x.com"));
        assertFalse(InputValidator.hostMatches("https://box.com/file", "x.com"));
        assertFalse(InputValidator.hostMatches("https://evil.com/tiktok.com", "tiktok.com"));
        assertFalse(InputValidator.hostMatches("https://tiktok.com.evil.com/a", "tiktok.com"));
    }

    @Test
    void promptIsCleanedAndLimited() {
        assertEquals("help кіт у космосі", InputValidator.sanitizePrompt("  --help  кіт\u0000 у   космосі "));
        assertEquals(InputValidator.MAX_PROMPT_LENGTH, InputValidator.sanitizePrompt("a".repeat(900)).length());
        assertNull(InputValidator.sanitizePrompt("  -- "));
    }
}
