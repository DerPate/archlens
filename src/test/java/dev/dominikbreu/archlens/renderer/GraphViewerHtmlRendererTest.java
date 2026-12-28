package dev.dominikbreu.archlens.renderer;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import org.junit.jupiter.api.Test;

class GraphViewerHtmlRendererTest {

    @Test
    void putsTheGraphIntoTheViewerPage() throws IOException {
        String json = "{\"text\":\"</script><script>alert(1)</script><!-- $1 \\\\ 'x' & \u00e4\u20ac\"}";

        String html = new GraphViewerHtmlRenderer().render(json);

        assertThat(html).startsWith("<!doctype html>").contains("<div id=\"app\"></div>");
        assertThat(EmbeddedGraph.read(html)).isEqualTo(json);
        assertThat(html).doesNotContain("alert(1)");
    }

    @Test
    void aLargeGraphTakesLittleSpace() throws IOException {
        String json = "[" + "{\"label\":\"DataFlowStep\"},".repeat(100_000) + "0]";

        String html = new GraphViewerHtmlRenderer().render(json);

        assertThat(html.length()).isLessThan(json.length() / 20);
        assertThat(EmbeddedGraph.read(html)).isEqualTo(json);
    }
}
