package sprig.runtime.http;

import java.net.URI;
import sprig.runtime.SprigError;

/** Check the HTTPS boundary without a public server or a test trust store. */
public class RedirectTest {
    public static void main(String[] args) {
        URI from = URI.create("https://example.org/a/b?old");
        for (String location : new String[]{"http://example.org/", "HTTP://example.org/", "file:///tmp/x"}) {
            try {
                HostHttp.redirectUri(from, location);
                throw new AssertionError(location);
            } catch (SprigError expected) {
                // Must be refused before another request can be sent.
            }
        }
        if (!HostHttp.redirectUri(from, "?new").equals(URI.create("https://example.org/a/b?new")))
            throw new AssertionError("query-only redirect lost the path");
    }
}
