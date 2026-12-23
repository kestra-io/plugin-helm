package io.kestra.plugin.helm.services;

import java.util.List;

import io.kestra.plugin.helm.models.ReleaseResource;

import org.junit.jupiter.api.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;

class ResourceServiceTest {
    private static final String MANIFEST = """
        apiVersion: apps/v1
        kind: Deployment
        metadata:
          name: api
        ---
        apiVersion: rbac.authorization.k8s.io/v1
        kind: ClusterRole
        metadata:
          name: reader
        ---
        apiVersion: v1
        kind: Service
        metadata:
          name: api
          namespace: other
        ---
        apiVersion: v1
        kind: Pod
        metadata:
          name: skipped
        """;

    @Test
    void selectsTheRequestedKindsOnly() {
        var objects = ResourceService.select(MANIFEST, "web", List.of("Deployment", "ClusterRole"));

        assertThat(objects.stream().map(object -> object.kind()).toList(), contains("Deployment", "ClusterRole"));
    }

    @Test
    void anUnsetKindListMeansTheDefaultKinds() {
        var objects = ResourceService.select(MANIFEST, "web", null);

        assertThat(objects.stream().map(object -> object.kind()).toList(), contains("Deployment", "Service"));
    }

    @Test
    void outputsKeepTheReleaseNamespaceForAClusterScopedObject() {
        var objects = ResourceService.select(MANIFEST, "web", List.of("Deployment", "ClusterRole", "Service"));

        var outputs = ResourceService.outputs(objects, "web");

        assertThat(outputs, hasSize(3));
        assertThat(outputs.getFirst(), is(new ReleaseResource("Deployment", "api", "web")));
        assertThat(outputs.get(1), is(new ReleaseResource("ClusterRole", "reader", "web")));
        assertThat(outputs.get(2), is(new ReleaseResource("Service", "api", "other")));
        assertThat(objects.get(1).namespace(), is((String) null));
    }
}
