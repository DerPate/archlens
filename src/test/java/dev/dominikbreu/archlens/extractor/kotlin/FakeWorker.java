package dev.dominikbreu.archlens.extractor.kotlin;

import dev.dominikbreu.archlens.extractor.frontend.Language;
import dev.dominikbreu.archlens.extractor.frontend.ModuleFacts;
import dev.dominikbreu.archlens.extractor.frontend.ReferenceCounts;
import dev.dominikbreu.archlens.extractor.frontend.wire.Frame;
import dev.dominikbreu.archlens.extractor.frontend.wire.FrameChannel;
import dev.dominikbreu.archlens.extractor.frontend.wire.Job;
import dev.dominikbreu.archlens.extractor.frontend.wire.RecordCodec;
import java.io.IOException;
import java.util.List;

/** A worker process without a compiler. The id of a job's first module says how to behave. */
final class FakeWorker {
    private FakeWorker() {}

    static void main(String[] args) throws Exception {
        String startup = args.length > 0 ? args[0] : "";
        if ("silent".equals(startup)) Thread.sleep(60_000);
        FrameChannel channel = new FrameChannel(System.in, System.out);
        channel.write(
                Frame.text(Frame.Type.READY, 0, "outdated".equals(startup) ? "archlens-kotlin/0" : Frame.VERSION));
        long previous = 0;
        for (Frame frame; (frame = channel.read()) != null; ) {
            switch (frame.type()) {
                case STOP -> System.exit(0);
                case CANCEL -> {} // Too late, or ignored on purpose.
                default -> {
                    answer(channel, frame, previous);
                    previous = frame.job();
                }
            }
        }
    }

    private static void answer(FrameChannel channel, Frame frame, long previous) throws Exception {
        Job job = RecordCodec.decode(Job.class, frame.body());
        String behavior = job.modules().getFirst().id();
        long id = frame.job();
        switch (behavior) {
            case "crash" -> {
                facts(channel, id, behavior);
                System.exit(3);
            }
            case "stale" -> {
                facts(channel, previous, behavior);
                channel.write(new Frame(Frame.Type.DONE, previous, new byte[0]));
            }
            case "garbage" -> {
                System.out.print("Picked up a message that belongs on stderr");
                System.out.flush();
            }
            case "undecodable" -> channel.write(new Frame(Frame.Type.FACTS, id, new byte[] {9}));
            case "hang" -> Thread.sleep(60_000);
            case "slow" -> {
                facts(channel, id, behavior);
                while (channel.read().type() != Frame.Type.CANCEL) Thread.onSpinWait();
                channel.write(new Frame(Frame.Type.CANCELLED, id, new byte[0]));
            }
            case "failing" -> channel.write(Frame.text(Frame.Type.FAILED, id, "out of ideas"));
            default -> {
                facts(channel, id, behavior);
                channel.write(new Frame(Frame.Type.DONE, id, new byte[0]));
            }
        }
    }

    private static void facts(FrameChannel channel, long job, String module) throws IOException {
        ModuleFacts facts = new ModuleFacts(
                module,
                Language.KOTLIN,
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                ReferenceCounts.NONE,
                List.of(),
                List.of(),
                List.of());
        channel.write(new Frame(Frame.Type.FACTS, job, RecordCodec.encode(facts)));
    }
}
