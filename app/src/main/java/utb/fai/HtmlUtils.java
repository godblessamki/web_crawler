package utb.fai;

import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.Charset;
import java.nio.charset.IllegalCharsetNameException;
import java.nio.charset.StandardCharsets;
import java.nio.charset.UnsupportedCharsetException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

/**
 * Utility methods for HTML charset detection, JSoup parsing, link extraction,
 * and readable-text word frequency counting.
 */
public final class HtmlUtils {

    private static final Pattern HEADER_CHARSET_PATTERN = Pattern.compile(
            "(?i)(?:^|;|\\s)charset\\s*=\\s*(?:\"([^\"]+)\"|'([^']+)'|([^;\\s]+))");
    private static final Pattern XML_ENCODING_PATTERN = Pattern.compile(
            "(?i)<\\?xml[^>]*encoding\\s*=\\s*[\"']([^\"']+)[\"']");
    private static final Pattern WORD_PATTERN = Pattern.compile("\\p{L}+");

    private HtmlUtils() {
    }

    /**
     * Determines the character encoding from BOM, HTTP Content-Type header,
     * or HTML META tags, falling back to UTF-8.
     */
    public static Charset detectCharset(String contentTypeHeader, byte[] bodyBytes) {
        Charset bomCharset = detectBomCharset(bodyBytes);
        if (bomCharset != null) {
            return bomCharset;
        }

        Charset headerCharset = extractCharsetFromHeaderValue(contentTypeHeader);
        if (headerCharset != null) {
            return headerCharset;
        }

        if (bodyBytes != null && bodyBytes.length > 0) {
            int probeLength = Math.min(bodyBytes.length, 16384);
            String probeHtml = new String(bodyBytes, 0, probeLength, StandardCharsets.ISO_8859_1);
            Document probeDoc = Jsoup.parse(probeHtml);

            for (Element meta : probeDoc.select("meta[charset]")) {
                Charset charset = parseSupportedCharset(meta.attr("charset"));
                if (charset != null) {
                    return charset;
                }
            }

            for (Element meta : probeDoc.select("meta[http-equiv]")) {
                if ("content-type".equalsIgnoreCase(meta.attr("http-equiv").trim())) {
                    Charset charset = extractCharsetFromHeaderValue(meta.attr("content"));
                    if (charset != null) {
                        return charset;
                    }
                }
            }

            Matcher xmlMatcher = XML_ENCODING_PATTERN.matcher(probeHtml);
            if (xmlMatcher.find()) {
                Charset charset = parseSupportedCharset(xmlMatcher.group(1));
                if (charset != null) {
                    return charset;
                }
            }
        }

        return StandardCharsets.UTF_8;
    }

    private static Charset detectBomCharset(byte[] bytes) {
        if (bytes == null) {
            return null;
        }
        if (bytes.length >= 3 && (bytes[0] & 0xFF) == 0xEF && (bytes[1] & 0xFF) == 0xBB
                && (bytes[2] & 0xFF) == 0xBF) {
            return StandardCharsets.UTF_8;
        }
        if (bytes.length >= 2 && (bytes[0] & 0xFF) == 0xFE && (bytes[1] & 0xFF) == 0xFF) {
            return StandardCharsets.UTF_16BE;
        }
        if (bytes.length >= 2 && (bytes[0] & 0xFF) == 0xFF && (bytes[1] & 0xFF) == 0xFE) {
            return StandardCharsets.UTF_16LE;
        }
        return null;
    }

    static Charset extractCharsetFromHeaderValue(String headerValue) {
        if (headerValue == null || headerValue.isBlank()) {
            return null;
        }
        Matcher matcher = HEADER_CHARSET_PATTERN.matcher(headerValue);
        if (matcher.find()) {
            String rawName = matcher.group(1) != null ? matcher.group(1)
                    : (matcher.group(2) != null ? matcher.group(2) : matcher.group(3));
            return parseSupportedCharset(rawName);
        }
        return null;
    }

    private static Charset parseSupportedCharset(String charsetName) {
        if (charsetName == null) {
            return null;
        }
        String trimmed = charsetName.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        try {
            if (Charset.isSupported(trimmed)) {
                return Charset.forName(trimmed);
            }
        } catch (IllegalCharsetNameException | UnsupportedCharsetException ignored) {
            return null;
        }
        return null;
    }

    /**
     * Decodes raw response bytes using the detected charset and parses HTML via JSoup.
     */
    public static Document parseDocument(byte[] bodyBytes, String contentTypeHeader, String baseUrl) {
        Charset charset = detectCharset(contentTypeHeader, bodyBytes);
        String html = bodyBytes == null ? "" : new String(bodyBytes, charset);
        return Jsoup.parse(html, baseUrl);
    }

    /**
     * Extracts user-visible readable text from a parsed HTML document.
     */
    public static String extractReadableText(Document doc) {
        if (doc == null) {
            return "";
        }
        Document copy = doc.clone();
        copy.select("script, style, noscript, template, svg").remove();
        return copy.body() != null ? copy.body().text() : copy.text();
    }

    /**
     * Counts lowercase word occurrences in the supplied readable text.
     */
    public static Map<String, Integer> countWords(String text) {
        Map<String, Integer> counts = new HashMap<>();
        if (text == null || text.isEmpty()) {
            return counts;
        }
        Matcher matcher = WORD_PATTERN.matcher(text);
        while (matcher.find()) {
            String word = matcher.group().toLowerCase(Locale.ROOT);
            counts.merge(word, 1, Integer::sum);
        }
        return counts;
    }

    /**
     * Extracts and normalizes all crawlable HTTP/HTTPS links from the document.
     */
    public static List<URI> extractLinks(Document doc, URI baseUri) {
        List<URI> links = new ArrayList<>();
        if (doc == null) {
            return links;
        }
        if (baseUri != null && (doc.baseUri() == null || doc.baseUri().isEmpty())) {
            doc.setBaseUri(baseUri.toString());
        }

        for (Element el : doc.select("a[href], area[href]")) {
            URI resolved = resolveAndNormalize(el.absUrl("href"));
            if (resolved != null) {
                links.add(resolved);
            }
        }
        for (Element el : doc.select("frame[src], iframe[src]")) {
            URI resolved = resolveAndNormalize(el.absUrl("src"));
            if (resolved != null) {
                links.add(resolved);
            }
        }
        return links;
    }

    /**
     * Parses and normalizes an HTTP/HTTPS URI (lowercases scheme/host, removes default port,
     * normalizes empty path to "/", and strips any fragment). Returns null if invalid or non-HTTP(S).
     */
    public static URI resolveAndNormalize(String rawUrl) {
        if (rawUrl == null) {
            return null;
        }
        String trimmed = rawUrl.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        try {
            URI uri = new URI(trimmed.replace(" ", "%20"));
            return normalizeUri(uri);
        } catch (URISyntaxException e) {
            return null;
        }
    }

    public static URI normalizeUri(URI uri) {
        if (uri == null || uri.isOpaque()) {
            return null;
        }
        String scheme = uri.getScheme();
        if (scheme == null) {
            return null;
        }
        String lowerScheme = scheme.toLowerCase(Locale.ROOT);
        if (!"http".equals(lowerScheme) && !"https".equals(lowerScheme)) {
            return null;
        }

        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            return null;
        }
        String lowerHost = host.toLowerCase(Locale.ROOT);

        int port = uri.getPort();
        if (("http".equals(lowerScheme) && port == 80)
                || ("https".equals(lowerScheme) && port == 443)) {
            port = -1;
        }

        String rawPath = uri.getRawPath();
        if (rawPath == null || rawPath.isEmpty()) {
            rawPath = "/";
        }

        StringBuilder sb = new StringBuilder();
        sb.append(lowerScheme).append("://");
        if (uri.getRawUserInfo() != null) {
            sb.append(uri.getRawUserInfo()).append('@');
        }
        sb.append(lowerHost);
        if (port != -1) {
            sb.append(':').append(port);
        }
        sb.append(rawPath);
        if (uri.getRawQuery() != null) {
            sb.append('?').append(uri.getRawQuery());
        }

        try {
            return new URI(sb.toString()).normalize();
        } catch (URISyntaxException e) {
            return null;
        }
    }
}
