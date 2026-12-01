package utb.fai;

import java.net.URI;
import java.net.URISyntaxException;

/**
 * Immutable pair holding a target URI and its crawl depth.
 */
public class URIinfo {

    public final URI uri;
    public final int depth;

    public URIinfo(URI uri, int depth) {
        this.uri = uri;
        this.depth = depth;
    }

    public URIinfo(String str, int depth) throws URISyntaxException {
        this(new URI(str), depth);
    }
}
