package ua.linkup.download;

import java.net.URI;
import java.util.Locale;
import java.util.Set;
import java.util.StringJoiner;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Link helpers: YouTube video ids and cache keys that ignore tracking parameters. */
public final class Links {

    private static final Pattern YT_ID = Pattern.compile("[A-Za-z0-9_-]{11}");
    private static final Pattern YT_QUERY_ID = Pattern.compile("(?:^|&)v=([A-Za-z0-9_-]{11})(?:&|$)");
    /** Query parameters that identify content; everything else (utm, igsh, si, ...) is tracking. */
    private static final Set<String> MEANINGFUL_PARAMS = Set.of("v", "id", "story_fbid", "fbid");

    private Links() {}

    /** Video id of a YouTube / YouTube Music link (watch, youtu.be, shorts, embed, live), or null. */
    public static String youtubeId(String url) {
        try {
            URI uri = new URI(url);
            String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
            String path = uri.getPath() == null ? "" : uri.getPath();
            if (host.equals("youtu.be") || host.endsWith(".youtu.be")) {
                return idOrNull(firstSegment(path));
            }
            if (!(host.equals("youtube.com") || host.endsWith(".youtube.com"))) return null;
            if (uri.getRawQuery() != null) {
                Matcher m = YT_QUERY_ID.matcher(uri.getRawQuery());
                if (m.find()) return m.group(1);
            }
            for (String prefix : new String[]{"/shorts/", "/embed/", "/live/", "/v/"}) {
                if (path.startsWith(prefix)) return idOrNull(firstSegment(path.substring(prefix.length() - 1)));
            }
            return null;
        } catch (Exception e) {
            return null;
        }
    }

    public static boolean isYoutubeShort(String url) {
        try {
            String path = new URI(url).getPath();
            return youtubeId(url) != null && path != null && path.startsWith("/shorts/");
        } catch (Exception e) {
            return false;
        }
    }

    public static String youtubeWatchUrl(String videoId) {
        return "https://www.youtube.com/watch?v=" + videoId;
    }

    /**
     * host + path (+ meaningful query) in lower-case host, without www./m., trailing slash
     * and tracking parameters, so the same video shared twice gets the same cache key.
     */
    public static String normalize(String url) {
        try {
            URI uri = new URI(url);
            String host = uri.getHost().toLowerCase(Locale.ROOT).replaceFirst("^(www|m|mobile)\\.", "");
            String path = uri.getRawPath() == null ? "" : uri.getRawPath();
            while (path.endsWith("/")) path = path.substring(0, path.length() - 1);
            StringJoiner kept = new StringJoiner("&");
            if (uri.getRawQuery() != null) {
                for (String pair : uri.getRawQuery().split("&")) {
                    String key = pair.contains("=") ? pair.substring(0, pair.indexOf('=')) : pair;
                    if (MEANINGFUL_PARAMS.contains(key)) kept.add(pair);
                }
            }
            return host + path + (kept.length() > 0 ? "?" + kept : "");
        } catch (Exception e) {
            return url;
        }
    }

    private static String firstSegment(String path) {
        String p = path.startsWith("/") ? path.substring(1) : path;
        int slash = p.indexOf('/');
        return slash >= 0 ? p.substring(0, slash) : p;
    }

    private static String idOrNull(String candidate) {
        return candidate != null && YT_ID.matcher(candidate).matches() ? candidate : null;
    }
}
