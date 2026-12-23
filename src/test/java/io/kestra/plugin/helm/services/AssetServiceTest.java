package io.kestra.plugin.helm.services;

import java.util.List;

import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.assets.Asset;
import io.kestra.core.runners.AssetEmit;
import io.kestra.core.runners.AssetEmitter;
import io.kestra.core.runners.RunContext;
import io.kestra.core.runners.RunContextFactory;
import io.kestra.core.utils.IdUtils;
import io.kestra.plugin.helm.models.AssetFailureBehavior;
import io.kestra.plugin.helm.shared.KubernetesObject;

import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.slf4j.Logger;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.greaterThan;
import static org.hamcrest.Matchers.hasEntry;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.lessThanOrEqualTo;
import static org.hamcrest.Matchers.matchesPattern;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.hasKey;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@KestraTest
class AssetServiceTest {
    @Inject
    private RunContextFactory runContextFactory;

    private static KubernetesObject deployment() {
        return new KubernetesObject("apps/v1", "Deployment", "web", "nginx");
    }

    private static final String NOTHING_SELECTED = "No Helm asset for release '{}': its manifest has no object of the selected `resourceKinds`";

    private static AssetService.Descriptor withResources(List<KubernetesObject> resources) {
        return new AssetService.Descriptor(
            "prod-eu", null, null, "nginx", "web", 7, "nginx", "15.4.2", null, "deployed",
            "nginx", List.of(), resources, false
        );
    }

    private static AssetService.Descriptor descriptor(boolean deleted) {
        return new AssetService.Descriptor(
            "prod-eu",
            "europe-west1",
            "production",
            "nginx",
            "web",
            7,
            "nginx",
            "15.4.2",
            "1.25.3",
            "deployed",
            "https://charts.bitnami.com/bitnami/nginx:15.4.2",
            List.of("prod/nginx/values.yaml"),
            List.of(deployment()),
            deleted
        );
    }

    @Test
    void shouldCarryEveryMetadataKeyTheIssueRequires() {
        var metadata = AssetService.resourceAsset(descriptor(false), deployment()).getMetadata();

        assertThat(metadata, hasEntry("kubernetesNamespace", "web"));
        assertThat(metadata, hasEntry("cluster", "prod-eu"));
        assertThat(metadata, hasEntry("region", "europe-west1"));
        assertThat(metadata, hasEntry("environment", "production"));
        assertThat(metadata, hasEntry("release", "nginx"));
        assertThat(metadata, hasEntry("revision", 7));
        assertThat(metadata, hasEntry("chart", "nginx"));
        assertThat(metadata, hasEntry("chartVersion", "15.4.2"));
        assertThat(metadata, hasEntry("appVersion", "1.25.3"));
        assertThat(metadata, hasEntry("status", "deployed"));
    }

    @Test
    void shouldOmitMetadataKeysWithNoValueRatherThanStoringNulls() {
        AssetService.Descriptor sparse = new AssetService.Descriptor(
            null, null, null, "nginx", "web", null, null, null, null, null, null, null, List.of(), false
        );

        var metadata = AssetService.resourceAsset(sparse, deployment()).getMetadata();

        assertThat(metadata, hasEntry("release", "nginx"));
        assertThat(metadata, not(hasKey("cluster")));
        assertThat(metadata, not(hasKey("region")));
        assertThat(metadata, not(hasKey("revision")));
    }

    @Test
    void shouldIdentifyAResourceByTheLibsAddressTypeAndDisplayName() {
        var resource = AssetService.resourceAsset(descriptor(false), deployment());

        assertThat(resource.getId(), is("helm:4.apps:10.Deployment:3.web:5.nginx"));
        assertThat(resource.getType(), is("apps/v1/Deployment"));
        assertThat(resource.getDisplayName(), is("Deployment web/nginx"));
    }

    @Test
    void shouldKeepTwoGatewaysOfDifferentGroupsApart() {
        var istio = AssetService.resourceAsset(descriptor(false), new KubernetesObject("networking.istio.io/v1", "Gateway", "web", "public"));
        var gatewayApi = AssetService.resourceAsset(descriptor(false), new KubernetesObject("gateway.networking.k8s.io/v1", "Gateway", "web", "public"));

        assertThat(istio.getId(), is("helm:19.networking.istio.io:7.Gateway:3.web:6.public"));
        assertThat(gatewayApi.getId(), is("helm:25.gateway.networking.k8s.io:7.Gateway:3.web:6.public"));
    }

    @Test
    void versionMoveKeepsTheId() {
        var before = AssetService.resourceAsset(descriptor(false), new KubernetesObject("autoscaling/v2beta2", "HorizontalPodAutoscaler", "web", "api"));
        var after = AssetService.resourceAsset(descriptor(false), new KubernetesObject("autoscaling/v2", "HorizontalPodAutoscaler", "web", "api"));

        assertThat(after.getId(), is("helm:11.autoscaling:23.HorizontalPodAutoscaler:3.web:3.api"));
        assertThat(after.getId(), is(before.getId()));
        assertThat(before.getType(), is("autoscaling/v2beta2/HorizontalPodAutoscaler"));
        assertThat(after.getType(), is("autoscaling/v2/HorizontalPodAutoscaler"));
    }

    @Test
    void aClusterScopedObjectHasNoKubernetesNamespaceKey() {
        var role = AssetService.resourceAsset(descriptor(false), new KubernetesObject("rbac.authorization.k8s.io/v1", "ClusterRole", null, "reader"));

        assertThat(role.getId(), is("helm:25.rbac.authorization.k8s.io:11.ClusterRole:1.-:6.reader"));
        assertThat(role.getDisplayName(), is("ClusterRole reader"));
        assertThat(role.getMetadata(), not(hasKey("kubernetesNamespace")));
        assertThat(role.getMetadata(), hasEntry("kind", "ClusterRole"));
        assertThat(role.getMetadata(), hasEntry("name", "reader"));
    }

    @Test
    void aResourceKeepsTodaysMetadataKeys() {
        var metadata = AssetService.resourceAsset(descriptor(false), deployment()).getMetadata();

        assertThat(metadata.keySet(), containsInAnyOrder(
            "cluster", "region", "environment", "release", "revision", "chart", "chartVersion", "appVersion",
            "status", "kind", "name", "kubernetesNamespace"
        ));
        assertThat(metadata, hasEntry("kubernetesNamespace", "web"));
    }

    @Test
    void shouldShortenALongIdTheWayCoresNormalizeIdDoes() {
        var name = "n".repeat(63);
        var longNamespace = "ns".repeat(31);
        var object = new KubernetesObject("apps/v1", "Deployment", longNamespace, name);
        var whole = "helm:%s".formatted(object.address());
        assertThat(whole.length(), is(greaterThan(150)));

        var hash = IdUtils.from(whole);
        var expected = "%s:%s".formatted(whole.substring(0, 150 - hash.length() - 1), hash);

        assertThat(AssetService.resourceAsset(descriptor(false), object).getId(), is(expected));
        assertThat(expected.length(), is(lessThanOrEqualTo(150)));
    }

    @Test
    void shouldReplaceTheCharactersCoreRefusesInAnId() {
        var binding = new KubernetesObject("rbac.authorization.k8s.io/v1", "ClusterRoleBinding", null, "oidc:alice@example.com");
        var role = new KubernetesObject("rbac.authorization.k8s.io/v1", "ClusterRole", null, "team+ops=admin");

        var bindingId = AssetService.resourceAsset(descriptor(false), binding).getId();
        var roleId = AssetService.resourceAsset(descriptor(false), role).getId();

        assertThat(bindingId, is("helm:25.rbac.authorization.k8s.io:18.ClusterRoleBinding:1.-:22.oidc:alice-example.com"));
        assertThat(roleId, is("helm:25.rbac.authorization.k8s.io:11.ClusterRole:1.-:14.team-ops-admin"));
        assertThat(bindingId, matchesPattern("^[a-zA-Z0-9][a-zA-Z0-9._:-]*"));
        assertThat(roleId, matchesPattern("^[a-zA-Z0-9][a-zA-Z0-9._:-]*"));
    }

    @Test
    void twoLongIdsThatDifferOnlyPastTheCutStayDistinct() {
        var namespace = "ns".repeat(31);
        var first = new KubernetesObject("apps/v1", "Deployment", namespace, "%s1".formatted("a".repeat(62)));
        var second = new KubernetesObject("apps/v1", "Deployment", namespace, "%s2".formatted("a".repeat(62)));

        assertThat(
            AssetService.resourceAsset(descriptor(false), first).getId(),
            not(is(AssetService.resourceAsset(descriptor(false), second).getId()))
        );
    }

    @Test
    void anIdOf150CharactersOrFewerIsLeftAsItIs() {
        var object = new KubernetesObject("apps/v1", "Deployment", "web", "n".repeat(63));
        var whole = "helm:%s".formatted(object.address());
        assertThat(whole.length(), is(lessThanOrEqualTo(150)));

        assertThat(AssetService.resourceAsset(descriptor(false), object).getId(), is(whole));
    }

    @Test
    void thereIsNoHelmReleaseAssetAndTheInputsLinkToTheResources() throws Exception {
        var recording = mock(AssetEmitter.class);
        when(recording.emitted()).thenReturn(List.of()).thenReturn(List.of(new AssetEmit(List.of(), List.of())));
        var runContext = mock(RunContext.class);
        when(runContext.assets()).thenReturn(recording);
        when(runContext.logger()).thenReturn(mock(Logger.class));

        AssetService.emit(runContext, descriptor(false), AssetFailureBehavior.WARN);

        var emit = ArgumentCaptor.forClass(AssetEmit.class);
        verify(recording, times(1)).emit(emit.capture());
        assertThat(emit.getValue().outputs().stream().map(Asset::getType).toList(), is(List.of("apps/v1/Deployment")));
        assertThat(
            emit.getValue().inputs().stream().map(input -> input.id()).toList(),
            is(List.of("https:--charts.bitnami.com-bitnami-nginx:15.4.2", "prod-nginx-values.yaml"))
        );
    }

    @Test
    void shouldMarkAssetsDeletedForAnUninstall() {
        var deleted = AssetService.resourceAsset(descriptor(true), deployment());
        var installed = AssetService.resourceAsset(descriptor(false), deployment());

        assertThat(deleted.isDeleted(), is(true));
        assertThat(installed.isDeleted(), is(false));
        assertThat(deleted.getId(), is(installed.getId()));
    }

    @Test
    void noSelectedObjectEmitsNothingAndSaysWhy() throws Exception {
        var emitter = mock(AssetEmitter.class);
        var logger = mock(Logger.class);
        var runContext = mock(RunContext.class);
        when(runContext.assets()).thenReturn(emitter);
        when(runContext.logger()).thenReturn(logger);

        AssetService.emit(runContext, withResources(List.of()), AssetFailureBehavior.WARN);

        verify(emitter, never()).emit(any());
        var order = inOrder(runContext, logger);
        order.verify(runContext).assets();
        order.verify(logger).info(NOTHING_SELECTED, "nginx");
        verify(logger, never()).debug(anyString(), any(Object.class));
    }

    @Test
    void noSelectedObjectOnAnEditionWithoutAssetsSaysOnlyThatAssetsAreUnsupported() throws Exception {
        var logger = mock(Logger.class);
        var runContext = mock(RunContext.class);
        when(runContext.assets()).thenThrow(new UnsupportedOperationException());
        when(runContext.logger()).thenReturn(logger);

        AssetService.emit(runContext, withResources(List.of()), AssetFailureBehavior.FAIL);

        verify(logger).debug("Asset emission is not supported in this edition, skipping.");
        verify(logger, never()).info(anyString(), any(Object.class));
    }

    @Test
    void noResourcesAtAllReadAsNone() throws Exception {
        var emitter = mock(AssetEmitter.class);
        var logger = mock(Logger.class);
        var runContext = mock(RunContext.class);
        when(runContext.assets()).thenReturn(emitter);
        when(runContext.logger()).thenReturn(logger);

        AssetService.emit(runContext, withResources(null), AssetFailureBehavior.FAIL);

        verify(emitter, never()).emit(any());
        verify(logger).info(NOTHING_SELECTED, "nginx");
    }

    @Test
    void aLocalChartInputGetsTheLetterPrefix() throws Exception {
        var emitter = mock(AssetEmitter.class);
        when(emitter.emitted()).thenReturn(List.of());
        var runContext = mock(RunContext.class);
        when(runContext.assets()).thenReturn(emitter);
        when(runContext.logger()).thenReturn(mock(Logger.class));
        var local = new AssetService.Descriptor(
            null, null, null, "nginx", "web", 1, "app", "0.1.0", null, "deployed",
            "./charts/app", List.of(), List.of(deployment()), false
        );

        AssetService.emit(runContext, local, AssetFailureBehavior.WARN);

        var emit = ArgumentCaptor.forClass(AssetEmit.class);
        verify(emitter).emit(emit.capture());
        assertThat(emit.getValue().inputs().stream().map(input -> input.id()).toList(), is(List.of("x.-charts-app")));
    }

    @Test
    void anEmptyIdStaysEmpty() {
        assertThat(AssetService.id(""), is(""));
    }

    @Test
    void shouldReplaceCharactersTheAssetIdPatternRejects() {
        // Asset ids must match ^[a-zA-Z0-9][a-zA-Z0-9._:-]*
        assertThat(AssetService.id("github.com/acme/repo@main"), is("github.com-acme-repo-main"));
        assertThat(AssetService.id("prod-eu:web:nginx"), is("prod-eu:web:nginx"));
    }

    @Test
    void shouldPrefixIdsThatWouldOtherwiseStartWithASeparator() {
        assertThat(AssetService.id(":leading-colon"), is("x:leading-colon"));
        assertThat(AssetService.id("/slash"), is("x-slash"));
    }

    @Test
    void shouldTruncateIdsToTheLengthTheAssetModelAccepts() {
        String id = AssetService.id("a".repeat(400));

        assertThat(id.length(), is(lessThanOrEqualTo(150)));
    }

    @Test
    void twoLongInputReferencesSharingTheirFirst150CharactersStayTwoIds() {
        var shared = "oci://registry.example.com/%s".formatted("charts/".repeat(25));

        for (var ids : List.of(
            List.of(AssetService.id("%sa:1.0.0".formatted(shared)), AssetService.id("%sb:1.0.0".formatted(shared))),
            List.of(AssetService.id("%sa/values.yaml".formatted(shared)), AssetService.id("%sb/values.yaml".formatted(shared)))
        )) {
            assertThat(ids.getFirst(), not(is(ids.get(1))));
            ids.forEach(id -> {
                assertThat(id.length(), is(lessThanOrEqualTo(150)));
                assertThat(id, matchesPattern("^[a-zA-Z0-9][a-zA-Z0-9._:-]*"));
            });
        }
    }

    @Test
    void shouldDegradeQuietlyWhenAssetsAreUnavailable() {
        // OSS returns an emitter that always throws; a deploy must not fail because of it.
        assertDoesNotThrow(() ->
            AssetService.emit(runContextFactory.of(), descriptor(false), AssetFailureBehavior.WARN)
        );
        assertDoesNotThrow(() ->
            AssetService.emit(runContextFactory.of(), descriptor(false), AssetFailureBehavior.FAIL)
        );
    }

    @Test
    void shouldNotClaimSuccessWhenEmissionIsSilentlyDropped() throws Exception {
        // On EE with assets.enableAuto unset, emit() is a no-op that neither throws nor records
        // anything. Stubbed because the open-source emitter throws instead of dropping quietly.
        AssetEmitter dropping = mock(AssetEmitter.class);
        when(dropping.emitted()).thenReturn(List.of());

        Logger logger = mock(Logger.class);

        RunContext runContext = mock(RunContext.class);
        when(runContext.assets()).thenReturn(dropping);
        when(runContext.logger()).thenReturn(logger);

        AssetService.emit(runContext, descriptor(false), AssetFailureBehavior.WARN);

        verify(dropping, times(1)).emit(any());
        verify(logger, never()).info(anyString(), any(), any());
        verify(logger).debug(contains("assets.enableAuto"), eq("nginx"));
    }

    @Test
    void shouldReportSuccessOnlyWhenTheEmitterActuallyGrew() throws Exception {
        AssetEmitter recording = mock(AssetEmitter.class);
        when(recording.emitted())
            .thenReturn(List.of())
            .thenReturn(List.of(new AssetEmit(List.of(), List.of())));

        Logger logger = mock(Logger.class);

        RunContext runContext = mock(RunContext.class);
        when(runContext.assets()).thenReturn(recording);
        when(runContext.logger()).thenReturn(logger);

        AssetService.emit(runContext, descriptor(false), AssetFailureBehavior.WARN);

        verify(logger).info(contains("Emitted"), any(), any());
    }
}
