package dev.dominikbreu.archlens.renderer;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class GraphViewerHtmlRendererTest {

    private static final String START = "<script id=\"archlens-graph\" type=\"application/json\">";

    @Test
    void putsTheGraphIntoTheViewerPage() {
        String json = "{\n  \"snapshot\" : {\n    \"nodes\" : [ ]\n  }\n}";

        String html = new GraphViewerHtmlRenderer().render(json);

        assertThat(html).startsWith("<!doctype html>").contains("<div id=\"app\"></div>");
        assertThat(embedded(html)).isEqualTo(json);
    }

    @Test
    void textFromTheGraphCannotEndTheScriptAndStaysTheSame() {
        String text = "</script><script>alert(1)</script><!-- $1 \\ 'x' & \"y\"";
        JsonMapper mapper = new JsonMapper();

        String html = new GraphViewerHtmlRenderer().render(mapper.writeValueAsString(text));

        assertThat(embedded(html)).doesNotContain("<");
        assertThat(mapper.readValue(embedded(html), String.class)).isEqualTo(text);
        assertThat(html).doesNotContain("alert(1)</script>");
    }

    private static String embedded(String html) {
        int start = html.indexOf(START) + START.length();
        return html.substring(start, html.indexOf("</script>", start));
    }
}
