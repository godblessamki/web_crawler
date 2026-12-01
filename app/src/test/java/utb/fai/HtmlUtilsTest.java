package utb.fai;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.net.URI;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import org.jsoup.nodes.Document;
import org.junit.Test;

public class HtmlUtilsTest {

    @Test
    public void detectCharsetFromHttpHeader() {
        byte[] bytes = "<html><body>hello</body></html>".getBytes(StandardCharsets.UTF_8);
        Charset detected = HtmlUtils.detectCharset("text/html; charset=windows-1250", bytes);
        assertEquals(Charset.forName("windows-1250"), detected);
    }

    @Test
    public void detectCharsetFromMetaCharsetTag() {
        String html = "<html><head><meta charset=\"windows-1250\"></head><body>Příliš žluťoučký kůň</body></html>";
        byte[] bytes = html.getBytes(Charset.forName("windows-1250"));

        Document doc = HtmlUtils.parseDocument(bytes, "text/html", "https://example.com/");
        String text = HtmlUtils.extractReadableText(doc);
        assertEquals("Příliš žluťoučký kůň", text);
    }

    @Test
    public void detectCharsetFromMetaHttpEquiv() {
        String html = "<html><head><meta http-equiv=\"Content-Type\" content=\"text/html; charset=ISO-8859-2\"></head>"
                + "<body>Český text</body></html>";
        byte[] bytes = html.getBytes(Charset.forName("ISO-8859-2"));

        Document doc = HtmlUtils.parseDocument(bytes, null, "https://example.com/");
        String text = HtmlUtils.extractReadableText(doc);
        assertEquals("Český text", text);
    }

    @Test
    public void extractReadableTextIgnoresScriptsAndStyles() {
        String html = "<html><head><title>Title</title><style>.hidden{display:none}</style></head>"
                + "<body><script>var secret = 'ignoreme';</script>"
                + "<noscript>noscriptignore</noscript>"
                + "<!-- commentignore -->"
                + "<p>Hello <b>World</b>!</p></body></html>";
        Document doc = HtmlUtils.parseDocument(html.getBytes(StandardCharsets.UTF_8),
                "text/html; charset=UTF-8", "https://example.com/");
        String text = HtmlUtils.extractReadableText(doc);
        assertEquals("Hello World!", text);
        assertFalse(text.contains("secret"));
        assertFalse(text.contains("hidden"));
        assertFalse(text.contains("noscriptignore"));
        assertFalse(text.contains("commentignore"));
    }

    @Test
    public void countWordsHandlesUnicodeAndPunctuation() {
        Map<String, Integer> counts = HtmlUtils.countWords("Hello, hello! Příliš žluťoučký kůň; kůň.");
        assertEquals(Integer.valueOf(2), counts.get("hello"));
        assertEquals(Integer.valueOf(2), counts.get("kůň"));
        assertEquals(Integer.valueOf(1), counts.get("příliš"));
        assertEquals(Integer.valueOf(1), counts.get("žluťoučký"));
    }

    @Test
    public void extractLinksResolvesAndFiltersCorrectly() {
        String html = "<html><body>"
                + "<a href=\"/about#team\">About</a>"
                + "<a href=\"sub/page.html\">Sub</a>"
                + "<a href=\"mailto:test@example.com\">Mail</a>"
                + "<a href=\"javascript:void(0)\">JS</a>"
                + "<iframe src=\"https://Example.COM:443/embed\"></iframe>"
                + "</body></html>";
        URI base = URI.create("https://example.com/dir/index.html");
        Document doc = HtmlUtils.parseDocument(html.getBytes(StandardCharsets.UTF_8), "text/html", base.toString());
        List<URI> links = HtmlUtils.extractLinks(doc, base);

        assertEquals(3, links.size());
        assertTrue(links.contains(URI.create("https://example.com/about")));
        assertTrue(links.contains(URI.create("https://example.com/dir/sub/page.html")));
        assertTrue(links.contains(URI.create("https://example.com/embed")));
    }

    @Test
    public void normalizeUriHandlesEmptyPathAndFragments() {
        assertEquals(URI.create("https://example.com/"),
                HtmlUtils.resolveAndNormalize("HTTPS://Example.COM:443#frag"));
        assertNull(HtmlUtils.resolveAndNormalize("mailto:user@example.com"));
    }
}
