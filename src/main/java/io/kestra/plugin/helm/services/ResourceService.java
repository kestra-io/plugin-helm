package io.kestra.plugin.helm.services;

import java.util.List;
import java.util.Set;

import io.kestra.plugin.helm.models.ReleaseResource;
import io.kestra.plugin.helm.shared.KubernetesObject;
import io.kestra.plugin.helm.shared.ManifestService;

public final class ResourceService {
    public static final List<String> DEFAULT_RESOURCE_KINDS = List.of(
        "Deployment",
        "StatefulSet",
        "DaemonSet",
        "Service",
        "Ingress",
        "ConfigMap",
        "Secret",
        "PersistentVolumeClaim",
        "Job",
        "CronJob",
        "HorizontalPodAutoscaler",
        "ServiceAccount"
    );

    private ResourceService() {
    }

    public static List<KubernetesObject> select(String manifest, String releaseNamespace, List<String> resourceKinds) {
        var kinds = Set.copyOf(resourceKinds == null ? DEFAULT_RESOURCE_KINDS : resourceKinds);

        return ManifestService.parse(manifest, releaseNamespace, ManifestService.WELL_KNOWN_CLUSTER_SCOPED).stream()
            .filter(object -> kinds.contains(object.kind()))
            .toList();
    }

    // A cluster-scoped object keeps the release namespace in the outputs, unlike its asset id.
    public static List<ReleaseResource> outputs(List<KubernetesObject> objects, String releaseNamespace) {
        return objects.stream()
            .map(object -> new ReleaseResource(
                object.kind(),
                object.name(),
                object.namespace() != null ? object.namespace() : releaseNamespace
            ))
            .toList();
    }
}
