package dev.dominikbreu.archlens.extractor;

import static org.assertj.core.api.Assertions.assertThat;

import dev.dominikbreu.archlens.model.ArchitectureModel;
import dev.dominikbreu.archlens.model.ComponentType;
import dev.dominikbreu.archlens.model.EntrypointType;
import dev.dominikbreu.archlens.model.MessagingBroker;
import dev.dominikbreu.archlens.model.ids.AppId;
import java.io.File;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import spoon.reflect.CtModel;

class SpringExtractorTest extends ExtractorTestBase {

    private static final String APP_ID = "app:gradle-springboot-sample";
    private static ArchitectureModel model;

    @BeforeAll
    static void scanOnce() {
        CtModel ctModel = scan("gradle-springboot-sample");
        model = emptyModel(APP_ID);
        File root = new File(projectPath("gradle-springboot-sample"));
        new SpringExtractor(new SpringConfigResolver().resolve(root))
                .extract(ctModel.getAllTypes(), model, AppId.of(APP_ID));
    }

    @Test
    void hibernateEntityEventListenersBecomeEntrypoints() {
        // Hibernate entity lifecycle listeners carry no Spring entrypoint annotation but are
        // real Kafka producer roots (the ORM invokes them on entity writes).
        CtModel ctModel = scan("kafka-topic-resolver-sample");
        ArchitectureModel kafkaModel = emptyModel("app:kafka-topic-resolver-sample");
        File root = new File(projectPath("kafka-topic-resolver-sample"));
        new SpringExtractor(new SpringConfigResolver().resolve(root))
                .extract(ctModel.getAllTypes(), kafkaModel, AppId.of("app:kafka-topic-resolver-sample"));

        assertThat(kafkaModel.entrypoints).anySatisfy(ep -> {
            assertThat(ep.type).isEqualTo(EntrypointType.ENTITY_EVENT_LISTENER);
            assertThat(ep.name).isEqualTo("onPostUpdate");
            assertThat(ep.componentId.qualifiedName()).endsWith("EntityEventListener");
        });
    }

    @Test
    void detectsSpringComponents() {
        assertComponent("GradleSpringApplication", ComponentType.SERVICE, "spring-boot");
        assertComponent("OrderController", ComponentType.REST_RESOURCE, "spring");
        assertComponent("OrderService", ComponentType.SERVICE, "spring");
        assertComponent("OrderRepository", ComponentType.REPOSITORY, "spring");
        assertComponent("OrderEntity", ComponentType.ENTITY, "jpa");
    }

    /** Spring creates these without an annotation, also if the type is reached through interfaces of the project. */
    @Test
    void springDataInterfacesAreRepositories() {
        ArchitectureModel found = extract("""
                package shop;
                import org.springframework.data.jpa.repository.JpaRepository;
                import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
                import org.springframework.data.repository.NoRepositoryBean;
                import org.springframework.data.repository.PagingAndSortingRepository;
                import org.springframework.stereotype.Repository;
                class Order {}
                interface Orders extends JpaRepository<Order, Long> {}
                @NoRepositoryBean interface Base<T> extends PagingAndSortingRepository<T, Long> {}
                interface Middle<T> extends Base<T> {}
                interface Invoices extends Middle<Order>, JpaSpecificationExecutor<Order> {}
                @Repository interface Annotated extends Base<Order> {}
                interface Written extends org.springframework.data.repository.Repository<Order, Long> {}
                """);

        assertThat(found.components)
                .allMatch(component -> component.type == ComponentType.REPOSITORY
                        && component.stereotypes.equals(java.util.List.of("repository")))
                .extracting(component -> component.name)
                .containsExactlyInAnyOrder("Orders", "Middle", "Invoices", "Annotated", "Written");
    }

    @Test
    void springDataInterfacesImportedByPackageAreRepositories() {
        ArchitectureModel found = extract("""
                package shop;
                import org.springframework.data.repository.*;
                interface Orders extends CrudRepository<String, Long> {}
                @NoRepositoryBean interface Base<T> extends CrudRepository<T, Long> {}
                """);

        assertThat(found.components).extracting(component -> component.name).containsExactly("Orders");
    }

    @Test
    void otherTypesNamedLikeSpringDataAreNoRepositories() {
        ArchitectureModel found = extract("""
                package shop;
                import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
                interface CrudRepository<T> {}
                interface Own extends CrudRepository<String> {}
                interface Other extends io.example.data.CrudRepository<String> {}
                interface Query extends JpaSpecificationExecutor<String> {}
                interface Loop extends Loop2 {}
                interface Loop2 extends Loop {}
                class Fake implements org.springframework.data.repository.CrudRepository<String, Long> {}
                """);

        assertThat(found.components).isEmpty();
    }

    /** What inherits from a repository is one, whatever it is called. */
    @Test
    void typesInheritingFromARepositoryAreRepositories() {
        ArchitectureModel found = extract("""
                package shop;
                import org.springframework.stereotype.*;
                @Repository interface Orders {}
                interface OrderProvider extends Orders {}
                @Component class CachedOrders implements OrderProvider {}
                @Service class OrderService implements OrderProvider {}
                class Unmanaged implements OrderProvider {}
                """);

        assertThat(found.components)
                .extracting(component -> component.name + " " + component.type)
                .containsExactlyInAnyOrder(
                        "Orders REPOSITORY",
                        "OrderProvider REPOSITORY",
                        "CachedOrders REPOSITORY",
                        "OrderService SERVICE");
    }

    /** If the base is unknown, as after a move to another package, several signs together must tell. */
    @Test
    void repositoriesWithAnUnknownBaseAreInferred() {
        ArchitectureModel found = extract("""
                package shop;
                import java.util.List;
                @javax.persistence.Entity class Order {}
                class Invoice {}
                interface NameAndDomain extends org.moved.data.CrudRepository<Invoice, Long> {}
                interface NameAndQuery extends org.moved.data.CrudRepository<String, Long> { List<String> findByCity(String city); }
                interface EntityAndQuery extends org.moved.data.Store<Order> { List<Order> findAllByCity(String city); }
                interface EntityAndQueryText extends org.moved.data.Store<Order> { @Query("select o") List<Order> open(); }
                interface Base<T> extends org.moved.data.CrudRepository<T, Long> { @Query("select e") List<T> all(); }
                interface OrderProvider extends Base<Order> {}
                """);

        assertThat(found.components)
                .filteredOn(component -> component.type == ComponentType.REPOSITORY)
                .allSatisfy(component -> {
                    assertThat(component.source.derivedFrom).isEqualTo("repository-signs");
                    assertThat(component.source.confidence).isEqualTo(0.7);
                })
                .extracting(component -> component.name)
                .containsExactlyInAnyOrder(
                        "NameAndDomain", "NameAndQuery", "EntityAndQuery", "EntityAndQueryText", "OrderProvider");
    }

    @Test
    void singleSignsMakeNoRepository() {
        ArchitectureModel found = extract("""
                package shop;
                import java.util.List;
                @javax.persistence.Entity class Order {}
                interface OnlyQueries { List<Order> findByCity(String city); }
                interface OnlyEntity extends java.util.Comparator<Order> {}
                interface OnlyName extends org.moved.data.CrudRepository<String, Long> {}
                interface NoEntity extends org.moved.Api<String> { List<String> findByCity(String city); }
                interface Implemented extends org.moved.Base<Order> { List<Order> findByCity(String city); }
                class Implementation implements Implemented { public List<Order> findByCity(String city) { return null; } }
                """);

        assertThat(found.components).extracting(component -> component.name).containsExactly("Order");
    }

    private static ArchitectureModel extract(String source) {
        spoon.Launcher launcher = new spoon.Launcher();
        launcher.getEnvironment().setNoClasspath(true);
        launcher.addInputResource(new spoon.support.compiler.VirtualFile(source, "Source.java"));
        ArchitectureModel found = emptyModel(APP_ID);
        new SpringExtractor(new SpringConfigResolver().resolve(new File(projectPath("gradle-springboot-sample"))))
                .extract(launcher.buildModel().getAllTypes(), found, AppId.of(APP_ID));
        return found;
    }

    @Test
    void detectsRestEntrypointsWithContextPath() {
        assertThat(model.entrypoints)
                .anyMatch(e -> e.type == EntrypointType.REST_ENDPOINT
                        && "GET".equals(e.httpMethod)
                        && "/api/orders".equals(e.path));
        assertThat(model.entrypoints)
                .anyMatch(e -> e.type == EntrypointType.REST_ENDPOINT
                        && "GET".equals(e.httpMethod)
                        && "/api/orders/{id}".equals(e.path));
        assertThat(model.entrypoints)
                .anyMatch(e -> e.type == EntrypointType.REST_ENDPOINT
                        && "POST".equals(e.httpMethod)
                        && "/api/orders".equals(e.path));
        assertThat(model.entrypoints)
                .anyMatch(e -> e.type == EntrypointType.REST_ENDPOINT
                        && "DELETE".equals(e.httpMethod)
                        && "/api/orders/{id}".equals(e.path));
    }

    @Test
    void sameNameRestEntrypointsWithDifferentPathsHaveDistinctIds() {
        assertThat(model.entrypoints)
                .filteredOn(e -> e.type == EntrypointType.REST_ENDPOINT
                        && "GET".equals(e.httpMethod)
                        && e.componentId.qualifiedName().endsWith(".OrderController")
                        && ("get".equals(e.name)))
                .extracting(e -> e.id)
                .doesNotHaveDuplicates();
    }

    @Test
    void restEndpointsAreStoredAsInterfaces() {
        assertThat(model.interfaces)
                .anyMatch(i -> "rest_endpoint".equals(i.type) && "GET /api/orders/{id}".equals(i.name));
    }

    @Test
    void detectsSchedulerEntrypoint() {
        assertThat(model.components)
                .anyMatch(c -> "OrderScheduler".equals(c.name) && c.type == ComponentType.SCHEDULER);
        assertThat(model.entrypoints)
                .anyMatch(e -> e.type == EntrypointType.SCHEDULER
                        && "cleanUp".equals(e.name)
                        && e.componentId.qualifiedName().contains("OrderScheduler"));
    }

    @Test
    void kafkaListenerWithConstantTopicResolvesChannelName() {
        // @KafkaListener(topics = {OrderTopics.RETRY_TOPIC}) where RETRY_TOPIC = "orders.retry"
        // resolveAnnotationValue must follow the CtFieldReference to the literal value.
        assertThat(model.entrypoints)
                .anyMatch(e -> e.type == EntrypointType.MESSAGING_CONSUMER
                        && "orders.retry".equals(e.channelName)
                        && e.broker == MessagingBroker.KAFKA);
    }

    @Test
    void detectsMessagingListeners() {
        assertThat(model.entrypoints)
                .anyMatch(e -> e.type == EntrypointType.MESSAGING_CONSUMER
                        && "orders.created".equals(e.channelName)
                        && e.broker == MessagingBroker.KAFKA);
        assertThat(model.interfaces)
                .anyMatch(i -> "messaging_consumer".equals(i.type)
                        && i.broker == MessagingBroker.KAFKA
                        && "orders.created".equals(i.path)
                        && "orders.created".equals(i.topic));
        assertThat(model.entrypoints)
                .anyMatch(e -> e.type == EntrypointType.MESSAGING_CONSUMER
                        && "orders.queue".equals(e.channelName)
                        && e.broker == MessagingBroker.RABBITMQ);
        assertThat(model.entrypoints)
                .anyMatch(e -> e.type == EntrypointType.JMS_CONSUMER
                        && "orders.jms".equals(e.channelName)
                        && e.broker == MessagingBroker.JMS);
    }

    @Test
    void detectsMainAndApplicationRunnerEntrypoints() {
        assertThat(model.entrypoints)
                .anyMatch(e -> e.type == EntrypointType.MAIN_METHOD
                        && "main".equals(e.name)
                        && e.componentId.qualifiedName().contains("GradleSpringApplication"));
        assertThat(model.entrypoints)
                .anyMatch(e -> e.type == EntrypointType.MAIN_METHOD
                        && "run".equals(e.name)
                        && e.componentId.qualifiedName().contains("GradleSpringApplication"));
    }

    @Test
    void detectsFeignClientInterfaces() {
        assertThat(model.components)
                .anyMatch(c -> "BillingClient".equals(c.name) && c.type == ComponentType.HTTP_CLIENT);
        assertThat(model.interfaces)
                .anyMatch(i -> "rest_client".equals(i.type)
                        && "https://billing.example.test".equals(i.path)
                        && "billing".equals(i.externalServiceName));
        assertThat(model.interfaces)
                .anyMatch(i -> "rest_client_operation".equals(i.type)
                        && "GET /billing/{id}".equals(i.name)
                        && "/billing/{id}".equals(i.path));
    }

    @Test
    void detectsRestTemplateAndWebClientOutboundInterfaces() {
        assertThat(model.interfaces)
                .anyMatch(i ->
                        "rest_client_operation".equals(i.type) && "https://billing.example.test/health".equals(i.path));
        assertThat(model.interfaces)
                .anyMatch(i -> "rest_client_operation".equals(i.type)
                        && "https://inventory.example.test/items".equals(i.path));
    }

    @Test
    void detectsTemplateMessagingProducerInterfaces() {
        assertThat(model.interfaces)
                .anyMatch(i -> "messaging_producer".equals(i.type)
                        && i.broker == MessagingBroker.KAFKA
                        && "orders.created".equals(i.path)
                        && "orders.created".equals(i.topic));
        assertThat(model.interfaces)
                .anyMatch(i -> "messaging_producer".equals(i.type)
                        && i.broker == MessagingBroker.RABBITMQ
                        && "orders.exchange".equals(i.path)
                        && "orders.exchange".equals(i.topic));
        assertThat(model.interfaces)
                .anyMatch(i -> "messaging_producer".equals(i.type)
                        && i.broker == MessagingBroker.JMS
                        && "orders.jms".equals(i.path)
                        && "orders.jms".equals(i.topic));
    }

    @Test
    void pathVariableAtStartOfArrayAnnotation_isNotGarbled() {
        // @GetMapping(value = {"{id}/items/{itemId}"}) — array syntax, method path starts with {
        // must produce /api/orders/{id}/items/{itemId}, NOT /api/orders/id}/items/{itemId}
        // (test project has server.servlet.context-path=/api)
        assertThat(model.entrypoints)
                .anyMatch(e -> e.type == EntrypointType.REST_ENDPOINT
                        && "GET".equals(e.httpMethod)
                        && "/api/orders/{id}/items/{itemId}".equals(e.path));
        // @DeleteMapping(value = {"/{id}/items/{itemId}"}) — array syntax with leading / must also work
        assertThat(model.entrypoints)
                .anyMatch(e -> e.type == EntrypointType.REST_ENDPOINT
                        && "DELETE".equals(e.httpMethod)
                        && "/api/orders/{id}/items/{itemId}".equals(e.path));
    }

    @Test
    void namedPathAttributeAlongsideAnotherAttributeIsResolved() {
        // @PostMapping(path = "/{id}/confirm", consumes = "application/json") — "path" is a named
        // attribute, not the bare positional "value", and another attribute follows it.
        assertThat(model.entrypoints)
                .anyMatch(e -> e.type == EntrypointType.REST_ENDPOINT
                        && "POST".equals(e.httpMethod)
                        && "/api/orders/{id}/confirm".equals(e.path));
    }

    private static void assertComponent(String name, ComponentType type, String technology) {
        assertThat(model.components)
                .filteredOn(c -> name.equals(c.name))
                .singleElement()
                .satisfies(c -> {
                    assertThat(c.type).isEqualTo(type);
                    assertThat(c.technology).isEqualTo(technology);
                });
    }
}
