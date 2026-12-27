package dev.dominikbreu.archlens.extractor;

import dev.dominikbreu.archlens.model.*;
import dev.dominikbreu.archlens.model.ids.AppId;
import java.util.*;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import spoon.reflect.code.CtExpression;
import spoon.reflect.code.CtLiteral;
import spoon.reflect.declaration.*;

/**
 * Extracts Quarkus, CDI, JAX-RS, scheduler, REST client, and JPA architecture elements.
 */
public class QuarkusExtractor {

    /** Technology label assigned to Quarkus-discovered components. */
    private static final String QUARKUS = "quarkus";

    /** Technology and stereotype label assigned to WebSocket endpoints. */
    private static final String WEBSOCKET = "websocket";

    /** Evidence label used when an architecture element comes from an annotation. */
    private static final String ANNOTATION = "annotation";

    /** Interface type assigned to inbound messaging channels. */
    private static final String MESSAGING_CONSUMER = "messaging_consumer";

    /** Interface type assigned to outbound messaging channels. */
    private static final String MESSAGING_PRODUCER = "messaging_producer";

    private static final Set<String> CDI_SCOPE_ANNOTATIONS = Set.of(
            "javax.enterprise.context.ApplicationScoped",
            "jakarta.enterprise.context.ApplicationScoped",
            "javax.enterprise.context.RequestScoped",
            "jakarta.enterprise.context.RequestScoped",
            "javax.enterprise.context.SessionScoped",
            "jakarta.enterprise.context.SessionScoped",
            "javax.inject.Singleton",
            "jakarta.inject.Singleton");

    /** Recognized Java EE and Jakarta REST path annotations. */
    private static final Set<String> JAX_RS_PATH = Set.of("javax.ws.rs.Path", "jakarta.ws.rs.Path");

    private static final Set<String> REST_CLIENT_ANNOTATIONS = Set.of(
            "org.eclipse.microprofile.rest.client.inject.RegisterRestClient",
            "org.eclipse.microprofile.rest.client.inject.RestClient",
            "io.quarkus.rest.client.reactive.RegisterRestClient");

    private static final Set<String> HTTP_METHOD_ANNOTATIONS = Set.of(
            "javax.ws.rs.GET", "jakarta.ws.rs.GET",
            "javax.ws.rs.POST", "jakarta.ws.rs.POST",
            "javax.ws.rs.PUT", "jakarta.ws.rs.PUT",
            "javax.ws.rs.DELETE", "jakarta.ws.rs.DELETE",
            "javax.ws.rs.PATCH", "jakarta.ws.rs.PATCH",
            "javax.ws.rs.HEAD", "jakarta.ws.rs.HEAD",
            "javax.ws.rs.OPTIONS", "jakarta.ws.rs.OPTIONS");

    private static final Set<String> SCHEDULED_ANNOTATIONS =
            Set.of("io.quarkus.scheduler.Scheduled", "javax.ejb.Schedule", "jakarta.ejb.Schedule");

    private static final Set<String> ENTITY_ANNOTATIONS =
            Set.of("javax.persistence.Entity", "jakarta.persistence.Entity");

    private static final Set<String> INCOMING_ANNOTATIONS =
            Set.of("org.eclipse.microprofile.reactive.messaging.Incoming");

    private static final Set<String> OUTGOING_ANNOTATIONS =
            Set.of("org.eclipse.microprofile.reactive.messaging.Outgoing");

    private static final Set<String> CHANNEL_ANNOTATIONS = Set.of(
            "org.eclipse.microprofile.reactive.messaging.Channel",
            "io.smallrye.reactive.messaging.annotations.Channel");

    private static final Set<String> WS_ENDPOINT_ANNOTATIONS =
            Set.of("javax.websocket.server.ServerEndpoint", "jakarta.websocket.server.ServerEndpoint");

    private static final Set<String> WS_ON_MESSAGE_ANNOTATIONS =
            Set.of("javax.websocket.OnMessage", "jakarta.websocket.OnMessage");

    /** Recognized Java EE and Jakarta REST response media-type annotations. */
    private static final Set<String> JAX_RS_PRODUCES = Set.of("javax.ws.rs.Produces", "jakarta.ws.rs.Produces");

    /** Simple type names that identify server-sent-event method signatures. */
    private static final Set<String> SSE_EVENT_SINK_TYPES = Set.of("SseEventSink", "Sse");

    /** Quarkus annotations that declare gRPC services. */
    private static final Set<String> GRPC_SERVICE_ANNOTATIONS = Set.of("io.quarkus.grpc.GrpcService");

    /** gRPC service interfaces recognized without requiring Quarkus annotations. */
    private static final Set<String> GRPC_BINDABLE_SERVICE_TYPES = Set.of("io.grpc.BindableService");

    private static final Set<String> KAFKA_PRODUCER_TYPES =
            Set.of("org.apache.kafka.clients.producer.KafkaProducer", "org.apache.kafka.clients.producer.Producer");

    private static final Set<String> KAFKA_CONSUMER_TYPES =
            Set.of("org.apache.kafka.clients.consumer.KafkaConsumer", "org.apache.kafka.clients.consumer.Consumer");

    /** Matches Paho v3/v5 ({@code MqttClient}, {@code IMqttAsyncClient}) and HiveMQ ({@code Mqtt3Client}, {@code Mqtt5AsyncClient}, {@code Mqtt5BlockingClient}, {@code Mqtt5RxClient}). */
    private static final java.util.regex.Pattern MQTT_CLIENT_NAME =
            java.util.regex.Pattern.compile("^I?Mqtt[35]?(Async|Blocking|Rx)?Client$");

    /** Topic marker used when a raw client has no statically resolvable call site. */
    private static final String UNRESOLVED_TOPIC = "(unresolved)";

    /** Resolves producer and consumer operations performed through raw messaging-client fields. */
    private final MessagingCallSiteResolver callSiteResolver = new MessagingCallSiteResolver();

    /** Annotations that make a type a component. Annotations of its members can do so too. */
    static final Set<String> COMPONENT_ANNOTATIONS = Stream.of(
                    REST_CLIENT_ANNOTATIONS,
                    JAX_RS_PATH,
                    WS_ENDPOINT_ANNOTATIONS,
                    GRPC_SERVICE_ANNOTATIONS,
                    CDI_SCOPE_ANNOTATIONS)
            .flatMap(Set::stream)
            .collect(Collectors.toUnmodifiableSet());

    /** Creates a Quarkus extractor using built-in annotation rules. */
    public QuarkusExtractor() {}

    /**
     * Adds Quarkus architecture elements to the model for one application.
     *
     * @param types Spoon types in the application or module
     * @param model architecture model to update
     * @param appId owning application identifier
     */
    public void extract(Collection<CtType<?>> types, ArchitectureModel model, AppId appId) {
        Set<dev.dominikbreu.archlens.model.ids.ComponentId> existingIds = new HashSet<>();
        for (Component c : model.components) existingIds.add(c.id);

        for (CtType<?> type : types) {
            Component component = tryExtractComponent(type, appId);
            if (component == null || existingIds.contains(component.id)) continue;

            existingIds.add(component.id);
            model.components.add(component);
            model.applications.stream()
                    .filter(a -> a.id.equals(appId))
                    .findFirst()
                    .ifPresent(a -> a.componentIds.add(component.id));

            extractEntrypoints(type, component, model);
        }
    }

    /**
     * Classification assigned to a Spoon type before its component is created.
     *
     * @param type architectural component category
     * @param technology framework or protocol that caused the match
     * @param stereotypes additional roles inferred from annotations and naming
     */
    private record ComponentClassification(ComponentType type, String technology, List<String> stereotypes) {}

    /** Creates a component for a recognized Quarkus construct, or returns {@code null} for unrelated types. */
    private Component tryExtractComponent(CtType<?> type, AppId appId) {
        ComponentClassification classification = classifyComponent(type);
        if (classification == null) return null;

        Component c = new Component();
        c.id = dev.dominikbreu.archlens.model.ids.ComponentId.of(type.getQualifiedName());
        c.type = classification.type();
        c.name = type.getSimpleName();
        c.qualifiedName = type.getQualifiedName();
        c.module = appId;
        c.technology = classification.technology();
        c.stereotypes = classification.stereotypes();
        c.source = new SourceInfo(getFile(type), getLine(type), ANNOTATION, 0.9);
        return c;
    }

    /** Classifies entities, clients, resources, schedulers, and CDI or messaging services in precedence order. */
    private ComponentClassification classifyComponent(CtType<?> type) {
        List<String> stereotypes = new ArrayList<>();
        if (PersistenceEntityTypes.isEntity(type)) {
            stereotypes.add("entity");
            return new ComponentClassification(ComponentType.ENTITY, "jpa", stereotypes);
        }
        if (hasAnnotation(type, REST_CLIENT_ANNOTATIONS)) {
            stereotypes.add("rest-client");
            if (type.isInterface()) stereotypes.add("interface");
            return new ComponentClassification(ComponentType.HTTP_CLIENT, "microprofile-rest-client", stereotypes);
        }
        if (hasAnnotation(type, JAX_RS_PATH)) {
            stereotypes.add("jax-rs");
            return new ComponentClassification(ComponentType.REST_RESOURCE, QUARKUS, stereotypes);
        }
        if (hasAnnotation(type, WS_ENDPOINT_ANNOTATIONS)) {
            stereotypes.add(WEBSOCKET);
            return new ComponentClassification(ComponentType.REST_RESOURCE, WEBSOCKET, stereotypes);
        }
        if (hasAnnotation(type, GRPC_SERVICE_ANNOTATIONS) || implementsGrpcBindable(type)) {
            stereotypes.add("grpc");
            return new ComponentClassification(ComponentType.REST_RESOURCE, "grpc", stereotypes);
        }
        if (type.getMethods().stream().anyMatch(m -> hasAnnotation(m, SCHEDULED_ANNOTATIONS))) {
            stereotypes.add("scheduled");
            return new ComponentClassification(ComponentType.SCHEDULER, QUARKUS, stereotypes);
        }
        boolean hasMessaging = hasMessaging(type);
        if (hasAnnotation(type, CDI_SCOPE_ANNOTATIONS) || hasMessaging) {
            ComponentType compType = cdiComponentType(type, stereotypes);
            if (hasMessaging) stereotypes.add("messaging");
            return new ComponentClassification(compType, QUARKUS, stereotypes);
        }
        return null;
    }

    /** Reports whether a type consumes, produces, injects a channel, or owns a recognized raw messaging client. */
    private boolean hasMessaging(CtType<?> type) {
        return type.getMethods().stream()
                        .anyMatch(m -> hasAnnotation(m, INCOMING_ANNOTATIONS) || hasAnnotation(m, OUTGOING_ANNOTATIONS))
                || type.getFields().stream().anyMatch(f -> hasAnnotation(f, CHANNEL_ANNOTATIONS))
                || type.getFields().stream().anyMatch(f -> classifyRawClientField(f) != null);
    }

    /** Infers a CDI component role from conventional repository, service, client, and proxy suffixes. */
    private ComponentType cdiComponentType(CtType<?> type, List<String> stereotypes) {
        String lower = type.getSimpleName().toLowerCase();
        if (lower.endsWith("repository") || lower.endsWith("repo") || lower.endsWith("dao")) {
            stereotypes.add("repository");
            return ComponentType.REPOSITORY;
        }
        if (lower.endsWith("service")) {
            stereotypes.add("service");
            return ComponentType.SERVICE;
        }
        if (lower.endsWith("client") || lower.endsWith("proxy")) {
            stereotypes.add("client");
            return ComponentType.HTTP_CLIENT;
        }
        return ComponentType.SERVICE;
    }

    /** Dispatches entrypoint and interface extraction for one classified component. */
    private void extractEntrypoints(CtType<?> type, Component component, ArchitectureModel model) {
        String classBasePath = getAnnotationStringValue(type, JAX_RS_PATH);
        String wsClassPath = getAnnotationStringValue(type, WS_ENDPOINT_ANNOTATIONS);

        if ("grpc".equals(component.technology)) {
            emitGrpcEntrypoints(type, component, model);
            return;
        }

        for (CtMethod<?> method : type.getMethods()) {
            extractMethodEntrypoint(method, type, component, model, classBasePath, wsClassPath);
        }
        extractEmitterFieldEntrypoints(type, component, model);
        extractRawClientInterfaces(type, component, model);
        extractRestClientInterfaces(type, component, model, classBasePath);
    }

    /** Adds the WebSocket, REST, scheduled, and messaging elements declared by one method. */
    private void extractMethodEntrypoint(
            CtMethod<?> method,
            CtType<?> type,
            Component component,
            ArchitectureModel model,
            String classBasePath,
            String wsClassPath) {
        if (hasAnnotation(method, WS_ON_MESSAGE_ANNOTATIONS)) {
            addWebSocketEntrypoint(method, type, component, model, wsClassPath);
            return;
        }
        String httpMethod = getHttpMethod(method);
        if (httpMethod != null && component.type != ComponentType.HTTP_CLIENT) {
            addRestEntrypoint(method, type, component, model, classBasePath, httpMethod);
            return;
        }
        if (hasAnnotation(method, SCHEDULED_ANNOTATIONS)) {
            addScheduledEntrypoint(method, type, component, model);
        }
        addChannelEntrypoints(method, type, component, model);
    }

    /** Adds an {@code OnMessage} method as a WebSocket entrypoint at its class-level endpoint path. */
    private void addWebSocketEntrypoint(
            CtMethod<?> method, CtType<?> type, Component component, ArchitectureModel model, String wsClassPath) {
        Entrypoint ep = new Entrypoint();
        ep.id = new dev.dominikbreu.archlens.model.ids.EntrypointId(
                dev.dominikbreu.archlens.model.ids.ComponentId.of(type.getQualifiedName()),
                method.getSimpleName(),
                WEBSOCKET);
        ep.type = EntrypointType.WEBSOCKET_ENDPOINT;
        ep.name = method.getSimpleName();
        ep.path = wsClassPath;
        ep.componentId = component.id;
        ep.source = new SourceInfo(getFile(method), getLine(method), ANNOTATION, 1.0);
        model.entrypoints.add(ep);
    }

    /** Adds a REST or SSE entrypoint and its corresponding exposed interface. */
    private void addRestEntrypoint(
            CtMethod<?> method,
            CtType<?> type,
            Component component,
            ArchitectureModel model,
            String classBasePath,
            String httpMethod) {
        String methodPath = getAnnotationStringValue(method, JAX_RS_PATH);
        String fullPath = combinePaths(classBasePath, methodPath);
        boolean isSse = isSseEndpoint(method, type);
        Entrypoint ep = new Entrypoint();
        ep.id = new dev.dominikbreu.archlens.model.ids.EntrypointId(
                dev.dominikbreu.archlens.model.ids.ComponentId.of(type.getQualifiedName()),
                method.getSimpleName(),
                isSse ? "sse" : "");
        ep.type = isSse ? EntrypointType.SSE_ENDPOINT : EntrypointType.REST_ENDPOINT;
        ep.name = method.getSimpleName();
        ep.httpMethod = httpMethod;
        ep.path = fullPath;
        ep.componentId = component.id;
        ep.source = new SourceInfo(getFile(method), getLine(method), ANNOTATION, 1.0);
        model.entrypoints.add(ep);
        addInterface(
                method,
                component,
                isSse ? "sse_endpoint" : "rest_endpoint",
                httpMethod + " " + fullPath,
                fullPath,
                model);
    }

    /** Adds a scheduled method and captures its cron or fixed-interval trigger when declared. */
    private void addScheduledEntrypoint(
            CtMethod<?> method, CtType<?> type, Component component, ArchitectureModel model) {
        Entrypoint ep = new Entrypoint();
        ep.id = new dev.dominikbreu.archlens.model.ids.EntrypointId(
                dev.dominikbreu.archlens.model.ids.ComponentId.of(type.getQualifiedName()),
                method.getSimpleName(),
                "scheduled");
        ep.type = EntrypointType.SCHEDULER;
        ep.name = method.getSimpleName();
        ep.componentId = component.id;
        ep.source = new SourceInfo(getFile(method), getLine(method), ANNOTATION, 1.0);
        String cron = getAnnotationAttributeValue(method, SCHEDULED_ANNOTATIONS, "cron");
        String every = getAnnotationAttributeValue(method, SCHEDULED_ANNOTATIONS, "every");
        if (!cron.isEmpty()) {
            ep.triggerKind = "CRON";
            ep.triggerExpression = cron;
        } else if (!every.isEmpty()) {
            ep.triggerKind = "EVERY";
            ep.triggerExpression = every;
        }
        model.entrypoints.add(ep);
    }

    /** Adds consumer and producer entrypoints and interfaces for MicroProfile channel annotations. */
    private void addChannelEntrypoints(
            CtMethod<?> method, CtType<?> type, Component component, ArchitectureModel model) {
        String incomingChannel = getAnnotationStringValue(method, INCOMING_ANNOTATIONS);
        if (!incomingChannel.isEmpty()) {
            addMessagingEntrypoint(
                    method, type, component, EntrypointType.MESSAGING_CONSUMER, incomingChannel, "in", model);
            addMessagingInterface(method, component, MESSAGING_CONSUMER, incomingChannel, model);
        }
        String outgoingChannel = getAnnotationStringValue(method, OUTGOING_ANNOTATIONS);
        if (!outgoingChannel.isEmpty()) {
            addMessagingEntrypoint(
                    method, type, component, EntrypointType.MESSAGING_PRODUCER, outgoingChannel, "out", model);
            addMessagingInterface(method, component, MESSAGING_PRODUCER, outgoingChannel, model);
        }
    }

    /** Adds producer entrypoints and interfaces for fields injected with a messaging channel. */
    private void extractEmitterFieldEntrypoints(CtType<?> type, Component component, ArchitectureModel model) {
        for (CtField<?> field : type.getFields()) {
            String channel = getAnnotationStringValue(field, CHANNEL_ANNOTATIONS);
            if (channel.isEmpty()) continue;
            Entrypoint ep = new Entrypoint();
            ep.id = new dev.dominikbreu.archlens.model.ids.EntrypointId(
                    dev.dominikbreu.archlens.model.ids.ComponentId.of(type.getQualifiedName()),
                    field.getSimpleName(),
                    "emitter:" + channel);
            ep.type = EntrypointType.MESSAGING_PRODUCER;
            ep.name = field.getSimpleName();
            ep.channelName = channel;
            ep.broker = MessagingBroker.UNKNOWN;
            ep.componentId = component.id;
            ep.source = new SourceInfo(getFile(field), getLine(field), ANNOTATION, 1.0);
            model.entrypoints.add(ep);
            addMessagingInterface(field, component, MESSAGING_PRODUCER, channel, model);
        }
    }

    /** Resolves Kafka and MQTT field call sites and emits their producer or consumer interfaces. */
    private void extractRawClientInterfaces(CtType<?> type, Component component, ArchitectureModel model) {
        Map<String, MessagingCallSiteResolver.TrackedField> trackedFields = new LinkedHashMap<>();
        Map<String, RawClientKind> kinds = new LinkedHashMap<>();
        for (CtField<?> field : type.getFields()) {
            RawClientKind kind = classifyRawClientField(field);
            if (kind == null) continue;
            kinds.put(field.getSimpleName(), kind);
            MessagingCallSiteResolver.Role roleHint =
                    switch (kind.role) {
                        case PRODUCER -> MessagingCallSiteResolver.Role.PRODUCER;
                        case CONSUMER -> MessagingCallSiteResolver.Role.CONSUMER;
                        case BIDIRECTIONAL -> null;
                    };
            trackedFields.put(field.getSimpleName(), new MessagingCallSiteResolver.TrackedField(kind.broker, roleHint));
        }

        Map<String, List<MessagingCallSiteResolver.Finding>> findingsByField = new LinkedHashMap<>();
        for (MessagingCallSiteResolver.Finding f : callSiteResolver.resolve(type, trackedFields)) {
            findingsByField
                    .computeIfAbsent(f.fieldName(), k -> new ArrayList<>())
                    .add(f);
        }

        for (CtField<?> field : type.getFields()) {
            RawClientKind kind = kinds.get(field.getSimpleName());
            if (kind == null) continue;
            emitRawClientInterface(field, kind, findingsByField.get(field.getSimpleName()), component, model);
        }
    }

    /** Emits call-site-specific interfaces, falling back to one unresolved field-type interface. */
    private void emitRawClientInterface(
            CtField<?> field,
            RawClientKind kind,
            List<MessagingCallSiteResolver.Finding> findings,
            Component component,
            ArchitectureModel model) {
        if (findings != null && !findings.isEmpty()) {
            for (MessagingCallSiteResolver.Finding f : findings) {
                addRawClientInterface(
                        component,
                        model,
                        field,
                        kind.broker,
                        f.role() == MessagingCallSiteResolver.Role.PRODUCER ? MESSAGING_PRODUCER : MESSAGING_CONSUMER,
                        f.topic(),
                        "call-site");
            }
        } else {
            String ifaceType =
                    switch (kind.role) {
                        case PRODUCER -> MESSAGING_PRODUCER;
                        case CONSUMER -> MESSAGING_CONSUMER;
                        case BIDIRECTIONAL -> "messaging_client";
                    };
            addRawClientInterface(component, model, field, kind.broker, ifaceType, UNRESOLVED_TOPIC, "field-type");
        }
    }

    /** Adds a MicroProfile REST client interface plus one operation interface per annotated HTTP method. */
    private void extractRestClientInterfaces(
            CtType<?> type, Component component, ArchitectureModel model, String classBasePath) {
        if (component.type != ComponentType.HTTP_CLIENT) return;
        String clientBasePath = normalizePath(classBasePath);
        String serviceName = restClientServiceName(type);
        String rawConfigKey = getAnnotationAttributeValue(type, REST_CLIENT_ANNOTATIONS, "configKey");
        InterfaceEntry clientIface =
                addInterface(type, component, "rest_client", component.name, clientBasePath, model);
        if (clientIface != null) {
            clientIface.externalServiceName = serviceName;
            clientIface.configKey = rawConfigKey.isEmpty() ? null : rawConfigKey;
        }
        for (CtMethod<?> method : type.getMethods()) {
            String httpMethod = getHttpMethod(method);
            if (httpMethod == null) continue;
            String methodPath = getAnnotationStringValue(method, JAX_RS_PATH);
            String fullPath = combinePaths(clientBasePath, methodPath);
            InterfaceEntry opIface = addInterface(
                    method, component, "rest_client_operation", httpMethod + " " + fullPath, fullPath, model);
            if (opIface != null) opIface.externalServiceName = serviceName;
        }
    }

    /** Adds a messaging entrypoint with a channel-qualified identifier and unknown broker pending resolution. */
    private void addMessagingEntrypoint(
            CtMethod<?> method,
            CtType<?> type,
            Component component,
            EntrypointType entryType,
            String channel,
            String suffix,
            ArchitectureModel model) {
        Entrypoint ep = new Entrypoint();
        ep.id = new dev.dominikbreu.archlens.model.ids.EntrypointId(
                dev.dominikbreu.archlens.model.ids.ComponentId.of(type.getQualifiedName()),
                method.getSimpleName(),
                "msg-" + suffix + ":" + channel);
        ep.type = entryType;
        ep.name = method.getSimpleName();
        ep.channelName = channel;
        ep.broker = MessagingBroker.UNKNOWN;
        ep.componentId = component.id;
        ep.source = new SourceInfo(getFile(method), getLine(method), ANNOTATION, 1.0);
        model.entrypoints.add(ep);
    }

    /** Adds a channel interface and marks its broker unresolved for later configuration merging. */
    private void addMessagingInterface(
            CtElement element, Component component, String type, String channel, ArchitectureModel model) {
        InterfaceEntry entry = addInterface(element, component, type, channel, channel, model);
        if (entry != null) {
            entry.broker = MessagingBroker.UNKNOWN;
        }
    }

    /** Adds a deduplicated raw-client interface with call-site or field-type source confidence. */
    private void addRawClientInterface(
            Component component,
            ArchitectureModel model,
            CtField<?> field,
            MessagingBroker broker,
            String ifaceType,
            String topic,
            String evidence) {
        String id = "iface:" + component.id.qualifiedName() + ":" + ifaceType + ":raw:" + field.getSimpleName() + ":"
                + topic;
        if (model.interfaces.stream().anyMatch(i -> i.id.equals(id))) return;
        InterfaceEntry entry = new InterfaceEntry();
        entry.id = id;
        entry.type = ifaceType;
        entry.name = field.getSimpleName();
        entry.path = topic;
        entry.componentId = component.id;
        entry.module = component.module;
        entry.technology = component.technology;
        entry.broker = broker;
        entry.source =
                new SourceInfo(getFile(field), getLine(field), evidence, "call-site".equals(evidence) ? 0.95 : 0.85);
        model.interfaces.add(entry);
    }

    /** Classifies Kafka producer/consumer fields and bidirectional MQTT client fields. */
    private RawClientKind classifyRawClientField(CtField<?> field) {
        if (field.getType() == null) return null;
        String fqn = field.getType().getQualifiedName();
        String simple = field.getType().getSimpleName();
        if (fqn != null) {
            if (KAFKA_PRODUCER_TYPES.contains(fqn))
                return new RawClientKind(MessagingBroker.KAFKA, RawClientRole.PRODUCER);
            if (KAFKA_CONSUMER_TYPES.contains(fqn))
                return new RawClientKind(MessagingBroker.KAFKA, RawClientRole.CONSUMER);
        }
        if (simple != null && MQTT_CLIENT_NAME.matcher(simple).matches()) {
            return new RawClientKind(MessagingBroker.MQTT, RawClientRole.BIDIRECTIONAL);
        }
        return null;
    }

    /** Directional capability implied by a raw messaging-client field type. */
    private enum RawClientRole {
        PRODUCER,
        CONSUMER,
        BIDIRECTIONAL
    }

    /**
     * Broker and directional role inferred from a raw client type.
     *
     * @param broker messaging technology used by the client
     * @param role operations supported by the client type
     */
    private record RawClientKind(MessagingBroker broker, RawClientRole role) {}

    /** Selects a REST client's config key, base URI, or simple type name as its external service name. */
    private String restClientServiceName(CtType<?> type) {
        String configKey = getAnnotationAttributeValue(type, REST_CLIENT_ANNOTATIONS, "configKey");
        if (!configKey.isEmpty()) return configKey;
        String baseUri = getAnnotationAttributeValue(type, REST_CLIENT_ANNOTATIONS, "baseUri");
        if (!baseUri.isEmpty()) return baseUri;
        return type.getSimpleName();
    }

    /** Creates a component interface unless its stable component/type/name identifier already exists. */
    private InterfaceEntry addInterface(
            CtElement element, Component component, String type, String name, String path, ArchitectureModel model) {
        String id = "iface:" + component.id.qualifiedName() + ":" + type + ":" + name;
        if (model.interfaces.stream().anyMatch(i -> i.id.equals(id))) return null;
        InterfaceEntry entry = new InterfaceEntry();
        entry.id = id;
        entry.type = type;
        entry.name = name;
        entry.path = path;
        entry.componentId = component.id;
        entry.module = component.module;
        entry.technology = component.technology;
        entry.source = new SourceInfo(getFile(element), getLine(element), ANNOTATION, 0.95);
        model.interfaces.add(entry);
        return entry;
    }

    /** Detects SSE endpoints from produced media types, return types, or sink parameters. */
    private boolean isSseEndpoint(CtMethod<?> method, CtType<?> type) {
        String produces = getAnnotationStringValue(method, JAX_RS_PRODUCES);
        if (produces.isEmpty()) produces = getAnnotationStringValue(type, JAX_RS_PRODUCES);
        if (produces.contains("text/event-stream") || produces.contains("SERVER_SENT_EVENTS")) {
            return true;
        }
        if (method.getType() != null
                && SSE_EVENT_SINK_TYPES.contains(method.getType().getSimpleName())) {
            return true;
        }
        for (CtParameter<?> param : method.getParameters()) {
            if (param.getType() != null
                    && SSE_EVENT_SINK_TYPES.contains(param.getType().getSimpleName())) {
                return true;
            }
        }
        return false;
    }

    /** Detects gRPC services implemented through {@code BindableService} or generated {@code ImplBase} classes. */
    private boolean implementsGrpcBindable(CtType<?> type) {
        for (var ref : type.getSuperInterfaces()) {
            String qn = ref.getQualifiedName();
            String sn = ref.getSimpleName();
            if (GRPC_BINDABLE_SERVICE_TYPES.contains(qn) || "BindableService".equals(sn)) return true;
        }
        var superRef = type.getSuperclass();
        if (superRef != null) {
            String qn = superRef.getQualifiedName();
            // Generated gRPC stubs typically extend "<Svc>Grpc.<Svc>ImplBase"
            if (qn != null && qn.contains(".grpc.") && qn.endsWith("ImplBase")) return true;
        }
        return false;
    }

    /** Adds each public gRPC service operation except infrastructure {@code bindService}, without duplicates. */
    private void emitGrpcEntrypoints(CtType<?> type, Component component, ArchitectureModel model) {
        for (CtMethod<?> method : type.getMethods()) {
            if (!method.getModifiers().contains(spoon.reflect.declaration.ModifierKind.PUBLIC)) continue;
            if ("bindService".equals(method.getSimpleName())) continue;
            dev.dominikbreu.archlens.model.ids.EntrypointId epId = new dev.dominikbreu.archlens.model.ids.EntrypointId(
                    dev.dominikbreu.archlens.model.ids.ComponentId.of(type.getQualifiedName()),
                    method.getSimpleName(),
                    "grpc");
            if (model.entrypoints.stream().anyMatch(e -> epId.equals(e.id))) continue;
            Entrypoint ep = new Entrypoint();
            ep.id = epId;
            ep.type = EntrypointType.GRPC_METHOD;
            ep.name = method.getSimpleName();
            ep.path = type.getSimpleName() + "/" + method.getSimpleName();
            ep.componentId = component.id;
            ep.source = new SourceInfo(getFile(method), getLine(method), ANNOTATION, 0.95);
            model.entrypoints.add(ep);
        }
    }

    /** Returns the simple name of the first recognized JAX-RS HTTP-method annotation. */
    private String getHttpMethod(CtMethod<?> method) {
        for (var ann : method.getAnnotations()) {
            if (annMatches(ann, HTTP_METHOD_ANNOTATIONS)) {
                return ann.getAnnotationType().getSimpleName();
            }
        }
        return null;
    }

    /** Matches an annotation by qualified or simple name to tolerate incomplete Spoon classpaths. */
    private boolean hasAnnotation(CtElement element, Set<String> names) {
        Set<String> simpleNames = simpleNames(names);
        return element.getAnnotations().stream()
                .anyMatch(a -> names.contains(a.getAnnotationType().getQualifiedName())
                        || simpleNames.contains(a.getAnnotationType().getSimpleName()));
    }

    /** Tests one annotation against a set of qualified names and their simple-name fallbacks. */
    private boolean annMatches(spoon.reflect.declaration.CtAnnotation<?> ann, Set<String> names) {
        return names.contains(ann.getAnnotationType().getQualifiedName())
                || simpleNames(names).contains(ann.getAnnotationType().getSimpleName());
    }

    /** Removes package prefixes from annotation type names for no-classpath matching. */
    private Set<String> simpleNames(Set<String> qualifiedNames) {
        return qualifiedNames.stream()
                .map(n -> n.substring(n.lastIndexOf('.') + 1))
                .collect(java.util.stream.Collectors.toSet());
    }

    /** Reads the {@code value} member from the first matching annotation. */
    private String getAnnotationStringValue(CtElement element, Set<String> names) {
        return getAnnotationAttributeValue(element, names, "value");
    }

    /** Reads a named member from the first matching annotation, returning an empty string when absent. */
    private String getAnnotationAttributeValue(CtElement element, Set<String> names, String attribute) {
        for (var ann : element.getAnnotations()) {
            if (!annMatches(ann, names)) continue;
            return annotationAttributeString(ann, attribute);
        }
        return "";
    }

    /** Converts a literal or source-form annotation value to text without surrounding quotes. */
    private String annotationAttributeString(spoon.reflect.declaration.CtAnnotation<?> ann, String attribute) {
        try {
            CtExpression<?> val = ann.getValue(attribute);
            if (val == null) return "";
            if (val instanceof CtLiteral<?> lit) {
                Object v = lit.getValue();
                return v != null ? v.toString() : "";
            }
            String str = val.toString();
            if (str.startsWith("\"") && str.endsWith("\"")) {
                return str.substring(1, str.length() - 1);
            }
            return str;
        } catch (Exception _) {
            return "";
        }
    }

    /** Converts an empty path to root and enforces one leading slash without duplicate separators. */
    private String normalizePath(String path) {
        if (path == null || path.isEmpty()) return "/";
        if (!path.startsWith("/")) path = "/" + path;
        while (path.contains("//")) path = path.replace("//", "/");
        return path;
    }

    /** Joins class- and method-level paths while preserving exactly one separator. */
    private String combinePaths(String base, String child) {
        if (base == null) base = "";
        if (child == null) child = "";
        if (base.endsWith("/") && child.startsWith("/")) return normalizePath(base + child.substring(1));
        if (!base.endsWith("/") && !child.startsWith("/") && !child.isEmpty()) return normalizePath(base + "/" + child);
        return normalizePath(base + child);
    }

    /** Returns the absolute source file path, or {@code unknown} for invalid Spoon positions. */
    private String getFile(CtElement el) {
        var pos = el.getPosition();
        if (pos.isValidPosition() && pos.getFile() != null) {
            return pos.getFile().getAbsolutePath();
        } else {
            return "unknown";
        }
    }

    /** Returns the one-based source line, or zero for an invalid Spoon position. */
    private int getLine(CtElement el) {
        var pos = el.getPosition();
        if (pos.isValidPosition()) {
            return pos.getLine();
        } else {
            return 0;
        }
    }
}
