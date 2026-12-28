package dev.dominikbreu.archlens.extractor;

import static org.assertj.core.api.Assertions.assertThat;

import dev.dominikbreu.archlens.model.ArchitectureModel;
import dev.dominikbreu.archlens.model.CallEdge;
import dev.dominikbreu.archlens.model.DataFlowPath;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Code that a component inherits runs as its own: with its fields, its type arguments and its overrides. */
class InheritedCodeTest {
    private static final String REPOSITORIES = """
            @Repository public interface OrderRepository extends CrudRepository<Order, Long>, Searchable<Order> {}
            @Repository public interface CustomerRepository extends CrudRepository<Customer, Long>, Searchable<Customer> {}
            public class Order {}
            public class Customer {}
            """;

    private static final String SPRING = """
            <dependency><groupId>org.springframework</groupId><artifactId>spring-context</artifactId></dependency>
            """;

    @TempDir
    Path temp;

    private Path shop;

    @BeforeEach
    void module() throws Exception {
        shop = pom("shop", SPRING);
    }

    @Test
    void inPlainCodeTheBaseClassIsAComponentToo() throws Exception {
        shop = pom("plain", "");
        java("""
                public class Client { public void send(String text) {} }
                public class Other { public void send(String text) {} }
                public class Base<C> {
                    protected final C client;
                    protected final Client fixed = new Client();
                    public Base(C client) { this.client = client; }
                    public void run(String text) { client.send(text); fixed.send(text); }
                }
                public class First extends Base<Other> {
                    public First(Other other) { super(other); }
                    public void start(String text) { super.run(text); }
                }
                """);
        ArchitectureModel model = extract();

        assertThat(reached(model, "First", "start"))
                .containsExactlyInAnyOrder("First.run", "Other.send", "Client.send");
        assertThat(reached(model, "Base", "run")).containsExactly("Client.send");
        assertThat(model.callEdges).extracting(edge -> edge.id).doesNotHaveDuplicates();
    }

    @Test
    void aSuperCallRunsTheCodeOfTheBaseClass() throws Exception {
        java(REPOSITORIES + """
                public abstract class BaseService {
                    @Autowired protected OrderRepository orders;
                    public Object find(String filter) { return orders.search(filter); }
                }
                @Service public class OrderService extends BaseService {
                    public Object find(String filter) { return super.find(filter); }
                }
                @RestController public class OrderController {
                    private final OrderService service;
                    OrderController(OrderService service) { this.service = service; }
                    @GetMapping("/orders") public Object list(String wanted) { return service.find(wanted); }
                }
                """);
        ArchitectureModel model = extract();

        assertThat(reached(model, "OrderService", "find")).contains("OrderRepository.search");
        assertThat(model.dataFlowPaths)
                .filteredOn(path -> "wanted".equals(path.trackedParam))
                .flatExtracting((DataFlowPath path) -> path.sinks)
                .extracting(sink -> sink.componentId.qualifiedName() + "." + sink.method)
                .containsExactly("com.example.OrderRepository.search");
        assertThat(model.runtimeFlows)
                .flatExtracting(flow -> flow.edges)
                .extracting(edge -> edge.toId.qualifiedName())
                .contains("com.example.OrderRepository");
    }

    @Test
    void aMethodThatIsOnlyInheritedCanBeCalledFromOutside() throws Exception {
        java(REPOSITORIES + """
                public interface Loader { Object load(Long id); }
                public abstract class BaseService {
                    @Autowired protected OrderRepository orders;
                    public Object load(Long id) { return orders.findById(id); }
                    protected Object unused(Long id) { return orders.existsById(id); }
                }
                @Service public class OrderService extends BaseService implements Loader {}
                @RestController public class ByClass {
                    private final OrderService service;
                    ByClass(OrderService service) { this.service = service; }
                    @GetMapping("/a") public Object get(Long id) { return service.load(id); }
                }
                @RestController public class ByInterface {
                    private final Loader loader;
                    ByInterface(Loader loader) { this.loader = loader; }
                    @GetMapping("/b") public Object get(Long id) { return loader.load(id); }
                }
                """);
        ArchitectureModel model = extract();

        assertThat(reached(model, "ByClass", "get")).contains("OrderRepository.findById");
        assertThat(reached(model, "ByInterface", "get")).contains("OrderRepository.findById");
        // Nobody can call this one, so it is no part of the service.
        assertThat(model.callEdges).extracting(edge -> edge.toMethod).doesNotContain("existsById");
    }

    @Test
    void inheritedCodeCallsTheOverridesOfItsOwnSubclass() throws Exception {
        java(REPOSITORIES + """
                public abstract class Job {
                    public void run(String name) { step(name); }
                    protected abstract void step(String name);
                }
                @Service public class OrderJob extends Job {
                    @Autowired private OrderRepository orders;
                    protected void step(String given) { orders.deleteByName(given); }
                }
                @Service public class CustomerJob extends Job {
                    @Autowired private CustomerRepository customers;
                    protected void step(String given) { customers.deleteByName(given); }
                }
                @RestController public class JobController {
                    @Autowired private OrderJob job;
                    @PostMapping("/run") public void start(String name) { job.run(name); }
                }
                @RestController public class Caller {
                    @Autowired private CustomerJob s0;
                    public void call(String text) {
                        s0.run(text);
                    }
                }
                """);
        ArchitectureModel model = extract();

        assertThat(reached(model, "OrderJob", "run"))
                .contains("OrderRepository.deleteByName")
                .doesNotContain("CustomerRepository.deleteByName");
        assertThat(reached(model, "CustomerJob", "run"))
                .contains("CustomerRepository.deleteByName")
                .doesNotContain("OrderRepository.deleteByName");
        assertThat(model.dataFlowPaths)
                .flatExtracting((DataFlowPath path) -> path.sinks)
                .extracting(sink -> sink.componentId.qualifiedName())
                .containsExactly("com.example.OrderRepository");
    }

    @Test
    void aFieldOfTheBaseClassHoldsWhatTheSubclassPassesToItsConstructor() throws Exception {
        java(REPOSITORIES + """
                public abstract class Root<E> {
                    private final CrudRepository<E, Long> store;
                    protected Root(CrudRepository<E, Long> store) { this.store = store; }
                    public Object all() { return store.findAll(); }
                }
                public abstract class Filterable<E> extends Root<E> {
                    protected final Searchable<E> searchable;
                    protected Filterable(CrudRepository<E, Long> store, Searchable<E> searchable) {
                        super(store);
                        this.searchable = searchable;
                    }
                    public Object filter(String text) { return searchable.search(text); }
                }
                @Service public class OrderService extends Filterable<Order> {
                    OrderService(OrderRepository orders, CustomerRepository others) { super(orders, orders); }
                    public Object own(String text) { return searchable.search(text); }
                }
                @Service public class CustomerService extends Filterable<Customer> {
                    CustomerService(CustomerRepository customers, @Qualifier("x") Searchable<Customer> search) {
                        super(customers, search);
                    }
                }
                @Service public class NoSearchService extends Filterable<Unknown> {
                    NoSearchService(OrderRepository orders) { super(null, null); }
                }
                @RestController public class Caller {
                    @Autowired private OrderService s0;
                    @Autowired private CustomerService s1;
                    @Autowired private NoSearchService s2;
                    public void call(String text) {
                        s0.all(); s0.filter(text); s1.all(); s1.filter(text); s2.filter(text);
                    }
                }
                """);
        ArchitectureModel model = extract();

        assertThat(reached(model, "OrderService", "all")).containsExactly("OrderRepository.findAll");
        assertThat(reached(model, "OrderService", "filter")).containsExactly("OrderRepository.search");
        assertThat(reached(model, "OrderService", "own")).containsExactly("OrderRepository.search");
        assertThat(reached(model, "CustomerService", "all")).containsExactly("CustomerRepository.findAll");
        assertThat(reached(model, "CustomerService", "filter")).containsExactly("CustomerRepository.search");
        assertThat(reached(model, "NoSearchService", "filter")).isEmpty();
    }

    @Test
    void aFieldOfTheBaseClassHasTheTypeTheSubclassGivesIt() throws Exception {
        java(REPOSITORIES + """
                public abstract class ByVariable<Repo> {
                    @Autowired protected Repo repository;
                    public Object all() { return repository.findAll(); }
                }
                public abstract class ByElement<Entity> {
                    @Autowired protected CrudRepository<Entity, Long> repository;
                    public Object all() { return repository.findAll(); }
                }
                @Service public class OrderService extends ByVariable<OrderRepository> {}
                @Service public class CustomerService extends ByElement<Customer> {}
                @Entity public class Entity {}
                @Service public class RawService extends ByElement {}
                @RestController public class Caller {
                    @Autowired private OrderService s0;
                    @Autowired private CustomerService s1;
                    @Autowired private RawService s2;
                    public void call(String text) {
                        s0.all(); s1.all(); s2.all();
                    }
                }
                """);
        ArchitectureModel model = extract();

        assertThat(reached(model, "OrderService", "all")).containsExactly("OrderRepository.findAll");
        assertThat(reached(model, "CustomerService", "all")).containsExactly("CustomerRepository.findAll");
        // The name of a type parameter is not the name of a type.
        assertThat(reached(model, "RawService", "all")).isEmpty();
    }

    @Test
    void severalPossibleValuesOfAFieldAreNoAnswer() throws Exception {
        java(REPOSITORIES + """
                @Repository public interface OldOrderRepository extends CrudRepository<Order, Long> {}
                public abstract class Base {
                    private final CrudRepository<Order, Long> store;
                    protected Base(CrudRepository<Order, Long> store) { this.store = store; }
                    public Object all() { return store.findAll(); }
                }
                @Service public class OrderService extends Base {
                    OrderService(CrudRepository<Order, Long> any) { super(any); }
                }
                @Service public class TwoWays extends Base {
                    TwoWays(OrderRepository orders) { super(orders); }
                    TwoWays(OldOrderRepository orders) { super(orders); }
                }
                @RestController public class Caller {
                    @Autowired private OrderService s0;
                    @Autowired private TwoWays s1;
                    public void call(String text) {
                        s0.all(); s1.all();
                    }
                }
                """);
        ArchitectureModel model = extract();

        assertThat(reached(model, "OrderService", "all")).isEmpty();
        assertThat(reached(model, "TwoWays", "all")).isEmpty();
    }

    @Test
    void overloadsAndPrivateMethodsOfTheBaseClassStayApart() throws Exception {
        java(REPOSITORIES + """
                public abstract class Base {
                    @Autowired protected OrderRepository orders;
                    @Autowired protected CustomerRepository customers;
                    public Object find(String text) { return orders.search(text); }
                    public Object find(String text, int page) { return customers.search(text); }
                    public Object audit(String text) { return note(text); }
                    private Object note(String text) { return orders.note(text); }
                    public Object store(Order order) { return orders.save(order); }
                }
                @Service public class Service1 extends Base {
                    public Object find(String text) { return super.find(text); }
                    public Object paged(String text) { return find(text, 1); }
                    public Object note(String text) { return customers.note(text); }
                    public Object store(Customer customer) { return customers.save(customer); }
                    public Object both(Order order) { return store(order); }
                }
                @RestController public class Controller1 {
                    @Autowired private Service1 service;
                    @PostMapping("/s") public Object put(Order order) { return service.store(order); }
                }
                @RestController public class Caller {
                    @Autowired private Service1 s0;
                    public void call(String text) {
                        s0.audit(text);
                    }
                }
                """);
        ArchitectureModel model = extract();

        assertThat(reached(model, "Service1", "find", "java.lang.String"))
                .containsExactly("Service1.find", "OrderRepository.search");
        assertThat(reached(model, "Service1", "paged"))
                .contains("CustomerRepository.search")
                .doesNotContain("OrderRepository.search");
        assertThat(reached(model, "Service1", "audit"))
                .contains("OrderRepository.note")
                .doesNotContain("CustomerRepository.note");
        assertThat(reached(model, "Service1", "both"))
                .contains("OrderRepository.save")
                .doesNotContain("CustomerRepository.save");
        assertThat(reached(model, "Controller1", "put"))
                .contains("OrderRepository.save")
                .doesNotContain("CustomerRepository.save");
    }

    @Test
    void defaultMethodsAndOtherEffectsOfInheritedCodeCount() throws Exception {
        java(REPOSITORIES + """
                public interface Archiving {
                    default void archive(String text) { write(text); }
                    void write(String text);
                }
                public abstract class Base implements Archiving {
                    protected final Map<String, String> cache = new HashMap<>();
                    public void write(String text) {
                        cache.put(text, text);
                        java.nio.file.Files.writeString(null, text);
                    }
                }
                @Service public class ArchiveService extends Base {}
                @RestController public class Caller {
                    @Autowired private ArchiveService s0;
                    public void call(String text) {
                        s0.archive(text);
                    }
                }
                """);
        ArchitectureModel model = extract();

        assertThat(reached(model, "ArchiveService", "archive")).containsExactly("ArchiveService.write");
        assertThat(model.outboundSinkSites)
                .singleElement()
                .satisfies(
                        site -> assertThat(site.componentId.qualifiedName()).isEqualTo("com.example.ArchiveService"));
        assertThat(model.fieldAccesses)
                .singleElement()
                .satisfies(access -> assertThat(access.fieldBinding.fieldName()).isEqualTo("cache"));
    }

    @Test
    void aCallFromAnotherModuleReachesInheritedCode() throws Exception {
        java(REPOSITORIES + """
                public abstract class BaseService {
                    @Autowired protected OrderRepository orders;
                    public Object load(Long id) { return orders.findById(id); }
                }
                @Service public class OrderService extends BaseService {}
                """);
        Path web = pom("web", SPRING + """
                <dependency><groupId>g</groupId><artifactId>shop</artifactId><version>1</version></dependency>
                """);
        java(web, """
                @RestController public class OrderController {
                    @Autowired private OrderService service;
                    @GetMapping("/a") public Object get(Long id) { return service.load(id); }
                }
                """);
        ArchitectureModel model = new ArchitectureExtractor().extract(List.of(shop.toString(), web.toString()));

        assertThat(reached(model, "OrderController", "get")).contains("OrderRepository.findById");
    }

    @Test
    void codeThatNobodyCallsInAComponentIsNotItsOwn() throws Exception {
        java(REPOSITORIES + """
                public abstract class BaseService {
                    @Autowired protected OrderRepository orders;
                    public Object load(Long id) { return checked(id); }
                    private Object checked(Long id) { return orders.findById(id); }
                }
                @Service public class UsedService extends BaseService {}
                @Service public class UnusedService extends BaseService {}
                @RestController public class OrderController {
                    @Autowired private UsedService service;
                    @GetMapping("/a") public Object get(Long id) { return service.load(id); }
                }
                """);
        ArchitectureModel model = extract();

        assertThat(reached(model, "UsedService", "load")).contains("OrderRepository.findById");
        assertThat(model.callEdges)
                .extracting(edge -> edge.fromComponentId.qualifiedName())
                .doesNotContain("com.example.UnusedService");
    }

    @Test
    void inheritedCodeDoesNotSpreadToEverythingThatMayBePassedToIt() throws Exception {
        java("""
                public interface Dated { String date(); }
                @Entity public class Invoice implements Dated { public String date() { return ""; } }
                @Entity public class Contract implements Dated { public String date() { return ""; } }
                public interface Notifier { void tell(String text); }
                @Service public class MailNotifier implements Notifier { public void tell(String text) {} }
                @Service public class SmsNotifier implements Notifier { public void tell(String text) {} }
                public abstract class Base {
                    @Autowired private Notifier notifier;
                    public void check(Dated dated) { dated.date(); notifier.tell("late"); }
                }
                @Service public class InvoiceService extends Base {
                    public void run(Invoice invoice) { check(invoice); }
                }
                """);
        ArchitectureModel model = extract();

        assertThat(reached(model, "InvoiceService", "run"))
                .containsExactlyInAnyOrder("InvoiceService.check", "MailNotifier.tell", "SmsNotifier.tell");
    }

    @Test
    void circularInheritanceEnds() throws Exception {
        java("""
                @Service public class A extends B { public void a() { super.b(); } }
                @Service public class B extends A { public void b() { super.a(); } }
                """);

        assertThat(extract().components).hasSize(2);
    }

    /** Lists what runs below a method, following the identities of overloads. */
    private static Set<String> reached(ArchitectureModel model, String type, String method, String... parameters) {
        Set<String> found = new LinkedHashSet<>();
        Deque<CallEdge> open = new ArrayDeque<>();
        model.callEdges.stream()
                .filter(edge -> edge.fromComponentId.qualifiedName().equals("com.example." + type)
                        && edge.fromMethod.equals(method)
                        && (parameters.length == 0
                                || edge.fromCallable.value().endsWith("(" + String.join(",", parameters) + ")")))
                .forEach(open::add);
        Set<String> seen = new LinkedHashSet<>();
        while (!open.isEmpty()) {
            CallEdge edge = open.poll();
            if (!seen.add(edge.id)) continue;
            String component = edge.toComponentId.qualifiedName();
            found.add(component.substring(component.lastIndexOf('.') + 1) + "." + edge.toMethod);
            model.callEdges.stream()
                    .filter(next -> next.fromComponentId.equals(edge.toComponentId)
                            && next.fromMethod.equals(edge.toMethod)
                            && (edge.toCallable == null || edge.toCallable.equals(next.fromCallable)))
                    .forEach(open::add);
        }
        return found;
    }

    private ArchitectureModel extract() throws Exception {
        return new ArchitectureExtractor().extract(List.of(shop.toString()));
    }

    private Path pom(String name, String dependencies) throws Exception {
        Path root = Files.createDirectories(temp.resolve(name));
        Files.writeString(root.resolve("pom.xml"), """
                <project><groupId>g</groupId><artifactId>%s</artifactId><version>1</version>
                <dependencies>%s</dependencies></project>
                """.formatted(name, dependencies));
        return root;
    }

    private void java(String types) throws Exception {
        java(shop, types);
    }

    /** Writes each top-level type to a file of its own. The Spring types are not on the classpath, as usual. */
    private static void java(Path root, String types) throws Exception {
        Path sources = Files.createDirectories(root.resolve("src/main/java/com/example"));
        for (String type : types.split("\n(?=[@p])")) {
            String name = type.replaceAll("(?s).*?public (?:abstract )?(?:class|interface) (\\w+).*", "$1");
            Files.writeString(sources.resolve(name + ".java"), """
                    package com.example;
                    import java.util.*;
                    import org.springframework.beans.factory.annotation.*;
                    import org.springframework.data.repository.CrudRepository;
                    import org.springframework.stereotype.*;
                    import org.springframework.web.bind.annotation.*;
                    import javax.persistence.Entity;
                    import org.search.Searchable;
                    """ + type);
        }
    }
}
