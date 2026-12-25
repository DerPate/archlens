package dev.dominikbreu.archlens.mcp;

import dev.dominikbreu.archlens.extractor.IndexRun;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Connects {@code notifications/cancelled} with the tool call it means. The MCP SDK drops that notification
 * and does not tell a tool the id of its request, so both are picked up from the client's messages before the
 * SDK reads them.
 */
final class ToolCalls {
    /** Key in a request's {@code _meta} that carries its id to the tool. */
    static final String REQUEST_KEY = "dev.dominikbreu.archlens/request";

    private static final JsonMapper JSON = JsonMapper.builder().build();

    /** Calls that were received and not answered yet. */
    private final Map<String, Call> open = new ConcurrentHashMap<>();

    /** A call and, once it has started, its run. */
    static final class Call {
        private boolean cancelled;
        private IndexRun run;

        private synchronized void cancel() {
            cancelled = true;
            if (run != null) run.cancel();
        }

        /**
         * Connects the call with the run that carries it out.
         *
         * @param started the run, which is cancelled at once if the call already was
         */
        synchronized void start(IndexRun started) {
            run = started;
            if (cancelled) started.cancel();
        }
    }

    /**
     * Passes the client's messages through, noting tool calls and cancellations.
     *
     * @param client the client's messages, one per line
     * @return the messages for the SDK
     */
    InputStream observe(InputStream client) {
        return new Lines(client);
    }

    /**
     * Finds the call a tool is answering.
     *
     * @param meta the request's {@code _meta}, may be {@code null}
     * @return the call; an unknown one can never be cancelled
     */
    Call find(Map<String, Object> meta) {
        Object id = meta == null ? null : meta.get(REQUEST_KEY);
        Call call = id == null ? null : open.get(id.toString());
        return call == null ? new Call() : call;
    }

    /**
     * Forgets a call that is over.
     *
     * @param meta the request's {@code _meta}, may be {@code null}
     */
    void finish(Map<String, Object> meta) {
        Object id = meta == null ? null : meta.get(REQUEST_KEY);
        if (id != null) open.remove(id.toString());
    }

    /** Returns the message to pass on, or {@code null} if it is dealt with. */
    private byte[] receive(byte[] line) {
        String text = new String(line, StandardCharsets.UTF_8);
        // Most messages are neither, and parsing them twice would be a waste.
        if (!text.contains("tools/call") && !text.contains("notifications/cancelled")) return line;
        try {
            if (!(JSON.readTree(text) instanceof ObjectNode message)) return line;
            String method = message.path("method").asString("");
            JsonNode params = message.path("params");
            if ("notifications/cancelled".equals(method)) {
                Call call = open.get(params.path("requestId").toString());
                if (call != null) call.cancel();
                return null;
            }
            JsonNode id = message.get("id");
            if (!"tools/call".equals(method) || id == null || !(params instanceof ObjectNode call)) return line;
            JsonNode meta = call.get("_meta");
            // The id's JSON keeps the number 1 and the text "1" apart.
            (meta instanceof ObjectNode given ? given : call.putObject("_meta")).put(REQUEST_KEY, id.toString());
            open.put(id.toString(), new Call());
            return (message + "\n").getBytes(StandardCharsets.UTF_8);
        } catch (JacksonException _) {
            // The SDK answers malformed messages.
            return line;
        }
    }

    /** Serves whole lines, so that a message is complete when it is looked at. */
    private final class Lines extends InputStream {
        private final InputStream source;
        private byte[] line = new byte[0];
        private int next;

        private Lines(InputStream source) {
            this.source = source;
        }

        /**
         * Reads one byte.
         *
         * @return the byte, or -1 at the end
         */
        @Override
        public int read() throws IOException {
            return fill() ? line[next++] & 0xff : -1;
        }

        /**
         * Reads from the current line.
         *
         * @param target receives the bytes
         * @param offset where to start in the target
         * @param length most bytes to read
         * @return number of bytes, or -1 at the end
         */
        @Override
        public int read(byte[] target, int offset, int length) throws IOException {
            Objects.checkFromIndexSize(offset, length, target.length);
            if (length == 0) return 0;
            if (!fill()) return -1;
            int count = Math.min(length, line.length - next);
            System.arraycopy(line, next, target, offset, count);
            next += count;
            return count;
        }

        /**
         * Counts the bytes that can be read without waiting.
         *
         * @return rest of the current line
         */
        @Override
        public int available() {
            return line.length - next;
        }

        /**
         * Closes the client's stream.
         */
        @Override
        public void close() throws IOException {
            source.close();
        }

        /** Makes sure there is something to serve; returns {@code false} at the end. */
        private boolean fill() throws IOException {
            while (next == line.length) {
                byte[] read = readLine();
                if (read.length == 0) return false;
                byte[] passed = receive(read);
                if (passed != null) {
                    line = passed;
                    next = 0;
                }
            }
            return true;
        }

        private byte[] readLine() throws IOException {
            ByteArrayOutputStream read = new ByteArrayOutputStream(256);
            for (int value; (value = source.read()) >= 0; ) {
                read.write(value);
                if (value == '\n') break;
            }
            return read.toByteArray();
        }
    }
}
