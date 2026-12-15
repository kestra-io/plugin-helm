package io.kestra.plugin.helm.services;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import io.kestra.core.models.assets.Asset;
import io.kestra.core.models.assets.AssetIdentifier;
import io.kestra.core.models.assets.Custom;
import io.kestra.core.runners.AssetEmit;
import io.kestra.core.runners.RunContext;
import io.kestra.core.utils.IdUtils;
import io.kestra.plugin.helm.models.AssetFailureBehavior;
import io.kestra.plugin.helm.shared.KubernetesObject;

public final class AssetService {
    private static final String ID_PREFIX = "helm:";
    private static final int MAX_ID_LENGTH = 150;

    public static final String FILE_TYPE = "io.kestra.plugin.ee.assets.File";
    public static final String CHART_TYPE = "io.kestra.plugin.helm.assets.Chart";

    private AssetService() {
    }

    public record Descriptor(
        String cluster,
        String region,
        String environment,
        String releaseName,
        String namespace,
        Integer revision,
        String chart,
        String chartVersion,
        String appVersion,
        String status,
        String chartReference,
        List<String> valuesReferences,
        List<KubernetesObject> resources,
        boolean deleted
    ) {
    }

    public static void emit(RunContext runContext, Descriptor descriptor, AssetFailureBehavior behavior) throws Exception {
        try {
            var emitter = runContext.assets();
            var objects = descriptor.resources() == null ? List.<KubernetesObject>of() : descriptor.resources();
            if (objects.isEmpty()) {
                runContext.logger().info(
                    "No Helm asset for release '{}': its manifest has no object of the selected `resourceKinds`",
                    descriptor.releaseName()
                );
                return;
            }

            var before = emitter.emitted().size();

            var inputs = new ArrayList<AssetIdentifier>();
            if (descriptor.chartReference() != null) {
                inputs.add(new AssetIdentifier(null, null, id(descriptor.chartReference()), CHART_TYPE));
            }
            if (descriptor.valuesReferences() != null) {
                descriptor.valuesReferences().stream()
                    .map(reference -> new AssetIdentifier(null, null, id(reference), FILE_TYPE))
                    .forEach(inputs::add);
            }

            var resources = objects.stream()
                .map(resource -> resourceAsset(descriptor, resource))
                .toList();

            emitter.emit(new AssetEmit(inputs, resources));

            // emit() is a silent no-op unless assets.enableAuto is set on the task (the flag backs the
            // whole AssetEmitter, not only auto-detection of dynamically-referenced assets), so check
            // emitted() actually grew before claiming success.
            if (emitter.emitted().size() > before) {
                runContext.logger().info(
                    "Emitted {} Helm asset(s) for release '{}'",
                    resources.size(),
                    descriptor.releaseName()
                );
            } else {
                runContext.logger().debug(
                    "Helm assets for release '{}' were not recorded — set `assets.enableAuto: true` on this task to register them",
                    descriptor.releaseName()
                );
            }
        } catch (UnsupportedOperationException e) {
            runContext.logger().debug("Asset emission is not supported in this edition, skipping.");
        } catch (Exception e) {
            if (behavior == AssetFailureBehavior.FAIL) {
                throw e;
            }
            runContext.logger().warn("Unable to emit Helm assets for release '{}'", descriptor.releaseName(), e);
        }
    }

    static Asset resourceAsset(Descriptor descriptor, KubernetesObject resource) {
        var metadata = baseMetadata(descriptor);
        put(metadata, "kind", resource.kind());
        put(metadata, "name", resource.name());
        put(metadata, "kubernetesNamespace", resource.namespace());

        var asset = Custom.builder()
            .id(resourceId(resource))
            .type(resource.type())
            .displayName(resource.displayName())
            .metadata(metadata)
            .build();

        return descriptor.deleted() ? asset.toDeleted() : asset;
    }

    private static Map<String, Object> baseMetadata(Descriptor descriptor) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        put(metadata, "cluster", descriptor.cluster());
        put(metadata, "region", descriptor.region());
        put(metadata, "environment", descriptor.environment());
        put(metadata, "release", descriptor.releaseName());
        put(metadata, "revision", descriptor.revision());
        put(metadata, "chart", descriptor.chart());
        put(metadata, "chartVersion", descriptor.chartVersion());
        put(metadata, "appVersion", descriptor.appVersion());
        put(metadata, "status", descriptor.status());

        return metadata;
    }

    private static void put(Map<String, Object> metadata, String key, Object value) {
        if (value != null) {
            metadata.put(key, value);
        }
    }

    // Core's Asset.normalizeId on 2.1: a hash of the whole id replaces the tail, so long ids that differ past the cut stay distinct.
    private static String resourceId(KubernetesObject resource) {
        var id = sanitize("%s%s".formatted(ID_PREFIX, resource.address()));
        if (id.length() <= MAX_ID_LENGTH) {
            return id;
        }

        var hash = IdUtils.from(id);
        return "%s:%s".formatted(id.substring(0, MAX_ID_LENGTH - hash.length() - 1), hash);
    }

    static String id(String raw) {
        var sanitized = sanitize(raw);
        return sanitized.length() > MAX_ID_LENGTH ? sanitized.substring(0, MAX_ID_LENGTH) : sanitized;
    }

    private static String sanitize(String raw) {
        var sanitized = raw.replaceAll("[^a-zA-Z0-9._:-]", "-");

        return !sanitized.isEmpty() && !Character.isLetterOrDigit(sanitized.charAt(0)) ? "x%s".formatted(sanitized) : sanitized;
    }
}
