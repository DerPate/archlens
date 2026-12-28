package dev.dominikbreu.archlens.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import dev.dominikbreu.archlens.extractor.IndexRun;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ToolCallsTest {
    private final ToolCalls calls = new ToolCalls();

    @Test
    void aCancellationReachesTheCallItNames() throws IOException {
        List<String> passed = observe(
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\"index_workspace\",\"_meta\":{\"progressToken\":7}}}",
                "{\"jsonrpc\":\"2.0\",\"id\":\"1\",\"method\":\"tools/call\",\"params\":{\"name\":\"list_apps\"}}",
                "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/cancelled\",\"params\":{\"requestId\":1}}");

        assertThat(passed).hasSize(2);
        assertThat(passed.getFirst()).contains("\"progressToken\":7").contains(ToolCalls.REQUEST_KEY);
        assertThat(cancelled("1")).isTrue();
        assertThat(cancelled("\"1\"")).isFalse();
    }

    @Test
    void aRunningCallIsCancelledAndAFinishedOneIsForgotten() throws IOException {
        observe("{\"id\":5,\"method\":\"tools/call\",\"params\":{\"name\":\"x\"}}");
        IndexRun run = new IndexRun();
        calls.find(meta("5")).start(run);
        observe("{\"method\":\"notifications/cancelled\",\"params\":{\"requestId\":5}}");
        assertThat(run.isCancelled()).isTrue();

        calls.finish(meta("5"));
        assertThat(cancelled("5")).isFalse();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void escapedMethodsCancelQueuedAndRunningCalls(boolean escapeCall) throws IOException {
        String call = "{\"id\":5,\"method\":\"tools/call\",\"params\":{\"name\":\"x\"}}";
        String cancel = "{\"method\":\"notifications/cancelled\",\"params\":{\"requestId\":5}}";
        if (escapeCall) call = call.replace("/", "\\/");
        else cancel = cancel.replace("/", "\\/");
        observe(call, cancel);
        assertThat(cancelled("5")).isTrue();
        calls.finish(meta("5"));

        observe(call);
        IndexRun run = new IndexRun();
        calls.find(meta("5")).start(run);
        assertThat(observe(cancel)).isEmpty();
        assertThat(run.isCancelled()).isTrue();
    }

    @Test
    void otherMessagesPassUnchanged() throws IOException {
        String[] messages = {
            "{\"id\":1,\"method\":\"ping\"}",
            "tools/call but not JSON",
            "",
            "[{\"method\":\"tools/call\"}]",
            "{\"id\":2,\"method\":\"prompts/get\",\"params\":{\"text\":\"tools/call äöü €\"}}",
            "{\"method\":\"tools/call\",\"params\":null}"
        };

        assertThat(observe(messages)).containsExactly(messages);
    }

    private boolean cancelled(String id) {
        IndexRun run = new IndexRun();
        calls.find(meta(id)).start(run);
        return run.isCancelled();
    }

    private static Map<String, Object> meta(String id) {
        return Map.of(ToolCalls.REQUEST_KEY, id);
    }

    private List<String> observe(String... messages) throws IOException {
        byte[] input = String.join("\n", messages).getBytes(StandardCharsets.UTF_8);
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(calls.observe(new ByteArrayInputStream(input)), StandardCharsets.UTF_8))) {
            return reader.lines().toList();
        }
    }
}
