package utb.fai;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.Test;

public class WebCrawlerTest {

    private static WebCrawler.FetchedPage htmlPage(URI uri, String html) {
        return new WebCrawler.FetchedPage(uri, "text/html; charset=UTF-8",
                html.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    public void depthZeroOnlyAnalyzesStartUrl() throws Exception {
        URI start = URI.create("https://example.com/");
        URI child = URI.create("https://example.com/child");

        WebCrawler crawler = new WebCrawler(0, 0, 100, 4, uri -> {
            if (uri.equals(start)) {
                return htmlPage(uri, "<html><body>alpha alpha beta <a href=\"/child\">next</a></body></html>");
            }
            if (uri.equals(child)) {
                return htmlPage(uri, "<html><body>gamma gamma gamma</body></html>");
            }
            throw new IOException("Unexpected URI: " + uri);
        });

        crawler.crawl(start);

        assertEquals(1, crawler.getVisitedURIs().size());
        assertTrue(crawler.getVisitedURIs().containsKey(start));
        assertFalse(crawler.getVisitedURIs().containsKey(child));

        List<Map.Entry<String, Integer>> top = crawler.getTopWords(20);
        assertEquals(3, top.size());
        assertEquals("alpha", top.get(0).getKey());
        assertEquals(Integer.valueOf(2), top.get(0).getValue());
    }

    @Test
    public void crawlsRespectingMaxDepthCyclesAndErrors() throws Exception {
        URI root = URI.create("https://example.com/");
        URI page1 = URI.create("https://example.com/p1");
        URI page2 = URI.create("https://example.com/p2");
        URI page3 = URI.create("https://example.com/p3");
        URI broken = URI.create("https://example.com/broken");

        WebCrawler crawler = new WebCrawler(1, 0, 100, 4, uri -> {
            if (uri.equals(root)) {
                return htmlPage(uri, "<html><body>apple <a href=\"/p1\">1</a> <a href=\"/broken\">err</a></body></html>");
            }
            if (uri.equals(page1)) {
                return htmlPage(uri, "<html><body>apple banana <a href=\"/\">back</a> <a href=\"/p2\">2</a></body></html>");
            }
            if (uri.equals(page2)) {
                return htmlPage(uri, "<html><body>cherry cherry cherry <a href=\"/p3\">3</a></body></html>");
            }
            if (uri.equals(broken)) {
                throw new IOException("404 Not Found");
            }
            throw new IOException("Should not crawl depth > 1: " + uri);
        });

        crawler.crawl(root);

        assertTrue(crawler.getVisitedURIs().containsKey(root));
        assertTrue(crawler.getVisitedURIs().containsKey(page1));
        assertTrue(crawler.getVisitedURIs().containsKey(broken));
        assertFalse(crawler.getVisitedURIs().containsKey(page2));
        assertFalse(crawler.getVisitedURIs().containsKey(page3));

        List<Map.Entry<String, Integer>> top = crawler.getTopWords(20);
        assertEquals("apple", top.get(0).getKey());
        assertEquals(Integer.valueOf(2), top.get(0).getValue());
    }

    @Test
    public void processesEachUrlConcurrentlyOnExecutorThreads() throws Exception {
        URI root = URI.create("https://example.com/");
        URI a = URI.create("https://example.com/a");
        URI b = URI.create("https://example.com/b");
        URI c = URI.create("https://example.com/c");

        Set<String> workerThreads = ConcurrentHashMap.newKeySet();
        CountDownLatch parallelChildrenLatch = new CountDownLatch(3);

        WebCrawler crawler = new WebCrawler(1, 0, 100, 4, uri -> {
            workerThreads.add(Thread.currentThread().getName());
            if (uri.equals(root)) {
                return htmlPage(uri, "<a href=\"/a\">a</a><a href=\"/b\">b</a><a href=\"/c\">c</a>");
            }
            parallelChildrenLatch.countDown();
            try {
                // Only finishes promptly if all 3 child URLs execute concurrently on separate threads.
                parallelChildrenLatch.await(3, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return htmlPage(uri, "<p>word</p>");
        });

        crawler.crawl(root);

        assertEquals(0, parallelChildrenLatch.getCount());
        assertTrue("Expected multiple worker threads, got: " + workerThreads, workerThreads.size() >= 3);
        assertEquals(4, crawler.getVisitedURIs().size());
        assertEquals(Integer.valueOf(3), crawler.getTopWords(20).get(0).getValue());
    }

    @Test
    public void returnsAtMostTopTwentyWordsSortedDescending() throws Exception {
        URI root = URI.create("https://example.com/");
        StringBuilder body = new StringBuilder();
        for (int i = 1; i <= 25; i++) {
            String word = "word" + (char) ('a' + i - 1);
            for (int j = 0; j < i; j++) {
                body.append(word).append(' ');
            }
        }

        WebCrawler crawler = new WebCrawler(0, 0, 100, 2,
                uri -> htmlPage(uri, "<html><body>" + body + "</body></html>"));
        crawler.crawl(root);

        List<Map.Entry<String, Integer>> top = crawler.getTopWords(20);
        assertEquals(20, top.size());
        assertEquals("wordy", top.get(0).getKey());
        assertEquals(Integer.valueOf(25), top.get(0).getValue());
        assertEquals("wordf", top.get(19).getKey());
        assertEquals(Integer.valueOf(6), top.get(19).getValue());
    }
}
