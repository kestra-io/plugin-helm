package io.kestra.plugin.helm;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Stream;

import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.tasks.RunnableTask;
import io.kestra.core.runners.RunContextFactory;
import io.kestra.core.utils.IdUtils;
import io.kestra.core.utils.TestsUtils;
import io.kestra.plugin.helm.shared.ChartSource;

import jakarta.inject.Inject;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertThrows;

@KestraTest
class NamespaceRefusalTest {
    private static final String KUBECONFIG = """
        apiVersion: v1
        kind: Config
        """;

    @Inject
    private RunContextFactory runContextFactory;

    @TestFactory
    Stream<DynamicTest> aNamespaceThatNamesNoNamespaceIsRefusedBeforeAnyFile() {
        Map<String, Function<Property<String>, AbstractHelm>> tasks = Map.of(
            "Upgrade", namespace -> Upgrade.builder().id(IdUtils.create()).type(Upgrade.class.getName())
                .releaseName(Property.ofValue("shop")).namespace(namespace).kubeconfig(Property.ofValue(KUBECONFIG))
                .chart(ChartSource.builder().path(Property.ofValue("hello")).build())
                .values(Property.ofValue(Map.of("message", "hi"))).build(),
            "Template", namespace -> Template.builder().id(IdUtils.create()).type(Template.class.getName())
                .releaseName(Property.ofValue("shop")).namespace(namespace)
                .chart(ChartSource.builder().path(Property.ofValue("hello")).build())
                .values(Property.ofValue(Map.of("message", "hi"))).build(),
            "Status", namespace -> Status.builder().id(IdUtils.create()).type(Status.class.getName())
                .releaseName(Property.ofValue("shop")).namespace(namespace).kubeconfig(Property.ofValue(KUBECONFIG)).build(),
            "Rollback", namespace -> Rollback.builder().id(IdUtils.create()).type(Rollback.class.getName())
                .releaseName(Property.ofValue("shop")).namespace(namespace).kubeconfig(Property.ofValue(KUBECONFIG)).build(),
            "Uninstall", namespace -> Uninstall.builder().id(IdUtils.create()).type(Uninstall.class.getName())
                .releaseName(Property.ofValue("shop")).namespace(namespace).kubeconfig(Property.ofValue(KUBECONFIG)).build()
        );
        Map<String, Property<String>> namespaces = Map.of(
            "empty", Property.ofValue(""),
            "blank", Property.ofValue("  "),
            "dash", Property.ofValue("-"),
            "slash", Property.ofValue("a/b"),
            "empty input", Property.ofExpression("{{ inputs.ns }}")
        );
        return tasks.entrySet().stream().flatMap(task -> namespaces.entrySet().stream().map(namespace -> DynamicTest.dynamicTest(
            "%s with a %s namespace".formatted(task.getKey(), namespace.getKey()),
            () -> assertRefusedBeforeAnyFile(task.getValue().apply(namespace.getValue()))
        )));
    }

    private void assertRefusedBeforeAnyFile(AbstractHelm task) throws Exception {
        var runContext = TestsUtils.mockRunContext(runContextFactory, task, Map.of("ns", ""));

        var failure = assertThrows(IllegalArgumentException.class, () -> ((RunnableTask<?>) task).run(runContext));

        assertThat(failure.getMessage(), is("The `namespace` property must be a Kubernetes namespace name, such as `web`: not blank, not `-` and with no `/`."));
        assertThat(Files.exists(runContext.workingDir().resolve(Path.of(AbstractHelm.INLINE_VALUES_FILE))), is(false));
        assertThat(Files.exists(runContext.workingDir().resolve(Path.of(AbstractHelm.KUBECONFIG_FILE))), is(false));
    }

    @Test
    void aNamespaceSetToNothingKeepsDefault() throws Exception {
        var task = Status.builder().id(IdUtils.create()).type(Status.class.getName()).releaseName(Property.ofValue("shop")).build();
        var runContext = TestsUtils.mockRunContext(runContextFactory, task, Map.of());

        assertThat(AbstractHelm.releaseNamespace(runContext, null), is("default"));
    }
}
