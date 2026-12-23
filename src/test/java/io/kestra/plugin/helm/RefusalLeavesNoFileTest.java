package io.kestra.plugin.helm;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.tasks.RunnableTask;
import io.kestra.core.runners.RunContextFactory;
import io.kestra.core.utils.IdUtils;
import io.kestra.core.utils.TestsUtils;
import io.kestra.plugin.helm.shared.ChartSource;
import io.kestra.plugin.kubernetes.shared.models.Connection;

import jakarta.inject.Inject;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertThrows;

@KestraTest
class RefusalLeavesNoFileTest {
    private static final String KUBECONFIG = """
        apiVersion: v1
        kind: Config
        """;

    @Inject
    private RunContextFactory runContextFactory;

    @TestFactory
    Stream<DynamicTest> aRefusedValuesFileLeavesNoInlineValuesFile() {
        Map<String, Property<List<String>>> entries = Map.of(
            "blank", Property.ofValue(List.of("  ")),
            "pebble", Property.ofExpression("{{ [inputs.bad] }}")
        );
        return entries.entrySet().stream().flatMap(entry -> Stream.of(upgrade(entry.getValue()), template(entry.getValue()))
            .map(task -> DynamicTest.dynamicTest(
                "%s with a %s values file".formatted(task.getClass().getSimpleName(), entry.getKey()),
                () -> assertRefusedLeavesNoFile(task)
            )));
    }

    @Test
    void aRefusedClusterAccessLeavesNoInlineValuesFile() throws Exception {
        var task = Upgrade.builder().id(IdUtils.create()).type(Upgrade.class.getName())
            .releaseName(Property.ofValue("shop")).kubeconfig(Property.ofValue(KUBECONFIG)).connection(Connection.builder().build())
            .chart(ChartSource.builder().path(Property.ofValue("hello")).build())
            .values(Property.ofValue(Map.of("password", "hunter2"))).build();

        var failure = assertRefusedLeavesNoFile(task);

        assertThat(failure.getMessage(), containsString("Set either `connection` or `kubeconfig`"));
    }

    @Test
    void theKubeconfigHoldsTheNamespaceTheTaskAlreadyChecked() throws Exception {
        var task = Status.builder().id(IdUtils.create()).type(Status.class.getName())
            .releaseName(Property.ofValue("shop")).namespace(Property.ofValue("other"))
            .connection(Connection.builder().build()).build();
        var runContext = TestsUtils.mockRunContext(runContextFactory, task, Map.of());

        task.kubeArgs(runContext, "checked");

        var kubeconfig = Files.readString(runContext.workingDir().resolve(Path.of(AbstractHelm.KUBECONFIG_FILE)));
        assertThat(kubeconfig, containsString("\"namespace\":\"checked\""));
    }

    private Upgrade upgrade(Property<List<String>> valuesFrom) {
        return Upgrade.builder().id(IdUtils.create()).type(Upgrade.class.getName())
            .releaseName(Property.ofValue("shop")).kubeconfig(Property.ofValue(KUBECONFIG))
            .chart(ChartSource.builder().path(Property.ofValue("hello")).build())
            .values(Property.ofValue(Map.of("password", "hunter2"))).valuesFrom(valuesFrom).build();
    }

    private Template template(Property<List<String>> valuesFrom) {
        return Template.builder().id(IdUtils.create()).type(Template.class.getName())
            .releaseName(Property.ofValue("shop"))
            .chart(ChartSource.builder().path(Property.ofValue("hello")).build())
            .values(Property.ofValue(Map.of("password", "hunter2"))).valuesFrom(valuesFrom).build();
    }

    private IllegalArgumentException assertRefusedLeavesNoFile(AbstractHelm task) throws Exception {
        var runContext = TestsUtils.mockRunContext(runContextFactory, task, Map.of("bad", "v{{ x }}.yaml"));

        var failure = assertThrows(IllegalArgumentException.class, () -> ((RunnableTask<?>) task).run(runContext));

        assertThat(Files.exists(runContext.workingDir().resolve(Path.of(AbstractHelm.INLINE_VALUES_FILE))), is(false));
        assertThat(Files.exists(runContext.workingDir().resolve(Path.of(AbstractHelm.KUBECONFIG_FILE))), is(false));
        return failure;
    }
}
