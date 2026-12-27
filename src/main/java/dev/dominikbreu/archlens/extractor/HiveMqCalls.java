package dev.dominikbreu.archlens.extractor;

import dev.dominikbreu.archlens.extractor.KotlinFlows.Body;
import dev.dominikbreu.archlens.extractor.KotlinFlows.Site;
import dev.dominikbreu.archlens.extractor.frontend.Invocation;
import dev.dominikbreu.archlens.extractor.frontend.Value;
import dev.dominikbreu.archlens.extractor.frontend.ValueKind;
import dev.dominikbreu.archlens.model.EntrypointType;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Finds where Kotlin code receives and sends messages with the HiveMQ MQTT client. Without the library on the
 * classpath a call belongs to it if the object it is made on comes from a type or function of the library.
 */
final class HiveMqCalls {
    private static final String LIBRARY = "com.hivemq.client.mqtt";
    private static final Set<String> TOPICS = Set.of("topic", "topicFilter");

    private final KotlinFlows flows;

    /**
     * Code that sends messages.
     *
     * @param in the code
     * @param call the call that sends
     * @param client name of the client or of the protocol's package, as far as known
     * @param topic the topic, or {@code null} if it is not a constant
     * @param sources names of the values in the message and its options
     */
    record Publication(Site in, Invocation call, String client, String topic, Set<String> sources) {}

    HiveMqCalls(KotlinFlows flows) {
        this.flows = flows;
    }

    /** Tells what makes the client run a function given to a call, or {@code null} if not a message. */
    Trigger trigger(Site in, Invocation call) {
        String name = call.callee().name();
        if (!Set.of("publishes", "subscribe", "callback").contains(name)) return null;
        String protocol = protocol(in, call);
        return protocol == null
                ? null
                : new Trigger(EntrypointType.MESSAGING_CONSUMER, protocol + "." + name, topic(in, call));
    }

    /** Lists the calls that send messages. */
    List<Publication> publications() {
        List<Publication> publications = new ArrayList<>();
        flows.bodies().forEach((in, body) -> {
            for (Invocation call : body.calls.values()) {
                if (!call.library()) continue;
                String name = call.callee().name();
                boolean sends = "publish".equals(name) || "send".equals(name) && comesFrom(in, call, "publishWith");
                String protocol = sends ? protocol(in, call) : null;
                if (protocol == null) continue;
                Set<String> sources = new LinkedHashSet<>();
                body.given.getOrDefault(call.call(), Set.of()).forEach(value -> sources.addAll(flows.names(in, value)));
                String owner = call.callee().owner();
                publications.add(new Publication(
                        in,
                        call,
                        owner.startsWith(LIBRARY) ? owner : LIBRARY + "." + protocol,
                        topic(in, call),
                        sources));
            }
        });
        return publications;
    }

    /** Names the protocol of the client a call is made on, or returns {@code null} if it is no such client. */
    private String protocol(Site in, Invocation call) {
        boolean known = false;
        for (Invocation origin : objects(in, call)) {
            String owner = origin.callee().owner();
            String name = origin.callee().name();
            if (owner.startsWith(LIBRARY + ".mqtt5") || "useMqttVersion5".equals(name)) return "mqtt5";
            if (owner.startsWith(LIBRARY + ".mqtt3") || "useMqttVersion3".equals(name)) return "mqtt3";
            known |= owner.startsWith(LIBRARY);
        }
        return known ? "mqtt" : null;
    }

    private boolean comesFrom(Site in, Invocation call, String name) {
        return objects(in, call).stream()
                .anyMatch(origin -> name.equals(origin.callee().name()));
    }

    /** Lists a call and those that made the object it is made on, nearest first. */
    private Set<Invocation> objects(Site in, Invocation call) {
        Set<Invocation> found = new LinkedHashSet<>();
        origins(in, call, found, new HashSet<>());
        return found;
    }

    private void origins(Site in, Invocation call, Set<Invocation> found, Set<Site> properties) {
        if (!found.add(call)) return;
        for (Value object : values(flows.body(in), ValueKind.RECEIVER, call.call())) {
            origins(in, object, found, properties);
        }
    }

    private void origins(Site in, Value value, Set<Invocation> found, Set<Site> properties) {
        if (value.kind() == ValueKind.RESULT) {
            Invocation made = flows.body(in).calls.get(value.call());
            if (made != null && made.library()) origins(in, made, found, properties);
        } else if (value.kind() == ValueKind.PROPERTY) {
            Site property = flows.site(in.module(), value.symbol());
            if (!properties.add(property)) return;
            flows.initial(property)
                    .forEach((at, values) -> values.forEach(first -> origins(at, first, found, properties)));
        }
    }

    /** Finds the only constant topic in the message or subscription a call is given. */
    private String topic(Site in, Invocation call) {
        Set<Value> topics = new HashSet<>();
        Body body = flows.body(in);
        List<Integer> open = new ArrayList<>(List.of(call.call()));
        Set<Integer> seen = new HashSet<>(open);
        while (!open.isEmpty()) {
            int number = open.removeLast();
            Invocation made = body.calls.get(number);
            if (made != null && made.library() && TOPICS.contains(made.callee().name())) {
                body.sources.forEach((to, from) -> {
                    if (to.kind() == ValueKind.ARGUMENT && to.call() == number) topics.addAll(constants(in, from));
                });
            }
            for (Value given : body.given.getOrDefault(number, Set.of())) {
                if (given.kind() == ValueKind.RESULT && seen.add(given.call())) open.add(given.call());
            }
        }
        return topics.size() == 1 && topics.iterator().next().kind() == ValueKind.LITERAL
                ? topics.iterator().next().name()
                : null;
    }

    private Set<Value> constants(Site in, Set<Value> values) {
        Set<Value> constants = new HashSet<>();
        for (Value value : values) {
            Map<Site, Set<Value>> initial = value.kind() == ValueKind.PROPERTY
                    ? flows.initial(flows.site(in.module(), value.symbol()))
                    : Map.of();
            if (initial.isEmpty()) constants.add(value);
            initial.values().forEach(constants::addAll);
        }
        return constants;
    }

    private static Set<Value> values(Body body, ValueKind kind, int call) {
        return body.sources.getOrDefault(Value.of(kind, call), Set.of());
    }
}
