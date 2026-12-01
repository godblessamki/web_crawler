package utb.fai;

import java.io.IOException;
import java.net.URI;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import org.jsoup.Connection;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;

/**
 * Multithreaded web crawler that processes each discovered URL in an independent
 * executor task, tracks visited URIs via ConcurrentHashMap, and aggregates word frequencies.
 */
public class WebCrawler {

    public static final int DEFAULT_MAX_DEPTH = 2;
    public static final int DEFAULT_MAX_PAGES = 5000;
    private static final int REQUEST_TIMEOUT_MS = 10_000;
    private static final int MAX_BODY_SIZE_BYTES = 5 * 1024 * 1024;
    private static final String USER_AGENT = "Mozilla/5.0 (compatible; UTB-WebCrawler/1.0)";

    /**
     * Represents a fetched HTTP response.
     */
    public record FetchedPage(URI finalUri, String contentTypeHeader, byte[] bodyBytes) {
    }

    /**
     * Strategy interface for fetching a page (allows testing without live network access).
     */
    @FunctionalInterface
    public interface PageFetcher {
        FetchedPage fetch(URI uri) throws IOException;
    }

    private final int maxDepth;
    private final int debugLevel;
    private final int maxPages;
    private final PageFetcher fetcher;
    private final ExecutorService executor;

    private final ConcurrentHashMap<URI, Boolean> visitedURIs = new ConcurrentHashMap<>();
    private final ConcurrentLinkedQueue<URIinfo> foundURIs = new ConcurrentLinkedQueue<>();
    private final ConcurrentHashMap<String, AtomicInteger> wordFrequencies = new ConcurrentHashMap<>();

    private final AtomicInteger pendingTasks = new AtomicInteger(0);
    private final AtomicInteger submittedPages = new AtomicInteger(0);
    private final CountDownLatch completionLatch = new CountDownLatch(1);

    public WebCrawler(int maxDepth, int debugLevel) {
        this(maxDepth, debugLevel, DEFAULT_MAX_PAGES, defaultThreadCount(), WebCrawler::fetchWithJsoup);
    }

    public WebCrawler(int maxDepth, int debugLevel, int maxPages, int threadCount, PageFetcher fetcher) {
        this.maxDepth = Math.max(0, maxDepth);
        this.debugLevel = debugLevel;
        this.maxPages = Math.max(1, maxPages);
        this.fetcher = fetcher;
        this.executor = Executors.newFixedThreadPool(Math.max(1, threadCount));
    }

    private static int defaultThreadCount() {
        return Math.min(16, Math.max(4, Runtime.getRuntime().availableProcessors() * 2));
    }

    private static FetchedPage fetchWithJsoup(URI uri) throws IOException {
        Connection.Response response = Jsoup.connect(uri.toString())
                .userAgent(USER_AGENT)
                .timeout(REQUEST_TIMEOUT_MS)
                .maxBodySize(MAX_BODY_SIZE_BYTES)
                .followRedirects(true)
                .ignoreContentType(false)
                .ignoreHttpErrors(false)
                .execute();

        URI finalUri = uri;
        try {
            if (response.url() != null) {
                URI resolved = HtmlUtils.resolveAndNormalize(response.url().toExternalForm());
                if (resolved != null) {
                    finalUri = resolved;
                }
            }
        } catch (Exception ignored) {
            // Keep original URI if redirect target cannot be normalized.
        }

        String contentType = response.header("Content-Type");
        if (contentType == null) {
            contentType = response.contentType();
        }
        return new FetchedPage(finalUri, contentType, response.bodyAsBytes());
    }

    /**
     * Starts crawling from the given URI and blocks until all discovered pages
     * up to maxDepth have been analyzed.
     */
    public void crawl(URI startUri) throws InterruptedException {
        URI normalizedStart = HtmlUtils.normalizeUri(startUri);
        if (normalizedStart == null) {
            System.err.println("Invalid start URI: " + startUri);
            executor.shutdown();
            return;
        }

        try {
            if (!submitIfNew(normalizedStart, 0)) {
                return;
            }
            completionLatch.await();
        } finally {
            shutdownExecutor();
        }
    }

    private boolean submitIfNew(URI uri, int depth) {
        if (uri == null) {
            return false;
        }
        if (visitedURIs.putIfAbsent(uri, Boolean.TRUE) != null) {
            return false;
        }

        // Atomically reserve a page slot up to maxPages.
        int current;
        do {
            current = submittedPages.get();
            if (current >= maxPages) {
                return false;
            }
        } while (!submittedPages.compareAndSet(current, current + 1));

        URIinfo info = new URIinfo(uri, depth);
        foundURIs.add(info);
        if (debugLevel > 0) {
            System.err.println("Queueing URI (depth=" + depth + "): " + uri);
        }

        pendingTasks.incrementAndGet();
        try {
            executor.submit(() -> {
                try {
                    processPage(info);
                } finally {
                    if (pendingTasks.decrementAndGet() == 0) {
                        completionLatch.countDown();
                    }
                }
            });
            return true;
        } catch (RejectedExecutionException e) {
            if (debugLevel > 0) {
                System.err.println("Rejected task for URI " + uri + ": " + e.getMessage());
            }
            if (pendingTasks.decrementAndGet() == 0) {
                completionLatch.countDown();
            }
            return false;
        }
    }

    private void processPage(URIinfo info) {
        if (debugLevel > 0) {
            System.err.println("Analyzing [" + Thread.currentThread().getName() + "] depth="
                    + info.depth + " " + info.uri);
        }

        FetchedPage page;
        try {
            page = fetcher.fetch(info.uri);
        } catch (Exception e) {
            if (debugLevel > 0) {
                System.err.println("Error loading page " + info.uri + ": " + e.getMessage());
            }
            return;
        }

        if (page == null || page.bodyBytes() == null) {
            return;
        }

        URI baseUri = info.uri;
        if (page.finalUri() != null) {
            URI normalizedFinal = HtmlUtils.normalizeUri(page.finalUri());
            if (normalizedFinal != null && !normalizedFinal.equals(info.uri)) {
                if (visitedURIs.putIfAbsent(normalizedFinal, Boolean.TRUE) != null) {
                    if (debugLevel > 1) {
                        System.err.println("Skipping already visited redirect target: " + normalizedFinal);
                    }
                    return;
                }
                baseUri = normalizedFinal;
            }
        }

        Document doc = HtmlUtils.parseDocument(page.bodyBytes(), page.contentTypeHeader(), baseUri.toString());
        String readableText = HtmlUtils.extractReadableText(doc);
        Map<String, Integer> pageCounts = HtmlUtils.countWords(readableText);

        if (debugLevel > 1) {
            System.err.println("Parsed " + baseUri + ": " + pageCounts.size() + " distinct words");
        }

        for (Map.Entry<String, Integer> entry : pageCounts.entrySet()) {
            wordFrequencies
                    .computeIfAbsent(entry.getKey(), k -> new AtomicInteger(0))
                    .addAndGet(entry.getValue());
        }

        if (info.depth < maxDepth) {
            List<URI> links = HtmlUtils.extractLinks(doc, baseUri);
            if (debugLevel > 1) {
                System.err.println("Found " + links.size() + " links on " + baseUri);
            }
            for (URI link : links) {
                submitIfNew(link, info.depth + 1);
            }
        }
    }

    private void shutdownExecutor() {
        executor.shutdown();
        try {
            if (!executor.awaitTermination(5, TimeUnit.SECONDS)) {
                executor.shutdownNow();
            }
        } catch (InterruptedException e) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    /**
     * Returns the top {@code limit} words sorted by descending frequency (ties broken alphabetically).
     */
    public List<Map.Entry<String, Integer>> getTopWords(int limit) {
        return wordFrequencies.entrySet().stream()
                .map(e -> Map.entry(e.getKey(), e.getValue().get()))
                .sorted(Map.Entry.<String, Integer>comparingByValue(Comparator.reverseOrder())
                        .thenComparing(Map.Entry.comparingByKey()))
                .limit(limit)
                .collect(Collectors.toList());
    }

    public ConcurrentHashMap<URI, Boolean> getVisitedURIs() {
        return visitedURIs;
    }

    public ConcurrentLinkedQueue<URIinfo> getFoundURIs() {
        return foundURIs;
    }
}
