package dev.dominikbreu.archlens.cache;

import dev.dominikbreu.archlens.extractor.PipelineGraphBuilder;
import dev.dominikbreu.archlens.extractor.PipelineGraphBuilder.Chain;
import dev.dominikbreu.archlens.extractor.PipelineGraphBuilder.Segment;
import dev.dominikbreu.archlens.model.AppEntry;
import dev.dominikbreu.archlens.model.ArchitectureModel;
import dev.dominikbreu.archlens.model.CallEdge;
import dev.dominikbreu.archlens.model.Component;
import dev.dominikbreu.archlens.model.ConfigProperty;
import dev.dominikbreu.archlens.model.Container;
import dev.dominikbreu.archlens.model.DataFlowBranch;
import dev.dominikbreu.archlens.model.DataFlowBranchArm;
import dev.dominikbreu.archlens.model.DataFlowEdge;
import dev.dominikbreu.archlens.model.DataFlowNode;
import dev.dominikbreu.archlens.model.DataFlowPath;
import dev.dominikbreu.archlens.model.DataFlowSink;
import dev.dominikbreu.archlens.model.DataFlowStep;
import dev.dominikbreu.archlens.model.DataSourceInfo;
import dev.dominikbreu.archlens.model.DataSourceUsage;
import dev.dominikbreu.archlens.model.Dependency;
import dev.dominikbreu.archlens.model.DeploymentEntry;
import dev.dominikbreu.archlens.model.Entrypoint;
import dev.dominikbreu.archlens.model.ExternalSystem;
import dev.dominikbreu.archlens.model.ExternalTypeUse;
import dev.dominikbreu.archlens.model.FieldAccess;
import dev.dominikbreu.archlens.model.InterfaceEntry;
import dev.dominikbreu.archlens.model.PersistenceOperation;
import dev.dominikbreu.archlens.model.PersistenceUnitInfo;
import dev.dominikbreu.archlens.model.PersistenceUnitUsage;
import dev.dominikbreu.archlens.model.RuntimeFlow;
import dev.dominikbreu.archlens.model.RuntimeFlowStep;
import dev.dominikbreu.archlens.model.SourceInfo;
import dev.dominikbreu.archlens.model.TransactionPolicy;
import dev.dominikbreu.archlens.model.ids.GraphNodeId;
import dev.dominikbreu.archlens.model.ids.MethodRef;
import dev.dominikbreu.archlens.workflow.WorkflowLink;
import dev.dominikbreu.archlens.workflow.WorkflowLinker;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.apache.commons.lang3.StringUtils;
import org.apache.tinkerpop.gremlin.structure.Direction;
import org.apache.tinkerpop.gremlin.structure.Edge;
import org.apache.tinkerpop.gremlin.structure.T;
import org.apache.tinkerpop.gremlin.structure.Vertex;

/**
 * Projects an {@link ArchitectureModel} into a {@link GraphStore}.
 *
 * <p>Called exactly once per {@code index_workspace} invocation, then discarded.
 * No tool or renderer references this class; they use {@link GraphQuery} instead.</p>
 */
class GraphProjector {

    /** Gremlin property keys and stable sink-identifier marker used during projection. */
    private static final String SOURCE = "source";

    private static final String TECHNOLOGY = "technology";
    private static final String BROKER = "broker";
    private static final String TOPIC = "topic";
    private static final String COMPONENT_ID = "componentId";
    private static final String DERIVED_FROM = "derivedFrom";
    private static final String SOURCE_FILE = "sourceFile";
    private static final String SOURCE_LINE = "sourceLine";
    private static final String SINK_MARKER = ":sink:";
    private static final String METHOD = "method";
    private static final String FIELD_NAME = "fieldName";
    private static final String FIELD_OWNER_COMPONENT_ID = "fieldOwnerComponentId";
    private static final String VIA_FIELD = "viaField";
    private static final String VIA_CHANNEL = "viaChannel";
    private static final String CONFIDENCE = "confidence";
    /** Gremlin relationship labels shared by projection passes. */
    private static final String REL_STARTS_AT = "STARTS_AT";

    private static final String REL_DEPENDS_ON = "DEPENDS_ON";
    private static final String REL_USES_EXTERNAL_TYPE = "USES_EXTERNAL_TYPE";
    private static final String REL_WRITES_STATE = "WRITES_STATE";
    private static final String REL_READS_STATE = "READS_STATE";
    private static final String REL_STATE_HANDOFF = "STATE_HANDOFF";

    private GraphStore store;
    private ArchitectureModel model;

    /** Projects the full architecture model into the store, rebuilding it from scratch. */
    void project(ArchitectureModel sourceModel, GraphStore target) {
        this.store = target;
        this.store.clear();
        this.model = sourceModel;
        if (sourceModel == null) {
            return;
        }
        store.report = GraphQuery.SnapshotReport.of(sourceModel).toJson();

        sourceModel.applications.forEach(this::addApplication);
        sourceModel.components.forEach(this::addComponent);
        sourceModel.entrypoints.forEach(this::addEntrypoint);
        sourceModel.interfaces.forEach(this::addInterface);
        sourceModel.containers.forEach(this::addContainer);
        sourceModel.deployments.forEach(this::addDeployment);
        sourceModel.persistenceUnits.forEach(this::addPersistenceUnit);
        sourceModel.dataSources.forEach(this::addDataSource);
        sourceModel.persistenceOperations.forEach(this::addPersistenceOperation);
        sourceModel.transactionPolicies.forEach(this::addTransactionBoundary);
        sourceModel.externalSystems.forEach(this::addExternalSystem);
        sourceModel.configProperties.forEach(this::addConfigProperty);
        sourceModel.runtimeFlows.forEach(this::addRuntimeFlow);

        sourceModel.applications.forEach(app -> app.componentIds.forEach(componentId -> addEdge(
                app.id.serialize(), componentId.serialize(), "OWNS", Map.of(SOURCE, "application.componentIds"))));
        sourceModel.entrypoints.forEach(entrypoint -> {
            if (entrypoint.componentId != null) {
                addEdge(
                        entrypoint.id.serialize(),
                        entrypoint.componentId.serialize(),
                        REL_STARTS_AT,
                        Map.of(SOURCE, "entrypoint.componentId"));
            }
        });
        sourceModel.interfaces.forEach(interfaceEntry -> {
            if (interfaceEntry.componentId != null) {
                addEdge(
                        interfaceEntry.id,
                        interfaceEntry.componentId.serialize(),
                        "EXPOSES",
                        Map.of(SOURCE, "interface.componentId"));
            }
        });
        sourceModel.containers.forEach(container -> container.componentIds.forEach(componentId ->
                addEdge(container.id, componentId.serialize(), "CONTAINS", Map.of(SOURCE, "container.componentIds"))));
        sourceModel.deployments.forEach(deployment -> deployment.appIds.forEach(
                appId -> addEdge(deployment.id, appId.serialize(), "DEPLOYS", Map.of(SOURCE, "deployment.appIds"))));
        addPersistenceTopologyEdges(sourceModel);
        addConfigurationEdges(sourceModel);
        addMethodPolicyEdges(sourceModel);
        sourceModel.dependencies.forEach(dependency -> addEdge(
                dependency.fromId.serialize(),
                dependency.toId.serialize(),
                REL_DEPENDS_ON,
                dependencyProperties(dependency)));
        sourceModel.externalTypeUses.forEach(this::addExternalTypeUse);
        addCallEdges(sourceModel);
        addFieldAccessEdges(sourceModel);
        sourceModel.runtimeFlows.forEach(this::addRuntimeFlowEdges);
        sourceModel.dataFlowPaths.forEach(this::addDataFlowPath);
        sourceModel.dataFlowPaths.forEach(this::addDataFlowEdges);
        linkDataFlowSinkReaders(sourceModel);
        addWorkflowLinks(sourceModel);
        addPipelineChains(sourceModel);
        computeDerivedProperties();
        this.store.projected = true;
    }

    /** Projects an application/module as an {@code Application} vertex with its packaging and role metadata. */
    private void addApplication(AppEntry app) {
        Vertex vertex = addVertex(app.id.serialize(), "Application", app.name);
        set(vertex, "kind", "application");
        set(vertex, "rootPath", app.rootPath);
        set(vertex, TECHNOLOGY, app.technology);
        set(vertex, "packagingType", app.packagingType);
        set(vertex, "role", app.role);
        set(vertex, "parentAppId", app.parentAppId != null ? app.parentAppId.serialize() : null);
    }

    /** Projects a component as a {@code Component} vertex, indexing it by qualified name, package, module, and stereotypes. */
    private void addComponent(Component component) {
        Vertex vertex = addVertex(component.id.serialize(), "Component", component.name);
        set(vertex, "kind", "component");
        setLower(vertex, "type", component.type != null ? component.type.name() : null);
        setLower(vertex, "componentType", component.type != null ? component.type.name() : null);
        set(vertex, "qualifiedName", component.qualifiedName);
        set(
                vertex,
                "packageName",
                component.packageName != null ? component.packageName : packageName(component.qualifiedName));
        set(vertex, "simpleName", component.name);
        set(vertex, "module", component.module != null ? component.module.serialize() : null);
        set(vertex, TECHNOLOGY, component.technology);
        set(vertex, "language", component.language);
        set(vertex, "stereotypes", String.join(",", component.stereotypes));
        setSource(vertex, component.source);
    }

    /** Projects an entrypoint as an {@code Entrypoint} vertex, including its trigger metadata and resolved {@link #protocolFor protocol}. */
    private void addEntrypoint(Entrypoint entrypoint) {
        Vertex vertex = addVertex(entrypoint.id.serialize(), "Entrypoint", entrypoint.name);
        set(vertex, "kind", "entrypoint");
        setLower(vertex, "type", entrypoint.type != null ? entrypoint.type.name() : null);
        setLower(vertex, "entrypointType", entrypoint.type != null ? entrypoint.type.name() : null);
        set(vertex, "callable", entrypoint.callable != null ? entrypoint.callable.serialize() : null);
        if (entrypoint.primary) set(vertex, "primary", true);
        set(vertex, "httpMethod", entrypoint.httpMethod);
        set(vertex, "path", entrypoint.path);
        set(vertex, "channelName", entrypoint.channelName);
        setLower(vertex, BROKER, entrypoint.broker != null ? entrypoint.broker.name() : null);
        set(vertex, TOPIC, entrypoint.topic);
        set(vertex, "triggerKind", entrypoint.triggerKind);
        set(vertex, "triggerExpression", entrypoint.triggerExpression);
        set(vertex, "parameters", String.join(",", entrypoint.parameters));
        set(vertex, "protocol", protocolFor(entrypoint));
        set(vertex, COMPONENT_ID, entrypoint.componentId != null ? entrypoint.componentId.serialize() : null);
        setSource(vertex, entrypoint.source);
    }

    /** Projects an interface entry (REST client, messaging channel, etc.) as an {@code Interface} vertex. */
    private void addInterface(InterfaceEntry interfaceEntry) {
        Vertex vertex = addVertex(interfaceEntry.id, "Interface", interfaceEntry.name);
        set(vertex, "kind", "interface");
        setLower(vertex, "type", interfaceEntry.type);
        setLower(vertex, "interfaceType", interfaceEntry.type);
        set(vertex, "path", interfaceEntry.path);
        set(vertex, COMPONENT_ID, interfaceEntry.componentId != null ? interfaceEntry.componentId.serialize() : null);
        set(vertex, "module", interfaceEntry.module != null ? interfaceEntry.module.serialize() : null);
        set(vertex, TECHNOLOGY, interfaceEntry.technology);
        setLower(vertex, BROKER, interfaceEntry.broker != null ? interfaceEntry.broker.name() : null);
        set(vertex, TOPIC, interfaceEntry.topic);
        set(vertex, "externalServiceName", interfaceEntry.externalServiceName);
        setSource(vertex, interfaceEntry.source);
    }

    /** Projects a deployment container as a {@code Container} vertex. */
    private void addContainer(Container container) {
        Vertex vertex = addVertex(container.id, "Container", container.name);
        set(vertex, "kind", "container");
        set(vertex, "appId", container.appId != null ? container.appId.serialize() : null);
        set(vertex, TECHNOLOGY, container.technology);
        set(vertex, DERIVED_FROM, container.derivedFrom);
    }

    /** Projects a deployment entry as a {@code Deployment} vertex, including its ports, hosts, and dependency names. */
    private void addDeployment(DeploymentEntry deployment) {
        Vertex vertex = addVertex(deployment.id, "Deployment", deployment.name);
        set(vertex, "kind", "deployment");
        setLower(vertex, "type", deployment.type);
        setLower(vertex, "deploymentType", deployment.type);
        set(vertex, SOURCE, deployment.source);
        set(vertex, "ports", String.join(",", deployment.ports));
        set(vertex, "dependsOn", String.join(",", deployment.dependsOn));
        set(vertex, "roles", String.join(",", deployment.roles));
        set(vertex, "hosts", String.join(",", deployment.hosts));
    }

    /** Projects an external system as an {@code ExternalSystem} vertex. */
    private void addExternalSystem(ExternalSystem externalSystem) {
        Vertex vertex = addVertex(externalSystem.id, "ExternalSystem", externalSystem.name);
        set(vertex, "kind", "externalSystem");
        setLower(vertex, "type", externalSystem.kind);
        setLower(vertex, "externalSystemKind", externalSystem.kind);
        set(vertex, TECHNOLOGY, externalSystem.technology);
        setSource(vertex, externalSystem.source);
    }

    /** Projects a library type as an {@code ExternalType} vertex and links the component using it. */
    private void addExternalTypeUse(ExternalTypeUse use) {
        String name = use.type.substring(use.type.lastIndexOf('.') + 1).replace('$', '.');
        Vertex vertex = addVertex("external-type:" + use.type, "ExternalType", name);
        set(vertex, "kind", "externalType");
        set(vertex, "qualifiedName", use.type);
        set(vertex, "packageName", packageName(use.type));
        addEdge(
                use.componentId.serialize(),
                "external-type:" + use.type,
                REL_USES_EXTERNAL_TYPE,
                Map.of("kind", "external-type", "origins", String.join(",", use.origins), CONFIDENCE, 1.0));
    }

    /** Projects a configuration property as a {@code ConfigProperty} vertex. */
    private void addConfigProperty(ConfigProperty property) {
        Vertex vertex = addVertex(property.id, "ConfigProperty", property.key);
        set(vertex, "kind", "configProperty");
        set(vertex, "key", property.key);
        set(vertex, "value", property.value);
        set(vertex, "resolved", property.resolved);
        set(vertex, "appId", property.appId != null ? property.appId.serialize() : null);
        set(vertex, "sourceFile", property.sourceFile);
        setSource(vertex, property.source);
    }

    /**
     * Links each {@code ExternalSystem} to the {@code ConfigProperty} that supplies its base URL,
     * when one can be matched via {@link #findBaseUrlProperty}.
     */
    private void addConfigurationEdges(ArchitectureModel sourceModel) {
        Map<String, ConfigProperty> propertiesByKey = new LinkedHashMap<>();
        for (ConfigProperty property : sourceModel.configProperties) {
            propertiesByKey.putIfAbsent(property.key, property);
        }
        for (ExternalSystem externalSystem : sourceModel.externalSystems) {
            if (StringUtils.isBlank(externalSystem.baseUrlConfigKey)) continue;
            ConfigProperty property = findBaseUrlProperty(propertiesByKey, externalSystem.baseUrlConfigKey);
            if (property == null) continue;
            addEdge(
                    externalSystem.id,
                    property.id,
                    "CONFIGURED_BY",
                    EvidenceNormalizer.fromSource(externalSystem.source));
        }
    }

    /**
     * Looks up the config property backing an external system's base URL, trying the
     * REST-client and MP-rest-client key conventions in turn.
     */
    private static ConfigProperty findBaseUrlProperty(Map<String, ConfigProperty> propertiesByKey, String configKey) {
        for (String candidate : List.of(
                "quarkus.rest-client." + configKey + ".url",
                "quarkus.rest-client." + configKey + ".uri",
                configKey + "/mp-rest/url",
                configKey + "/mp-rest/uri")) {
            ConfigProperty match = propertiesByKey.get(candidate);
            if (match != null) return match;
        }
        return null;
    }

    /** Projects a JPA persistence unit as a {@code PersistenceUnit} vertex. */
    private void addPersistenceUnit(PersistenceUnitInfo unit) {
        Vertex vertex = addVertex(unit.id, "PersistenceUnit", unit.name);
        set(vertex, "kind", "persistenceUnit");
        set(vertex, "appId", unit.appId != null ? unit.appId.serialize() : null);
        set(vertex, "provider", unit.provider);
        setLower(vertex, "transactionType", unit.transactionType);
        set(vertex, "jtaDataSource", unit.jtaDataSource);
        set(vertex, "nonJtaDataSource", unit.nonJtaDataSource);
        set(vertex, "managedClasses", String.join(",", unit.managedClasses));
        set(vertex, "mappingFiles", String.join(",", unit.mappingFiles));
        set(vertex, "unresolvedPlaceholders", String.join(",", unit.unresolvedPlaceholders));
        setSource(vertex, unit.source);
    }

    /** Projects a data source declaration as a {@code DataSource} vertex. */
    private void addDataSource(DataSourceInfo dataSource) {
        Vertex vertex = addVertex(dataSource.id, "DataSource", dataSource.name);
        set(vertex, "kind", "dataSource");
        set(vertex, "appId", dataSource.appId != null ? dataSource.appId.serialize() : null);
        set(vertex, "jndiName", dataSource.jndiName);
        set(vertex, "aliases", String.join(",", dataSource.aliases));
        set(vertex, "driver", dataSource.driver);
        set(vertex, "endpoint", dataSource.endpoint);
        set(vertex, "databaseKind", dataSource.databaseKind);
        set(vertex, "declarationKind", dataSource.declarationKind);
        set(vertex, "unresolved", dataSource.unresolved);
        setSource(vertex, dataSource.source);
    }

    /** Projects a single JPA/EntityManager operation call site as a {@code PersistenceOperation} vertex. */
    private void addPersistenceOperation(PersistenceOperation operation) {
        Vertex vertex = addVertex(operation.id, "PersistenceOperation", operation.operation);
        set(vertex, "kind", "persistenceOperation");
        set(vertex, "appId", operation.appId != null ? operation.appId.serialize() : null);
        set(vertex, COMPONENT_ID, operation.componentId != null ? operation.componentId.serialize() : null);
        set(vertex, "methodName", operation.methodName);
        set(vertex, "methodSignature", operation.methodSignature);
        set(vertex, "operation", operation.operation);
        set(vertex, "entityType", operation.entityType);
        set(vertex, "argumentName", operation.argumentName);
        set(vertex, "persistenceUnitName", operation.persistenceUnitName);
        setSource(vertex, operation.source);
    }

    /** Projects a method's effective transaction policy as a {@code TransactionBoundary} vertex. */
    private void addTransactionBoundary(TransactionPolicy policy) {
        Vertex vertex = addVertex(policy.id, "TransactionBoundary", policy.methodName);
        set(vertex, "kind", "transactionBoundary");
        set(vertex, "appId", policy.appId != null ? policy.appId.serialize() : null);
        set(vertex, COMPONENT_ID, policy.componentId != null ? policy.componentId.serialize() : null);
        set(vertex, "methodName", policy.methodName);
        set(vertex, "methodSignature", policy.methodSignature);
        set(vertex, "framework", policy.framework);
        set(vertex, "policy", policy.policy);
        set(vertex, "nativePolicy", policy.nativePolicy);
        set(vertex, "readOnly", policy.readOnly);
        set(vertex, "isolation", policy.isolation);
        set(vertex, "rollbackRules", String.join(",", policy.rollbackRules));
        set(vertex, "declarationLevel", policy.declarationLevel);
        set(vertex, "defaulted", policy.defaulted);
        set(vertex, "programmatic", policy.programmatic);
        set(vertex, "limitations", String.join(",", policy.limitations));
        setSource(vertex, policy.source);
    }

    /**
     * Links persistence operations and transaction policies to their owning component/app and to
     * each other: persistence-unit usage, operated-on entity, the transaction boundary governing
     * an operation, and the entrypoint that triggers a transaction policy.
     */
    private void addMethodPolicyEdges(ArchitectureModel sourceModel) {
        for (PersistenceOperation operation : sourceModel.persistenceOperations) {
            if (operation.componentId != null)
                addEdge(
                        operation.componentId.serialize(),
                        operation.id,
                        "PERFORMS_PERSISTENCE_OPERATION",
                        EvidenceNormalizer.fromSource(operation.source));
            sourceModel.persistenceUnits.stream()
                    .filter(unit -> Objects.equals(unit.appId, operation.appId)
                            && Objects.equals(unit.name, operation.persistenceUnitName))
                    .findFirst()
                    .ifPresent(unit -> addEdge(
                            operation.id,
                            unit.id,
                            "USES_PERSISTENCE_UNIT",
                            EvidenceNormalizer.fromSource(operation.source)));
            if (operation.entityType != null
                    && sourceModel.components.stream()
                            .anyMatch(component -> operation.entityType.equals(component.qualifiedName))) {
                addEdge(
                        operation.id,
                        operation.entityType,
                        "OPERATES_ON_ENTITY",
                        EvidenceNormalizer.fromSource(operation.source));
            }
        }
        for (TransactionPolicy policy : sourceModel.transactionPolicies) {
            if (policy.componentId != null) {
                addEdge(
                        policy.componentId.serialize(),
                        policy.id,
                        "HAS_TRANSACTION_BOUNDARY",
                        EvidenceNormalizer.fromSource(policy.source));
            } else if (policy.appId != null) {
                addEdge(
                        policy.appId.serialize(),
                        policy.id,
                        "DECLARES_TRANSACTION_CONFIG",
                        EvidenceNormalizer.fromSource(policy.source));
            }
            sourceModel.persistenceOperations.stream()
                    .filter(operation -> Objects.equals(operation.componentId, policy.componentId)
                            && Objects.equals(operation.methodSignature, policy.methodSignature))
                    .forEach(operation -> addEdge(
                            policy.id,
                            operation.id,
                            "GOVERNS_OPERATION",
                            EvidenceNormalizer.fromSource(policy.source)));
            sourceModel.entrypoints.stream()
                    .filter(entrypoint -> Objects.equals(entrypoint.componentId, policy.componentId)
                            && Objects.equals(entrypoint.name, policy.methodName))
                    .forEach(entrypoint -> addEdge(
                            entrypoint.id.serialize(),
                            policy.id,
                            "USES_TRANSACTION_POLICY",
                            EvidenceNormalizer.fromSource(policy.source)));
        }
    }

    /**
     * Links persistence units to their declaring app, backing data sources, and managed entity
     * components; links usage sites to the persistence unit/data source they resolve to; and
     * links data sources with a known endpoint to a synthetic external-database node.
     */
    private void addPersistenceTopologyEdges(ArchitectureModel sourceModel) {
        for (PersistenceUnitInfo unit : sourceModel.persistenceUnits) {
            if (unit.appId != null) {
                addEdge(
                        unit.appId.serialize(),
                        unit.id,
                        "DECLARES_PERSISTENCE_UNIT",
                        EvidenceNormalizer.fromSource(unit.source));
            }
            for (String dataSourceName :
                    List.of(Objects.toString(unit.jtaDataSource, ""), Objects.toString(unit.nonJtaDataSource, ""))) {
                DataSourceInfo dataSource = findDataSource(sourceModel, unit, dataSourceName);
                if (dataSource != null) {
                    addEdge(unit.id, dataSource.id, "USES_DATASOURCE", EvidenceNormalizer.fromSource(unit.source));
                }
            }
            for (String managedClass : unit.managedClasses) {
                if (sourceModel.components.stream()
                        .anyMatch(component -> managedClass.equals(component.id.serialize()))) {
                    addEdge(unit.id, managedClass, "MANAGES_ENTITY", EvidenceNormalizer.fromSource(unit.source));
                }
            }
        }
        for (PersistenceUnitUsage usage : sourceModel.persistenceUnitUsages) {
            PersistenceUnitInfo unit = findPersistenceUnit(sourceModel, usage);
            if (unit == null) continue;
            String from = usage.componentId != null
                    ? usage.componentId.serialize()
                    : usage.appId != null ? usage.appId.serialize() : null;
            addEdge(from, unit.id, "USES_PERSISTENCE_UNIT", EvidenceNormalizer.fromSource(usage.source));
        }
        for (DataSourceUsage usage : sourceModel.dataSourceUsages) {
            DataSourceInfo dataSource = findDataSource(sourceModel, usage.appId, usage.dataSourceName);
            if (dataSource == null) continue;
            String from = usage.componentId != null
                    ? usage.componentId.serialize()
                    : usage.appId != null ? usage.appId.serialize() : null;
            addEdge(from, dataSource.id, "USES_DATASOURCE", EvidenceNormalizer.fromSource(usage.source));
        }
        for (DataSourceInfo dataSource : sourceModel.dataSources) {
            if (StringUtils.isBlank(dataSource.endpoint) || dataSource.appId == null) continue;
            String externalId = "external:database:" + dataSource.appId.serialize() + ":" + dataSource.endpoint;
            addEdge(dataSource.id, externalId, "CONNECTS_TO", EvidenceNormalizer.fromSource(dataSource.source));
        }
    }

    /**
     * Resolves the persistence unit a usage site refers to: the sole unit for that app when the
     * usage names none, otherwise the unit matching the usage's declared unit name.
     */
    private static PersistenceUnitInfo findPersistenceUnit(ArchitectureModel sourceModel, PersistenceUnitUsage usage) {
        List<PersistenceUnitInfo> candidates = sourceModel.persistenceUnits.stream()
                .filter(unit -> Objects.equals(unit.appId, usage.appId))
                .toList();
        if (StringUtils.isBlank(usage.unitName)) return candidates.size() == 1 ? candidates.getFirst() : null;
        return candidates.stream()
                .filter(unit -> usage.unitName.equals(unit.name))
                .findFirst()
                .orElse(null);
    }

    /** Resolves a data source referenced by a persistence unit's JTA/non-JTA data source name, scoped to the unit's app. */
    private static DataSourceInfo findDataSource(
            ArchitectureModel sourceModel, PersistenceUnitInfo unit, String dataSourceName) {
        return findDataSource(sourceModel, unit.appId, dataSourceName);
    }

    /**
     * Resolves a data source by app and name/JNDI alias, matching after {@link #normalizeJndi}
     * normalization against the data source's JNDI name, plain name, and aliases.
     */
    private static DataSourceInfo findDataSource(
            ArchitectureModel sourceModel, dev.dominikbreu.archlens.model.ids.AppId appId, String dataSourceName) {
        if (StringUtils.isBlank(dataSourceName)) return null;
        String normalized = normalizeJndi(dataSourceName);
        return sourceModel.dataSources.stream()
                .filter(dataSource -> Objects.equals(dataSource.appId, appId))
                .filter(dataSource -> normalized.equals(normalizeJndi(dataSource.jndiName))
                        || normalized.equals(normalizeJndi(dataSource.name))
                        || dataSource.aliases.stream()
                                .map(GraphProjector::normalizeJndi)
                                .anyMatch(normalized::equals))
                .findFirst()
                .orElse(null);
    }

    /**
     * Lowercases and strips a JNDI name of its {@code java:comp/env/}, {@code java:/}, or
     * {@code java:jboss/} prefix, so data source names can be compared regardless of lookup style.
     */
    private static String normalizeJndi(String value) {
        String normalized = Objects.toString(value, "").strip().toLowerCase(Locale.ROOT);
        for (String prefix : List.of("java:comp/env/", "java:/", "java:jboss/")) {
            if (normalized.startsWith(prefix)) normalized = normalized.substring(prefix.length());
        }
        return normalized;
    }

    /** Projects a recorded runtime flow as a {@code RuntimeFlow} vertex. */
    private void addRuntimeFlow(RuntimeFlow flow) {
        Vertex vertex = addVertex(flow.id, "RuntimeFlow", flow.id);
        set(vertex, "kind", "runtimeFlow");
        set(vertex, "entrypointId", flow.entrypointId != null ? flow.entrypointId.serialize() : null);
        set(vertex, "stepCount", flow.steps.size());
    }

    /**
     * Projects a runtime flow's steps as {@code RuntimeFlowStep} vertices linked to the flow and
     * the component they visited, then links consecutive steps belonging to different components
     * with {@code FLOW_CALLS} edges.
     */
    private void addRuntimeFlowEdges(RuntimeFlow flow) {
        addEdge(
                flow.id,
                flow.entrypointId != null ? flow.entrypointId.serialize() : "",
                "STARTED_BY",
                Map.of(SOURCE, "runtimeFlow.entrypointId"));
        Map<String, String> stepByCompId = new LinkedHashMap<>();
        for (RuntimeFlowStep step : flow.steps) {
            String stepId = flow.id + ":step:" + step.order;
            Vertex stepVertex = addVertex(stepId, "RuntimeFlowStep", step.componentName);
            set(stepVertex, "kind", "runtimeFlowStep");
            set(stepVertex, "flowId", flow.id);
            set(stepVertex, "order", step.order);
            set(stepVertex, COMPONENT_ID, step.componentId != null ? step.componentId.serialize() : null);
            setLower(stepVertex, "componentType", step.componentType);
            set(stepVertex, "via", step.via);
            set(stepVertex, METHOD, step.method);
            set(stepVertex, "transactionPolicy", step.transactionPolicy);
            set(stepVertex, "transactionTransition", step.transactionTransition);
            set(stepVertex, "transactionScopeId", step.transactionScopeId);
            set(stepVertex, "transactionConfidence", step.transactionConfidence);
            set(stepVertex, "transactionLimitations", step.transactionLimitations);
            addEdge(flow.id, stepId, "HAS_STEP", Map.of("order", step.order));
            addEdge(
                    stepId,
                    step.componentId != null ? step.componentId.serialize() : "",
                    "VISITS",
                    Map.of("via", Objects.toString(step.via, "")));
            if (step.componentId != null) {
                stepByCompId.putIfAbsent(step.componentId.serialize(), stepId);
            }
        }
        for (RuntimeFlow.FlowEdge edge : flow.edges) {
            if (edge.fromId == null || edge.toId == null) continue;
            String fromStep = stepByCompId.get(edge.fromId.serialize());
            String toStep = stepByCompId.get(edge.toId.serialize());
            if (fromStep != null && toStep != null && !fromStep.equals(toStep)) {
                Map<String, Object> props = new HashMap<>();
                props.put("label", Objects.toString(edge.label, ""));
                props.put("flowId", flow.id);
                props.put("fromComponentId", edge.fromId.serialize());
                props.put("toComponentId", edge.toId.serialize());
                addEdge(fromStep, toStep, "FLOW_CALLS", props);
            }
        }
    }

    /** Projects a tracked data-flow path as a {@code DataFlowPath} vertex. */
    private void addDataFlowPath(DataFlowPath path) {
        Vertex vertex = addVertex(path.id.serialize(), "DataFlowPath", path.id.serialize());
        set(vertex, "kind", "dataFlowPath");
        set(vertex, "entrypointId", path.entrypointId != null ? path.entrypointId.serialize() : null);
        set(vertex, "trackedParam", path.trackedParam);
        set(vertex, "stepCount", path.steps.size());
        set(vertex, "sinkCount", path.sinks.size());
        if (path.truncated) set(vertex, "truncated", true);
    }

    /**
     * Projects the extracted call graph as {@code CALLS} edges between components, or as {@code REGISTERS}
     * edges where the caller only arranges for the callee to run later, carrying
     * call-site evidence (methods, receiver confidence, parameter/argument mappings) as edge
     * properties.
     */
    private void addCallEdges(ArchitectureModel sourceModel) {
        for (CallEdge callEdge : sourceModel.callEdges) {
            if (callEdge.fromComponentId == null || callEdge.toComponentId == null) {
                continue;
            }
            Map<String, Object> props = new HashMap<>();
            props.put("fromMethod", Objects.toString(callEdge.fromMethod, ""));
            props.put("toMethod", Objects.toString(callEdge.toMethod, ""));
            if (callEdge.fromCallable != null) props.put("fromCallable", callEdge.fromCallable.serialize());
            if (callEdge.toCallable != null) props.put("toCallable", callEdge.toCallable.serialize());
            if (callEdge.callSiteLines.size() > 1) {
                props.put("callSiteLines", StringUtils.join(callEdge.callSiteLines, ","));
            }
            props.put("callKind", Objects.toString(callEdge.callKind, ""));
            props.put(SOURCE, "call_graph");
            if (callEdge.receiverEvidence != null) {
                props.put("receiverEvidence", callEdge.receiverEvidence);
            }
            if (callEdge.receiverLocalName != null) {
                props.put("receiverLocalName", callEdge.receiverLocalName);
            }
            props.put("receiverConfidence", callEdge.receiverConfidence);
            props.put("ambiguous", callEdge.ambiguous);
            props.put(GraphStore.RESOLUTION, callEdge.resolution);
            if (callEdge.dispatch != null) props.put("dispatch", callEdge.dispatch);
            if (callEdge.execution != null) {
                props.put("execution", callEdge.execution.name().toLowerCase(Locale.ROOT));
            }
            props.put("receiverExpansionCapped", callEdge.receiverExpansionCapped);
            props.put("paramMapping", formatMapping(callEdge.paramMapping, "->"));
            props.put("resolvedLiteralArgs", formatMapping(callEdge.resolvedLiteralArgs, "="));
            props.put("syntheticParamMappings", String.join(",", callEdge.syntheticParamMappings));
            props.put("assignedToVar", callEdge.assignedToVar);
            props.put("returnsTracked", callEdge.returnsTracked);
            props.put("killedTrackedNames", String.join(",", callEdge.killedTrackedNames));
            if (callEdge.source != null) {
                props.put(SOURCE_FILE, Objects.toString(callEdge.source.file, ""));
                props.put(SOURCE_LINE, callEdge.source.line);
                props.put(DERIVED_FROM, Objects.toString(callEdge.source.derivedFrom, ""));
                props.put(CONFIDENCE, callEdge.source.confidence);
            }
            addEdge(
                    callEdge.fromComponentId.serialize(),
                    callEdge.toComponentId.serialize(),
                    registers(callEdge) ? GraphStore.REGISTERS : "CALLS",
                    props);
        }
    }

    /**
     * Links a data-flow path to its originating entrypoint, projects its steps as
     * {@code DataFlowStep} vertices, and projects/links its sinks, before delegating to
     * {@link #addDataFlowTopology} for the detailed node/branch graph.
     */
    private void addDataFlowEdges(DataFlowPath path) {
        String epVertexId = path.entrypointId != null ? path.entrypointId.serialize() : "";
        addEdge(
                epVertexId,
                path.id.serialize(),
                "ORIGINATES",
                Map.of("trackedParam", Objects.toString(path.trackedParam, "")));

        for (int i = 0; i < path.steps.size(); i++) {
            DataFlowStep step = path.steps.get(i);
            String stepId = path.id.serialize() + ":dfstep:" + i;
            Vertex stepVertex = addVertex(stepId, "DataFlowStep", step.componentName + "." + step.method);
            set(stepVertex, "stepIndex", step.index);
            set(stepVertex, COMPONENT_ID, step.componentId != null ? step.componentId.serialize() : null);
            set(stepVertex, "componentName", step.componentName);
            set(stepVertex, METHOD, step.method);
            set(stepVertex, "localName", step.localName);
            set(stepVertex, "pathId", path.id.serialize());
            addEdge(path.id.serialize(), stepId, "HAS_DATA_STEP", Map.of("stepIndex", step.index));
        }

        for (int i = 0; i < path.sinks.size(); i++) {
            DataFlowSink sink = path.sinks.get(i);
            String sinkId = path.id.serialize() + SINK_MARKER + i;
            addSinkVertex(sinkId, path, sink);
            addEdge(
                    path.id.serialize(),
                    sinkId,
                    "REACHES",
                    Map.of("sinkKind", sink.kind != null ? sink.kind.value() : ""));
            addSinkTargetEdge(sinkId, sink);
        }
        addDataFlowTopology(path);
    }

    /**
     * Projects a data-flow path's detailed topology: flow nodes, the edges between them, and
     * their branches/branch-arms, then links flow nodes that represent a sink to that sink's vertex.
     */
    private void addDataFlowTopology(DataFlowPath path) {
        String pathId = path.id.serialize();
        for (int nodeIdx = 0; nodeIdx < path.flowNodes.size(); nodeIdx++) {
            DataFlowNode node = path.flowNodes.get(nodeIdx);
            String nodeVertexId = flowNodeId(path, node.id);
            Vertex vertex = addVertex(nodeVertexId, "DataFlowNode", nodeLabel(node));
            set(vertex, "kind", "dataFlowNode");
            set(vertex, "pathId", pathId);
            set(vertex, "flowNodeId", node.id);
            set(vertex, "nodeOrder", nodeIdx);
            set(vertex, "nodeKind", node.kind != null ? node.kind.name().toLowerCase(Locale.ROOT) : null);
            set(vertex, COMPONENT_ID, node.componentId != null ? node.componentId.serialize() : null);
            set(vertex, "componentName", node.componentName);
            set(vertex, METHOD, node.method);
            set(vertex, "localName", node.localName);
            setSource(vertex, node.source);
            addEdge(pathId, nodeVertexId, "HAS_FLOW_NODE", Map.of("nodeKind", Objects.toString(node.kind, "")));
        }
        for (DataFlowEdge edge : path.flowEdges) {
            Map<String, Object> props = new LinkedHashMap<>();
            props.put("edgeKind", edge.kind != null ? edge.kind.name().toLowerCase(Locale.ROOT) : "");
            props.put("branchId", edge.branchId);
            props.put("branchArmId", edge.branchArmId);
            props.put("label", edge.label);
            addEdge(flowNodeId(path, edge.fromNodeId), flowNodeId(path, edge.toNodeId), "FLOW_EDGE", props);
        }
        for (DataFlowBranch branch : path.branches) {
            String branchVertexId = branchId(path, branch.id);
            Vertex vertex = addVertex(branchVertexId, "DataFlowBranch", branch.id);
            set(vertex, "kind", "dataFlowBranch");
            set(vertex, "pathId", pathId);
            set(vertex, "branchId", branch.id);
            set(vertex, "branchKind", branch.kind != null ? branch.kind.name().toLowerCase(Locale.ROOT) : null);
            setSource(vertex, branch.source);
            addEdge(pathId, branchVertexId, "HAS_BRANCH", Map.of("branchKind", Objects.toString(branch.kind, "")));
            for (DataFlowBranchArm arm : branch.arms) {
                String armVertexId = branchArmId(path, arm.id);
                Vertex armVertex = addVertex(armVertexId, "DataFlowBranchArm", arm.label);
                set(armVertex, "kind", "dataFlowBranchArm");
                set(armVertex, "pathId", pathId);
                set(armVertex, "branchId", arm.branchId);
                set(armVertex, "branchArmId", arm.id);
                set(armVertex, "label", arm.label);
                set(armVertex, "entryNodeId", arm.entryNodeId);
                addEdge(
                        branchVertexId,
                        armVertexId,
                        "HAS_BRANCH_ARM",
                        Map.of("label", Objects.toString(arm.label, "")));
                addEdge(armVertexId, flowNodeId(path, arm.entryNodeId), "ARM_STARTS_AT", Map.of());
            }
        }
        for (int i = 0; i < path.sinks.size(); i++) {
            DataFlowSink sink = path.sinks.get(i);
            String sinkId = pathId + SINK_MARKER + i;
            path.flowNodes.stream()
                    .filter(node -> node.kind == DataFlowNode.Kind.SINK
                            && Objects.equals(node.componentId, sink.componentId)
                            && Objects.equals(node.method, sink.method))
                    .findFirst()
                    .ifPresent(node -> addEdge(flowNodeId(path, node.id), sinkId, "REACHES_NODE", Map.of()));
        }
    }

    /** Builds a display label for a data-flow node from its component name and method, falling back to whichever one is present. */
    private static String nodeLabel(DataFlowNode node) {
        String component = Objects.toString(node.componentName, "");
        String method = Objects.toString(node.method, "");
        if (!component.isBlank() && !method.isBlank()) return component + "." + method;
        if (!component.isBlank()) return component;
        return method;
    }

    /** Builds the vertex id for a data-flow node scoped to its owning path. */
    private static String flowNodeId(DataFlowPath path, String nodeId) {
        return path.id.serialize() + ":node:" + nodeId;
    }

    /** Builds the vertex id for a data-flow branch scoped to its owning path. */
    private static String branchId(DataFlowPath path, String branchId) {
        return path.id.serialize() + ":branch:" + branchId;
    }

    /** Builds the vertex id for a data-flow branch arm scoped to its owning path. */
    private static String branchArmId(DataFlowPath path, String branchArmId) {
        return path.id.serialize() + ":arm:" + branchArmId;
    }

    /**
     * Projects a data-flow sink as a {@code DataFlowSink} vertex, carrying its kind-specific
     * evidence (channel/broker/topic for messaging sinks, entity/persistence-unit for store
     * sinks, etc.).
     */
    private void addSinkVertex(String sinkId, DataFlowPath path, DataFlowSink sink) {
        Vertex sinkVertex = addVertex(sinkId, "DataFlowSink", sink.componentName);
        set(sinkVertex, "kind", "dataFlowSink");
        set(sinkVertex, "sinkKind", sink.kind != null ? sink.kind.value() : null);
        set(sinkVertex, "pathId", path.id.serialize());
        set(sinkVertex, COMPONENT_ID, sink.componentId != null ? sink.componentId.serialize() : null);
        set(sinkVertex, METHOD, sink.method);
        set(sinkVertex, FIELD_NAME, sink.fieldName);
        set(
                sinkVertex,
                FIELD_OWNER_COMPONENT_ID,
                sink.fieldOwnerComponentId != null ? sink.fieldOwnerComponentId.serialize() : null);
        set(sinkVertex, "channel", sink.channel);
        setLower(sinkVertex, BROKER, sink.broker != null ? sink.broker.name() : null);
        set(sinkVertex, TOPIC, sink.topic);
        set(sinkVertex, "topicPropertyKey", sink.topicPropertyKey);
        set(sinkVertex, "payloadType", sink.payloadType);
        set(sinkVertex, "entityType", sink.entityType);
        set(sinkVertex, "persistenceUnitName", sink.persistenceUnitName);
        set(sinkVertex, "repositoryOperation", sink.repositoryOperation);
        set(sinkVertex, "linkEvidence", sink.linkEvidence);
        set(sinkVertex, "calleeQualifiedName", sink.calleeQualifiedName);
        set(
                sinkVertex,
                "callerComponentId",
                sink.callerComponentId != null ? sink.callerComponentId.serialize() : null);
        setSource(sinkVertex, sink.source);
    }

    /** Links a sink vertex to the component it actually affects: the field owner for STORE sinks, or the calling component otherwise. */
    private void addSinkTargetEdge(String sinkId, DataFlowSink sink) {
        if (sink.kind == DataFlowSink.Kind.STORE && sink.fieldOwnerComponentId != null) {
            addEdge(
                    sinkId,
                    sink.fieldOwnerComponentId.serialize(),
                    "ON_FIELD",
                    Map.of(FIELD_NAME, Objects.toString(sink.fieldName, "")));
        } else if (sink.componentId != null) {
            addEdge(
                    sinkId,
                    sink.componentId.serialize(),
                    "AT_COMPONENT",
                    Map.of(METHOD, Objects.toString(sink.method, "")));
        }
    }

    /** Links every sink of every data-flow path to the downstream paths that read from it, via {@link #linkSinkReaders}. */
    private void linkDataFlowSinkReaders(ArchitectureModel sourceModel) {
        for (DataFlowPath path : sourceModel.dataFlowPaths) {
            for (int i = 0; i < path.sinks.size(); i++) {
                linkSinkReaders(path, i, path.sinks.get(i));
            }
        }
    }

    /**
     * Adds a {@code LINKS_TO} edge from one sink to each path listed in its {@code linkedPathIds},
     * for STORE/MESSAGING/EVENT_BUS sinks only, carrying the field or channel that connects them.
     */
    private void linkSinkReaders(DataFlowPath path, int sinkIndex, DataFlowSink sink) {
        if (sink.linkedPathIds == null || sink.linkedPathIds.isEmpty()) return;
        if (sink.kind != DataFlowSink.Kind.STORE
                && sink.kind != DataFlowSink.Kind.MESSAGING
                && sink.kind != DataFlowSink.Kind.EVENT_BUS) return;
        String sinkId = path.id.serialize() + SINK_MARKER + sinkIndex;
        Map<String, Object> props = new HashMap<>();
        props.put("linkKind", sink.kind.value());
        if (sink.kind == DataFlowSink.Kind.STORE) {
            props.put(VIA_FIELD, Objects.toString(sink.fieldName, ""));
            props.put(
                    FIELD_OWNER_COMPONENT_ID,
                    sink.fieldOwnerComponentId != null ? sink.fieldOwnerComponentId.serialize() : "");
        } else {
            props.put(VIA_CHANNEL, Objects.toString(sink.channel, ""));
        }
        for (dev.dominikbreu.archlens.model.ids.DataFlowPathId downstreamPathId : sink.linkedPathIds) {
            addEdge(sinkId, downstreamPathId.serialize(), "LINKS_TO", props);
        }
    }

    /** Runs the {@link WorkflowLinker} over the model and projects each resulting link as a {@code WORKFLOW_LINK} edge between the two data-flow paths it connects. */
    private void addWorkflowLinks(ArchitectureModel sourceModel) {
        for (WorkflowLink link : new WorkflowLinker().link(sourceModel)) {
            Map<String, Object> props = new HashMap<>();
            props.put("kind", link.kind().name());
            props.put(CONFIDENCE, link.confidence());
            props.put("fromEntrypointId", Objects.toString(link.fromEntrypointId(), ""));
            props.put("toEntrypointId", Objects.toString(link.toEntrypointId(), ""));
            if (link.channel() != null) {
                props.put("channel", link.channel());
                props.put(VIA_CHANNEL, link.channel());
            }
            if (link.fieldOwnerComponentId() != null) {
                props.put(FIELD_OWNER_COMPONENT_ID, link.fieldOwnerComponentId());
            }
            if (link.fieldName() != null) {
                props.put(FIELD_NAME, link.fieldName());
                props.put(VIA_FIELD, link.fieldName());
            }
            if (link.entityType() != null) props.put("entityType", link.entityType());
            if (link.repositoryOperation() != null) props.put("repositoryOperation", link.repositoryOperation());
            if (link.evidence() != null) props.put("evidence", link.evidence());
            addEdge(link.fromPathId(), link.toPathId(), "WORKFLOW_LINK", props);
        }
    }

    /** Builds pipeline chains via {@link PipelineGraphBuilder} and projects each one as a {@code PipelineChain} vertex with its segment edges. */
    private void addPipelineChains(ArchitectureModel sourceModel) {
        List<Chain> chains = new PipelineGraphBuilder().build(sourceModel, 32);
        int chainIdx = 0;
        for (Chain chain : chains) {
            chainIdx++;
            String chainId = "chain:" + chainIdx;
            addChainVertex(chainId, chain);
            addChainSegmentEdges(chainId, chain, sourceModel);
        }
    }

    /** Projects a pipeline chain as a {@code PipelineChain} vertex, recording its root entrypoint and the sink kinds linking its segments. */
    private void addChainVertex(String chainId, Chain chain) {
        Segment root = chain.segments.getFirst();
        String rootEpId =
                (root.path != null && root.path.entrypointId != null) ? root.path.entrypointId.serialize() : "";
        Vertex vertex = addVertex(chainId, "PipelineChain", chainId);
        set(vertex, "kind", "pipelineChain");
        set(vertex, "segmentCount", chain.segments.size());
        set(vertex, "rootEntrypointId", rootEpId);
        StringBuilder linkKinds = new StringBuilder();
        for (int i = 1; i < chain.segments.size(); i++) {
            DataFlowSink in = chain.segments.get(i).incomingSink;
            if (!linkKinds.isEmpty()) linkKinds.append(',');
            linkKinds.append(in != null && in.kind != null ? in.kind.value() : "");
        }
        set(vertex, "linkKinds", linkKinds.toString());
        if (chain.limited) set(vertex, "limited", true);
    }

    /** Links a pipeline chain to each of its segments' data-flow paths via {@code HAS_SEGMENT} edges, carrying the incoming sink's link kind and field/channel. */
    private void addChainSegmentEdges(String chainId, Chain chain, ArchitectureModel sourceModel) {
        for (int i = 0; i < chain.segments.size(); i++) {
            Segment seg = chain.segments.get(i);
            Map<String, Object> edgeProps = new HashMap<>();
            edgeProps.put("segmentIndex", i);
            DataFlowSink in = seg.incomingSink;
            if (in != null) {
                edgeProps.put("linkKind", in.kind != null ? in.kind.value() : "");
                edgeProps.put("incomingSinkId", incomingSinkId(chain, i, sourceModel));
                if (in.kind == DataFlowSink.Kind.STORE) {
                    edgeProps.put(VIA_FIELD, Objects.toString(in.fieldName, ""));
                    edgeProps.put(
                            FIELD_OWNER_COMPONENT_ID,
                            in.fieldOwnerComponentId != null ? in.fieldOwnerComponentId.serialize() : "");
                } else {
                    edgeProps.put(VIA_CHANNEL, Objects.toString(in.channel, ""));
                }
            }
            addEdge(chainId, seg.path.id.serialize(), "HAS_SEGMENT", edgeProps);
        }
    }

    /** Finds the vertex id of the sink in the previous segment that hands off into the given segment, or an empty string for the chain's first segment. */
    private String incomingSinkId(Chain chain, int segmentIndex, ArchitectureModel sourceModel) {
        if (segmentIndex == 0) return "";
        Segment prev = chain.segments.get(segmentIndex - 1);
        DataFlowSink target = chain.segments.get(segmentIndex).incomingSink;
        for (int i = 0; i < prev.path.sinks.size(); i++) {
            if (prev.path.sinks.get(i) == target) return prev.path.id.serialize() + SINK_MARKER + i;
        }
        return "";
    }

    /**
     * Builds the edge properties for a {@code DEPENDS_ON} edge: kind, provenance, confidence,
     * runtime-relevance/condensability flags, and whether it crosses a module boundary.
     */
    private Map<String, Object> dependencyProperties(Dependency dependency) {
        Map<String, Object> properties = new HashMap<>();
        properties.put("id", dependency.id != null ? dependency.id.serialize() : null);
        properties.put("kind", Objects.toString(dependency.kind, ""));
        properties.put("dependencyKind", Objects.toString(dependency.kind, ""));
        properties.put(DERIVED_FROM, Objects.toString(dependency.derivedFrom, ""));
        properties.put(CONFIDENCE, dependency.confidence);
        if (dependency.resolution != null) properties.put(GraphStore.RESOLUTION, dependency.resolution);
        if (!dependency.mayExecute) properties.put("mayExecute", false);
        if (!dependency.origins.isEmpty()) properties.put("origins", String.join(",", dependency.origins));
        properties.put("isRuntimeRelevant", isRuntimeRelevant(dependency));
        properties.put("isCondensable", isCondensable(dependency));
        properties.put("weight", dependency.confidence);
        Component from = componentById(dependency.fromId.serialize());
        Component to = componentById(dependency.toId.serialize());
        properties.put("fromModule", from != null ? Objects.toString(from.module, "") : "");
        properties.put("toModule", to != null ? Objects.toString(to.module, "") : "");
        properties.put("isCrossModule", from != null && to != null && !Objects.equals(from.module, to.module));
        return properties;
    }

    /** Projects all field accesses as {@code WRITES_STATE}/{@code READS_STATE} edges, then links writes to same-field reads as state handoffs. */
    private void addFieldAccessEdges(ArchitectureModel sourceModel) {
        Map<dev.dominikbreu.archlens.model.ids.FieldRef, List<FieldAccess>> readsByState = new LinkedHashMap<>();
        Map<dev.dominikbreu.archlens.model.ids.FieldRef, List<FieldAccess>> writesByState = new LinkedHashMap<>();
        for (FieldAccess access : sourceModel.fieldAccesses) {
            indexFieldAccess(access, readsByState, writesByState);
        }
        linkStateHandoffs(sourceModel, writesByState, readsByState);
    }

    /**
     * Adds one field access as a {@code WRITES_STATE}/{@code READS_STATE} edge and indexes it by
     * field for later state-handoff linking; ignores accesses with no resolved kind, component,
     * or field binding.
     */
    private void indexFieldAccess(
            FieldAccess access,
            Map<dev.dominikbreu.archlens.model.ids.FieldRef, List<FieldAccess>> readsByState,
            Map<dev.dominikbreu.archlens.model.ids.FieldRef, List<FieldAccess>> writesByState) {
        if (access.kind == null || access.componentId == null || access.fieldBinding == null) {
            return;
        }
        dev.dominikbreu.archlens.model.ids.ComponentId fieldOwner =
                access.fieldBinding instanceof dev.dominikbreu.archlens.model.ids.FieldBinding.CrossComponent(var ref)
                        ? ref.owner()
                        : access.componentId;
        String fieldName = access.fieldBinding.fieldName();
        String edgeLabel = access.kind == FieldAccess.Kind.WRITE ? REL_WRITES_STATE : REL_READS_STATE;
        addEdge(access.componentId.serialize(), fieldOwner.serialize(), edgeLabel, fieldAccessProperties(access));
        dev.dominikbreu.archlens.model.ids.FieldRef key =
                new dev.dominikbreu.archlens.model.ids.FieldRef(fieldOwner, fieldName);
        if (access.kind == FieldAccess.Kind.WRITE) {
            writesByState.computeIfAbsent(key, ignored -> new ArrayList<>()).add(access);
        } else if (access.kind == FieldAccess.Kind.READ) {
            readsByState.computeIfAbsent(key, ignored -> new ArrayList<>()).add(access);
        }
    }

    /** For every state field with recorded writes, links each write to every read of the same field via {@link #linkWriteToRead}. */
    private void linkStateHandoffs(
            ArchitectureModel sourceModel,
            Map<dev.dominikbreu.archlens.model.ids.FieldRef, List<FieldAccess>> writesByState,
            Map<dev.dominikbreu.archlens.model.ids.FieldRef, List<FieldAccess>> readsByState) {
        for (Map.Entry<dev.dominikbreu.archlens.model.ids.FieldRef, List<FieldAccess>> entry :
                writesByState.entrySet()) {
            List<FieldAccess> reads = readsByState.get(entry.getKey());
            if (reads == null) {
                continue;
            }
            for (FieldAccess write : entry.getValue()) {
                for (FieldAccess read : reads) {
                    linkWriteToRead(write, read, sourceModel);
                }
            }
        }
    }

    /**
     * Links a state write to a state read of the same field: a direct {@code STATE_HANDOFF} edge
     * when they're in different components, or propagated through callers when they're in the
     * same component but different methods.
     */
    private void linkWriteToRead(FieldAccess write, FieldAccess read, ArchitectureModel sourceModel) {
        if (Objects.equals(write.componentId, read.componentId)) {
            if (!Objects.equals(write.method, read.method)) {
                propagateStateHandoffThroughCallers(write, read, sourceModel);
            }
        } else {
            addEdge(
                    write.componentId.serialize(),
                    read.componentId.serialize(),
                    REL_STATE_HANDOFF,
                    stateHandoffProperties(write, read));
        }
    }

    /** Builds the edge properties for a single field-access edge: field name/owner, accessing method, access kind, and source evidence. */
    private Map<String, Object> fieldAccessProperties(FieldAccess access) {
        Map<String, Object> properties = new HashMap<>();
        String fieldName;
        if (access.fieldBinding != null) {
            fieldName = access.fieldBinding.fieldName();
        } else {
            fieldName = "";
        }
        dev.dominikbreu.archlens.model.ids.ComponentId fieldOwner;
        if (access.fieldBinding instanceof dev.dominikbreu.archlens.model.ids.FieldBinding.CrossComponent(var ref)) {
            fieldOwner = ref.owner();
        } else {
            fieldOwner = (access.componentId != null ? access.componentId : null);
        }
        properties.put(FIELD_NAME, fieldName);
        properties.put(FIELD_OWNER_COMPONENT_ID, fieldOwner != null ? fieldOwner.serialize() : "");
        properties.put(METHOD, Objects.toString(access.method, ""));
        properties.put("accessKind", access.kind != null ? access.kind.name().toLowerCase(Locale.ROOT) : "");
        properties.put(SOURCE, "field_access");
        if (access.source != null) {
            properties.put(SOURCE_FILE, Objects.toString(access.source.file, ""));
            properties.put(SOURCE_LINE, access.source.line);
            properties.put(DERIVED_FROM, Objects.toString(access.source.derivedFrom, ""));
            properties.put(CONFIDENCE, access.source.confidence);
        }
        return properties;
    }

    /** Builds the edge properties for a {@code STATE_HANDOFF} edge: the field name/owner and the writer/reader methods on each side. */
    private Map<String, Object> stateHandoffProperties(FieldAccess write, FieldAccess read) {
        Map<String, Object> properties = new HashMap<>();
        String writeFieldName;
        if (write.fieldBinding != null) {
            writeFieldName = write.fieldBinding.fieldName();
        } else {
            writeFieldName = "";
        }
        dev.dominikbreu.archlens.model.ids.ComponentId writeFieldOwner;
        if (write.fieldBinding instanceof dev.dominikbreu.archlens.model.ids.FieldBinding.CrossComponent(var ref)) {
            writeFieldOwner = ref.owner();
        } else {
            writeFieldOwner = (write.componentId != null ? write.componentId : null);
        }
        properties.put(FIELD_NAME, writeFieldName);
        properties.put(FIELD_OWNER_COMPONENT_ID, writeFieldOwner != null ? writeFieldOwner.serialize() : "");
        properties.put("writerMethod", Objects.toString(write.method, ""));
        properties.put("readerMethod", Objects.toString(read.method, ""));
        properties.put(SOURCE, "field_access");
        properties.put(CONFIDENCE, 0.8);
        return properties;
    }

    /**
     * Links a write/read pair on the same field within one component by connecting their
     * respective callers instead, since a same-component handoff carries no cross-component
     * signal on its own.
     */
    private void propagateStateHandoffThroughCallers(
            FieldAccess write, FieldAccess read, ArchitectureModel sourceModel) {
        Set<dev.dominikbreu.archlens.model.ids.ComponentId> writerCallers =
                collectCallers(sourceModel, new MethodRef(write.componentId, write.method, write.callable));
        Set<dev.dominikbreu.archlens.model.ids.ComponentId> readerCallers =
                collectCallers(sourceModel, new MethodRef(read.componentId, read.method, read.callable));
        for (dev.dominikbreu.archlens.model.ids.ComponentId caller1 : writerCallers) {
            for (dev.dominikbreu.archlens.model.ids.ComponentId caller2 : readerCallers) {
                if (!caller1.equals(caller2)) {
                    addEdge(
                            caller1.serialize(),
                            caller2.serialize(),
                            REL_STATE_HANDOFF,
                            stateHandoffProperties(write, read));
                }
            }
        }
    }

    private static boolean registers(CallEdge edge) {
        return edge.execution != null && !edge.execution.runs();
    }

    /** Collects the components that call a specific method on a target component, based on the extracted call graph. */
    private Set<dev.dominikbreu.archlens.model.ids.ComponentId> collectCallers(
            ArchitectureModel sourceModel, MethodRef target) {
        Set<dev.dominikbreu.archlens.model.ids.ComponentId> callers = new HashSet<>();
        for (CallEdge e : sourceModel.callEdges) {
            if (e.fromComponentId == null || e.toComponentId == null || e.toMethod == null || registers(e)) {
                continue;
            }
            if (target.component().equals(e.toComponentId)
                    && target.method().equals(e.toMethod)
                    && target.mayBe(e.toCallable)) {
                callers.add(e.fromComponentId);
            }
        }
        return callers;
    }

    /**
     * Computes graph-wide derived metrics after projection: fan-in/out and degree for every
     * vertex, entrypoint reachability, and (for components) the full architectural relevance
     * scoring from {@link ArchitectureRelevanceScorer}.
     */
    private void computeDerivedProperties() {
        Set<String> entrypointReachable = reachableFromEntrypoints();
        for (Vertex vertex : store.verticesById.values()) {
            int fanIn = countEdges(vertex, Direction.IN, REL_DEPENDS_ON);
            int fanOut = countEdges(vertex, Direction.OUT, REL_DEPENDS_ON);
            set(vertex, "fanIn", fanIn);
            set(vertex, "fanOut", fanOut);
            set(vertex, "degree", fanIn + fanOut);
            set(
                    vertex,
                    "entrypointReachable",
                    entrypointReachable.contains(vertex.id().toString()));
            if ("Component".equals(vertex.label())) {
                int ownedEntrypoints = countEdges(vertex, Direction.IN, REL_STARTS_AT);
                ArchitectureRelevanceScorer.Relevance relevance = ArchitectureRelevanceScorer.score(
                        componentById(vertex.id().toString()),
                        new ArchitectureRelevanceScorer.Metrics(
                                fanIn,
                                fanOut,
                                ownedEntrypoints,
                                countEdges(vertex, Direction.OUT, REL_READS_STATE),
                                countEdges(vertex, Direction.OUT, REL_WRITES_STATE),
                                countCrossComponentStateEdges(vertex, REL_READS_STATE),
                                countCrossComponentStateEdges(vertex, REL_WRITES_STATE),
                                countEdges(vertex, Direction.IN, REL_STATE_HANDOFF),
                                countEdges(vertex, Direction.OUT, REL_STATE_HANDOFF)));
                set(vertex, "ownedEntrypointCount", ownedEntrypoints);
                set(vertex, "workflowRelevant", relevance.workflowRelevant());
                set(vertex, "businessRelevant", relevance.businessRelevant());
                set(vertex, "infrastructureRole", relevance.infrastructureRole());
                set(vertex, "noiseScore", relevance.noiseScore());
                set(vertex, "workflowBridgeScore", relevance.workflowBridgeScore());
                set(vertex, "architecturalWeight", relevance.architecturalWeight());
                set(vertex, "primaryRole", relevance.primaryRole());
                set(vertex, "supportRole", relevance.supportRole());
                set(vertex, "agentCategory", relevance.agentCategory());
                set(vertex, "classificationEvidence", relevance.classificationEvidence());
            }
        }
    }

    /**
     * Computes the set of vertex ids reachable by traversing outward from every {@code Entrypoint}
     * vertex, across the full set of structural/dependency/data-flow edge labels. A relationship
     * that is only assumed reaches nothing.
     */
    @SuppressWarnings("unchecked")
    private Set<String> reachableFromEntrypoints() {
        return store.g
                .V()
                .hasLabel("Entrypoint")
                .aggregate("seen")
                .repeat(org.apache
                        .tinkerpop
                        .gremlin
                        .process
                        .traversal
                        .dsl
                        .graph
                        .__
                        .outE(
                                REL_STARTS_AT,
                                "CALLS",
                                REL_DEPENDS_ON,
                                REL_USES_EXTERNAL_TYPE,
                                "VISITS",
                                "ORIGINATES",
                                "REACHES",
                                "LINKS_TO",
                                "WORKFLOW_LINK",
                                REL_WRITES_STATE,
                                REL_READS_STATE,
                                REL_STATE_HANDOFF,
                                "ON_FIELD",
                                "AT_COMPONENT",
                                "HAS_SEGMENT",
                                "USES_PERSISTENCE_UNIT",
                                "USES_DATASOURCE",
                                "MANAGES_ENTITY",
                                "USES_TRANSACTION_POLICY",
                                "HAS_TRANSACTION_BOUNDARY",
                                "GOVERNS_OPERATION",
                                "PERFORMS_PERSISTENCE_OPERATION",
                                "OPERATES_ON_ENTITY",
                                "CONNECTS_TO",
                                "CONFIGURED_BY")
                        .not(GraphStore.uncertain())
                        .inV()
                        .where(org.apache.tinkerpop.gremlin.process.traversal.P.without("seen"))
                        .aggregate("seen"))
                .cap("seen")
                .unfold()
                .id()
                .map(Object::toString)
                .toSet();
    }

    /** Counts a vertex's edges with the given label in the given direction. */
    private int countEdges(Vertex vertex, Direction direction, String label) {
        int count = 0;
        Iterator<Edge> edges = vertex.edges(direction, label);
        while (edges.hasNext()) {
            edges.next();
            count++;
        }
        return count;
    }

    /** Counts a vertex's outgoing edges with the given label whose target is a different vertex (i.e. excludes self-loops). */
    private int countCrossComponentStateEdges(Vertex vertex, String label) {
        int count = 0;
        String vertexId = vertex.id().toString();
        Iterator<Edge> edges = vertex.edges(Direction.OUT, label);
        while (edges.hasNext()) {
            Edge edge = edges.next();
            if (!vertexId.equals(edge.inVertex().id().toString())) {
                count++;
            }
        }
        return count;
    }

    /**
     * Returns the existing vertex for the given id, or creates and registers a new one with the
     * given label and name if none exists yet; falls back to a generated id when {@code id} is blank.
     */
    private Vertex addVertex(String id, String label, String name) {
        if (StringUtils.isBlank(id)) {
            id = label + ":" + store.verticesById.size();
        }
        GraphNodeId key = GraphNodeId.of(id);
        Vertex existing = store.verticesById.get(key);
        if (existing != null) {
            return existing;
        }
        Vertex vertex = store.graph.addVertex(T.id, id, T.label, label);
        set(vertex, "name", name);
        store.verticesById.put(key, vertex);
        return vertex;
    }

    /**
     * Adds an edge between two already-registered vertices, normalizing its properties via
     * {@link EvidenceNormalizer}; does nothing if either endpoint id is missing or unregistered.
     */
    private void addEdge(String fromId, String toId, String label, Map<String, ?> properties) {
        if (fromId == null || toId == null || fromId.isBlank() || toId.isBlank()) {
            return;
        }
        Vertex from = store.verticesById.get(GraphNodeId.of(fromId));
        Vertex to = store.verticesById.get(GraphNodeId.of(toId));
        if (from == null || to == null) {
            return;
        }
        Edge edge = from.addEdge(label, to);
        EvidenceNormalizer.normalize(properties).forEach((key, value) -> set(edge, key, value));
    }

    /** Looks up a component in the source model by its serialized id. */
    private Component componentById(String componentId) {
        if (model == null || componentId == null) {
            return null;
        }
        return model.components.stream()
                .filter(component -> componentId.equals(component.id.serialize()))
                .findFirst()
                .orElse(null);
    }

    /** Returns the package portion of a qualified name (everything before the last {@code '.'}), or an empty string if there is none. */
    private static String packageName(String qualifiedName) {
        if (qualifiedName == null) {
            return null;
        }
        int index = qualifiedName.lastIndexOf('.');
        if (index > 0) {
            return qualifiedName.substring(0, index);
        } else {
            return "";
        }
    }

    /** Maps an entrypoint's type to the protocol label used for filtering/rendering (e.g. {@code http}, {@code messaging}). */
    private static String protocolFor(Entrypoint entrypoint) {
        if (entrypoint.type == null) {
            return null;
        }
        return switch (entrypoint.type) {
            case REST_ENDPOINT -> "http";
            case JMS_CONSUMER -> "jms";
            case MESSAGING_CONSUMER, MESSAGING_PRODUCER -> "messaging";
            case CDI_EVENT_OBSERVER -> "event";
            case SCHEDULER -> "scheduler";
            case EJB_BUSINESS_METHOD -> "ejb";
            case RMI_ENDPOINT -> "rmi";
            case MAIN_METHOD -> "main";
            case STREAM_COLLECTOR -> "stream";
            case UI_ROOT, UI_EVENT -> "ui";
            case EVENT_BUS_CONSUMER -> "event-bus";
            case WEBSOCKET_ENDPOINT -> "websocket";
            case SSE_ENDPOINT -> "sse";
            case GRPC_METHOD -> "grpc";
            case ENTITY_EVENT_LISTENER -> "entity-event";
            case UNKNOWN -> "unknown";
        };
    }

    /**
     * Returns true if a dependency's kind suggests it reflects a real runtime call path
     * (injection, method call, event, client, or messaging), as opposed to a purely
     * structural/compile-time relationship.
     */
    private static boolean isRuntimeRelevant(Dependency dependency) {
        String kind = Objects.toString(dependency.kind, "").toLowerCase(Locale.ROOT);
        return kind.contains("injection")
                || kind.contains("method")
                || kind.contains("event")
                || kind.contains("client")
                || kind.contains("message")
                || dependency.origins.contains("call")
                || dependency.origins.contains("construction");
    }

    /** Returns true if either endpoint of a dependency is a utility-like component, making the edge a candidate for condensing in views that hide low-signal dependencies. */
    private boolean isCondensable(Dependency dependency) {
        Component from = componentById(dependency.fromId.serialize());
        Component to = componentById(dependency.toId.serialize());
        return isUtilityLike(from) || isUtilityLike(to);
    }

    /** Returns true if a component's type is {@code UTILITY} or {@code UNKNOWN}. */
    private static boolean isUtilityLike(Component component) {
        return component != null
                && component.type != null
                && ("UTILITY".equals(component.type.name()) || "UNKNOWN".equals(component.type.name()));
    }

    /** Formats a string map as a comma-separated {@code key<separator>value} list, or an empty string if the map is null/empty. */
    private static String formatMapping(Map<String, String> mapping, String separator) {
        if (mapping == null || mapping.isEmpty()) {
            return "";
        }
        return mapping.entrySet().stream()
                .map(entry -> entry.getKey() + separator + entry.getValue())
                .collect(java.util.stream.Collectors.joining(","));
    }

    /** Sets a vertex property, skipping null or blank values so absent data doesn't pollute the graph. */
    private static void set(Vertex vertex, String key, Object value) {
        if (value != null && !Objects.toString(value).isBlank()) {
            vertex.property(key, value);
        }
    }

    /** Sets a vertex property to the lowercased value, skipping null or blank values. */
    private static void setLower(Vertex vertex, String key, String value) {
        if (value != null && !value.isBlank()) {
            vertex.property(key, value.toLowerCase(Locale.ROOT));
        }
    }

    /** Sets an edge property, skipping null or blank values. */
    private static void set(Edge edge, String key, Object value) {
        if (value != null && !Objects.toString(value).isBlank()) {
            edge.property(key, value);
        }
    }

    /** Copies a domain object's source info onto a vertex as normalized evidence properties via {@link EvidenceNormalizer}. */
    private static void setSource(Vertex vertex, SourceInfo source) {
        EvidenceNormalizer.fromSource(source).forEach((key, value) -> set(vertex, key, value));
    }
}
