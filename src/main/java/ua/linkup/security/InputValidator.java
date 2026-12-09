package ua.linkup.security;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Checks user input before it reaches an external process.
 * Processes are always started from argument lists (never a shell), so the
 * remaining risks are option injection ("--exec=..." passed as a URL),
 * oversized input, and control characters.
 */
public final class InputValidator {

    public static final int MAX_URL_LENGTH = 2048;
    public static final int MAX_PROMPT_LENGTH = 500;
    public static final int MAX_SEARCH_LENGTH = 200;

    private static final Pattern URL_IN_TEXT = Pattern.compile("https?://\\S+", Pattern.CASE_INSENSITIVE);
    private static final Pattern CONTROL_CHARS = Pattern.compile("[\\p{Cntrl}&&[^\\n\\t]]");

    private InputValidator() {}

    /**
     * Finds the first http(s) URL in a message and returns it normalised,
     * or null if there is none or it is not a well-formed web URL.
     */
    public static String extractUrl(String text) {
        if (text == null) return null;
        Matcher m = URL_IN_TEXT.matcher(text);
        if (m.find()) return validateUrl(m.group());
        // Links pasted without a scheme, e.g. "vm.tiktok.com/ZMabc/"
        Matcher bare = BARE_URL_IN_TEXT.matcher(text);
        if (bare.find()) return validateUrl("https://" + bare.group());
        return null;
    }

    /** True if the text has an explicit http(s):// link (not just something that looks like a domain). */
    public static boolean containsHttpUrl(String text) {
        return text != null && URL_IN_TEXT.matcher(text).find();
    }

    private static final Pattern BARE_URL_IN_TEXT =
            Pattern.compile("(?<![\\w@.-])(?:[a-z0-9-]+\\.)+[a-z]{2,}/\\S*", Pattern.CASE_INSENSITIVE);

    /** Returns the URL if it is a safe http(s) URL, otherwise null. */
    public static String validateUrl(String url) {
        if (url == null) return null;
        url = url.strip();
        if (url.isEmpty() || url.length() > MAX_URL_LENGTH) return null;
        if (url.startsWith("-") || CONTROL_CHARS.matcher(url).find()) return null;
        try {
            URI uri = new URI(url);
            String scheme = uri.getScheme();
            if (scheme == null) return null;
            scheme = scheme.toLowerCase(Locale.ROOT);
            if (!scheme.equals("http") && !scheme.equals("https")) return null;
            String host = uri.getHost();
            if (host == null || host.isBlank()) return null;
            return uri.toString();
        } catch (URISyntaxException e) {
            return null;
        }
    }

    /** True if the URL's host is one of the domains or a subdomain of one (www., vm., m. ...). */
    public static boolean hostMatches(String url, String... domains) {
        if (url == null) return false;
        String host;
        try {
            host = new URI(url).getHost();
        } catch (URISyntaxException e) {
            return false;
        }
        if (host == null) return false;
        host = host.toLowerCase(Locale.ROOT);
        for (String d : domains) {
            if (host.equals(d) || host.endsWith("." + d)) return true;
        }
        return false;
    }

    /** Cleans an /imagine prompt; returns null if nothing usable is left. */
    public static String sanitizePrompt(String prompt) {
        return sanitizeText(prompt, MAX_PROMPT_LENGTH);
    }

    /** Cleans a music search query; returns null if nothing usable is left. */
    public static String sanitizeSearch(String query) {
        return sanitizeText(query, MAX_SEARCH_LENGTH);
    }

    private static String sanitizeText(String text, int maxLength) {
        if (text == null) return null;
        String cleaned = CONTROL_CHARS.matcher(text).replaceAll("").replaceAll("\\s+", " ").strip();
        // A leading dash could be read as an option by a child process.
        while (cleaned.startsWith("-")) cleaned = cleaned.substring(1).strip();
        if (cleaned.isEmpty()) return null;
        return cleaned.length() > maxLength ? cleaned.substring(0, maxLength) : cleaned;
    }
}
