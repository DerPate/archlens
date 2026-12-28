package dev.dominikbreu.archlens.extractor.frontend.wire;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.dominikbreu.archlens.extractor.frontend.CallableDeclaration;
import dev.dominikbreu.archlens.extractor.frontend.CallableKind;
import dev.dominikbreu.archlens.extractor.frontend.FrontendDiagnostic;
import dev.dominikbreu.archlens.extractor.frontend.FrontendModule;
import dev.dominikbreu.archlens.extractor.frontend.FrontendSettings;
import dev.dominikbreu.archlens.extractor.frontend.Language;
import dev.dominikbreu.archlens.extractor.frontend.ModuleFacts;
import dev.dominikbreu.archlens.extractor.frontend.PropertyDeclaration;
import dev.dominikbreu.archlens.extractor.frontend.PropertyTrait;
import dev.dominikbreu.archlens.extractor.frontend.ReferenceCounts;
import dev.dominikbreu.archlens.extractor.frontend.ReferenceKind;
import dev.dominikbreu.archlens.extractor.frontend.ResolutionStatus;
import dev.dominikbreu.archlens.extractor.frontend.Severity;
import dev.dominikbreu.archlens.extractor.frontend.SourceFile;
import dev.dominikbreu.archlens.extractor.frontend.SymbolKey;
import dev.dominikbreu.archlens.extractor.frontend.SymbolReference;
import dev.dominikbreu.archlens.extractor.frontend.TypeDeclaration;
import dev.dominikbreu.archlens.extractor.frontend.TypeKind;
import dev.dominikbreu.archlens.extractor.sourcefacts.SourceLocation;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;

class WireTest {

    private static final SymbolKey KEY =
            SymbolKey.callable("p.Größe.kt", "läuft\t\n", "kotlin.String", List.of("a", "b"));
    private static final ModuleFacts FACTS = new ModuleFacts(
            "shop",
            Language.KOTLIN,
            List.of(new TypeDeclaration(
                    SymbolKey.type("p.T"), List.of(), TypeKind.VALUE_CLASS, null, List.of("p.S"), at(1))),
            List.of(new CallableDeclaration(
                    KEY,
                    List.of(KEY),
                    CallableKind.LAMBDA,
                    SymbolKey.property("p.T", "x"),
                    List.of("it"),
                    null,
                    at(2))),
            List.of(new PropertyDeclaration(
                    SymbolKey.property("p.T", "x"),
                    List.of(),
                    "kotlin.Int",
                    true,
                    List.of(PropertyTrait.DELEGATED),
                    at(3))),
            List.of(new SymbolReference(
                    KEY, ReferenceKind.CALL, null, ResolutionStatus.AMBIGUOUS, true, "missing()", at(4))),
            new ReferenceCounts(1, 2, 3, 4),
            List.of(KEY),
            List.of("Broken.kt"),
            List.of(new FrontendDiagnostic(Severity.WARNING, "syntax", "odd", null)));

    @Test
    void recordsArriveUnchanged() throws Exception {
        Job job = new Job(List.of(new FrontendModule(
                "shop",
                "/work/shop",
                List.of(new SourceFile(Language.JAVA, "src/A.java", null)),
                List.of("other"),
                List.of("/lib/a.jar"),
                new FrontendSettings("2.1", null))));

        assertThat(RecordCodec.decode(ModuleFacts.class, RecordCodec.encode(FACTS)))
                .isEqualTo(FACTS);
        assertThat(RecordCodec.decode(Job.class, RecordCodec.encode(job))).isEqualTo(job);
    }

    @Test
    void damagedRecordsAreRejected() {
        byte[] bytes = RecordCodec.encode(FACTS);
        for (int length = 0; length < bytes.length; length++) {
            byte[] shortened = Arrays.copyOf(bytes, length);
            assertThatThrownBy(() -> RecordCodec.decode(ModuleFacts.class, shortened))
                    .isInstanceOf(ProtocolException.class);
        }
        assertThatThrownBy(() -> RecordCodec.decode(ModuleFacts.class, Arrays.copyOf(bytes, bytes.length + 1)))
                .isInstanceOf(ProtocolException.class);
        // The count of an empty job claims two billion modules.
        assertThatThrownBy(() -> RecordCodec.decode(Job.class, new byte[] {1, 127, -1, -1, -1}))
                .isInstanceOf(ProtocolException.class);
    }

    @Test
    void framesArriveInOrderAndEndCleanly() throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        FrameChannel sender = new FrameChannel(InputStream.nullInputStream(), bytes);
        sender.write(Frame.text(Frame.Type.READY, 0, Frame.VERSION));
        sender.write(new Frame(Frame.Type.FACTS, 7, new byte[0]));

        FrameChannel receiver = receive(bytes.toByteArray());
        assertThat(receiver.read().text()).isEqualTo(Frame.VERSION);
        Frame facts = receiver.read();
        assertThat(facts.type()).isEqualTo(Frame.Type.FACTS);
        assertThat(facts.job()).isEqualTo(7);
        assertThat(receiver.read()).isNull();
    }

    @Test
    void invalidFramesAreRejected() throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        new FrameChannel(InputStream.nullInputStream(), bytes).write(new Frame(Frame.Type.FACTS, 1, new byte[3]));
        byte[] frame = bytes.toByteArray();

        assertThatThrownBy(() -> receive(Arrays.copyOf(frame, 5)).read()).isInstanceOf(EOFException.class);
        assertThatThrownBy(() -> receive(Arrays.copyOf(frame, 15)).read()).isInstanceOf(EOFException.class);
        assertThatThrownBy(() -> receive(new byte[] {'P', 'i', 'c'}).read()).isInstanceOf(ProtocolException.class);
        byte[] negative = frame.clone();
        negative[9] = -1;
        assertThatThrownBy(() -> receive(negative).read()).isInstanceOf(ProtocolException.class);
        byte[] oversized = frame.clone();
        oversized[9] = 127;
        assertThatThrownBy(() -> receive(oversized).read()).isInstanceOf(ProtocolException.class);
        assertThatThrownBy(() -> new FrameChannel(InputStream.nullInputStream(), OutputStream.nullOutputStream())
                        .write(new Frame(Frame.Type.FACTS, 1, new byte[FrameChannel.MAX_BODY + 1])))
                .isInstanceOf(ProtocolException.class);
    }

    private static FrameChannel receive(byte[] bytes) {
        return new FrameChannel(new ByteArrayInputStream(bytes), OutputStream.nullOutputStream());
    }

    private static SourceLocation at(int line) {
        return new SourceLocation("src/T.kt", line);
    }

    @Test
    void factsOfAnyModuleFitIntoFrames() throws Exception {
        // Dense code gives about 1,500 facts per file; this is a module of several hundred files.
        SymbolKey caller = SymbolKey.callable(
                "com.example.application.orders.processing.OrderProcessingService", "processOrder", null, List.of("a"));
        List<SymbolReference> references = new ArrayList<>();
        for (int i = 0; i < 400_000; i++) {
            references.add(new SymbolReference(
                    caller, ReferenceKind.CALL, caller, ResolutionStatus.RESOLVED, false, "processOrder", at(i)));
        }
        ModuleFacts large = new ModuleFacts(
                "shop",
                Language.KOTLIN,
                FACTS.types(),
                FACTS.callables(),
                FACTS.properties(),
                references,
                FACTS.counts(),
                FACTS.mains(),
                FACTS.failedSources(),
                FACTS.diagnostics());

        List<ModuleFacts> received = new ArrayList<>();
        for (ModuleFacts part : large.split()) {
            byte[] body = RecordCodec.encode(part);
            assertThat(body.length).isLessThan(FrameChannel.MAX_BODY / 8);
            received.add(RecordCodec.decode(ModuleFacts.class, body));
        }

        assertThat(received).hasSizeGreaterThan(1);
        assertThat(ModuleFacts.join(received)).containsExactly(large);
        assertThat(FACTS.split()).containsExactly(FACTS);
    }

    @Test
    void repeatedTextsAreSentOnce() {
        String text = "com.example.application.orders.processing.OrderProcessingService";
        List<SymbolKey> keys = Collections.nCopies(1000, SymbolKey.type(text));
        ModuleFacts facts = new ModuleFacts(
                text,
                Language.KOTLIN,
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                ReferenceCounts.NONE,
                keys,
                List.of(),
                List.of());

        assertThat(RecordCodec.encode(facts).length).isLessThan(30_000);
    }
}
