package dev.dominikbreu.archlens.renderer;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStreamWriter;
import java.io.UncheckedIOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.zip.GZIPOutputStream;

/**
 * Puts a graph into the page of the viewer in {@code viewer/}. {@code mvn package} builds that page and embeds it in
 * the JAR; script, styles and graph are all in the one file, so it also works offline.
 * The graph is compressed, which makes that of a large system about 25 times smaller.
 */
public class GraphViewerHtmlRenderer {

    private static final String PAGE = "/viewer/index.html";
    private static final String GRAPH_START = "<script id=\"archlens-graph\" type=\"application/gzip\">";

    /** Creates a renderer with default settings. */
    public GraphViewerHtmlRenderer() {}

    /**
     * Renders a complete HTML document with a serialized graph export payload.
     *
     * @param graphJson JSON payload produced by the graph export tool path
     * @return single-file HTML document
     * @throws IllegalStateException if this build does not contain the viewer page
     */
    public String render(String graphJson) {
        String page = page();
        int graph = page.indexOf(GRAPH_START + "</script>");
        if (graph < 0) throw new IllegalStateException("The viewer page has no place for the graph.");
        graph += GRAPH_START.length();
        // Base64 has no "<", so text from the graph can neither end the script nor start a comment.
        return page.substring(0, graph) + Base64.getEncoder().encodeToString(gzip(graphJson)) + page.substring(graph);
    }

    private static byte[] gzip(String text) {
        ByteArrayOutputStream packed = new ByteArrayOutputStream();
        try (Writer writer = new OutputStreamWriter(new GZIPOutputStream(packed), StandardCharsets.UTF_8)) {
            writer.write(text);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return packed.toByteArray();
    }

    private static String page() {
        try (InputStream page = GraphViewerHtmlRenderer.class.getResourceAsStream(PAGE)) {
            if (page == null) {
                throw new IllegalStateException("This build has no viewer page. \"mvn package\" adds it to the JAR.");
            }
            return new String(page.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
