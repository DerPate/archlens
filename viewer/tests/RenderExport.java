import dev.dominikbreu.archlens.renderer.GraphViewerHtmlRenderer;
import java.nio.charset.StandardCharsets;

/** Turns graph JSON from stdin into the page that {@code export_graph_viewer} writes. */
class RenderExport {
    /**
     * Renders the page to stdout.
     *
     * @param args not used
     * @throws Exception if stdin or stdout fails
     */
    public static void main(String[] args) throws Exception {
        String json = new String(System.in.readAllBytes(), StandardCharsets.UTF_8);
        System.out.write(new GraphViewerHtmlRenderer().render(json).getBytes(StandardCharsets.UTF_8));
        System.out.flush();
    }
}
