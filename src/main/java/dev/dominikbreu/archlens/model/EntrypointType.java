package dev.dominikbreu.archlens.model;

/**
 * Runtime trigger type for an extracted entrypoint.
 */
public enum EntrypointType {
    /** HTTP REST endpoint. */
    REST_ENDPOINT,
    /** JMS queue or topic consumer. */
    JMS_CONSUMER,
    /** Reactive Messaging consumer ({@code @Incoming}). */
    MESSAGING_CONSUMER,
    /** Reactive Messaging producer ({@code @Outgoing} or Emitter via {@code @Channel}). */
    MESSAGING_PRODUCER,
    /** CDI event observer method. */
    CDI_EVENT_OBSERVER,
    /** Scheduled job or timer. */
    SCHEDULER,
    /** EJB business method exposed as an invocation entrypoint. */
    EJB_BUSINESS_METHOD,
    /** RMI endpoint. */
    RMI_ENDPOINT,
    /** Plain Java main(String[]) application entry point. */
    MAIN_METHOD,
    /** Content of a window or screen that a UI framework shows. */
    UI_ROOT,
    /** Code that runs when the user does something, such as clicking a button. */
    UI_EVENT,
    /** Code that runs for each value of a stream the application keeps, such as a Kotlin {@code StateFlow}. */
    STREAM_COLLECTOR,
    /** Vert.x EventBus consumer registered via {@code eventBus.consumer(addr, handler)}. */
    EVENT_BUS_CONSUMER,
    /** WebSocket server endpoint ({@code @ServerEndpoint} + {@code @OnMessage}). */
    WEBSOCKET_ENDPOINT,
    /** Server-Sent Events endpoint (REST method producing {@code text/event-stream}). */
    SSE_ENDPOINT,
    /** gRPC service method ({@code @GrpcService} or {@code BindableService}). */
    GRPC_METHOD,
    /** JPA/Hibernate entity lifecycle listener (e.g. {@code PostUpdateEventListener}). */
    ENTITY_EVENT_LISTENER,
    /** Entrypoint whose trigger type could not be classified. */
    UNKNOWN
}
