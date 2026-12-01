package utb.fai;

import java.net.URI;
import java.util.List;
import java.util.Map;

public class App {

    private static final int TOP_WORDS_COUNT = 20;

    public static void main(String[] args) {
        if (args.length < 1 || args[0] == null || args[0].isBlank()) {
            System.err.println("Missing parameter - start URL");
            return;
        }

        int maxDepth = WebCrawler.DEFAULT_MAX_DEPTH;
        if (args.length >= 2) {
            try {
                maxDepth = Math.max(0, Integer.parseInt(args[1].trim()));
            } catch (NumberFormatException e) {
                System.err.println("Invalid maxDepth parameter '" + args[1]
                        + "', using default " + WebCrawler.DEFAULT_MAX_DEPTH);
            }
        }

        int debugLevel = 0;
        if (args.length >= 3) {
            try {
                debugLevel = Integer.parseInt(args[2].trim());
            } catch (NumberFormatException e) {
                System.err.println("Invalid debugLevel parameter '" + args[2] + "', using default 0");
            }
        }

        try {
            String rawStartUrl = args[0].trim();
            if (!rawStartUrl.contains("://")) {
                rawStartUrl = "http://" + rawStartUrl;
            }
            URI startUri = HtmlUtils.resolveAndNormalize(rawStartUrl);
            if (startUri == null) {
                System.err.println("Invalid start URL: " + args[0]);
                return;
            }

            WebCrawler crawler = new WebCrawler(maxDepth, debugLevel);
            crawler.crawl(startUri);

            List<Map.Entry<String, Integer>> topWords = crawler.getTopWords(TOP_WORDS_COUNT);
            for (Map.Entry<String, Integer> entry : topWords) {
                System.out.println(entry.getKey() + ";" + entry.getValue());
            }
        } catch (Exception e) {
            System.err.println("Zachycena neošetřená výjimka, končíme...");
            e.printStackTrace(System.err);
        }
    }
}
