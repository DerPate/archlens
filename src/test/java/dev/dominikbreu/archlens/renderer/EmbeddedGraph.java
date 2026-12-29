package dev.dominikbreu.archlens.renderer;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.zip.GZIPInputStream;

/** Reads the graph back from an exported viewer page. */
public final class EmbeddedGraph {

    private static final String START = "<script id=\"archlens-graph\" type=\"application/gzip\">";

    private EmbeddedGraph() {}

    /**
     * Reads the graph from a page.
     *
     * @param html the exported page
     * @return the graph JSON
     * @throws IOException if the embedded data is damaged
     */
    public static String read(String html) throws IOException {
        int start = html.indexOf(START) + START.length();
        byte[] packed = Base64.getDecoder().decode(html.substring(start, html.indexOf("</script>", start)));
        try (GZIPInputStream json = new GZIPInputStream(new ByteArrayInputStream(packed))) {
            return new String(json.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
