package io.kestra.plugin.helm;

import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.ObjectMapper;

import io.kestra.core.exceptions.IllegalVariableEvaluationException;
import io.kestra.core.models.annotations.PluginProperty;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.tasks.runners.TaskRunner;
import io.kestra.core.runners.RunContext;
import io.kestra.core.serializers.JacksonMapper;
import io.kestra.plugin.helm.models.Release;
import io.kestra.plugin.helm.shared.ChartSource;
import io.kestra.plugin.helm.shared.HelmArguments;
import io.kestra.plugin.scripts.exec.AbstractExecScript;
import io.kestra.plugin.scripts.exec.scripts.models.ScriptOutput;
import io.kestra.plugin.scripts.runner.docker.Docker;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.ToString;
import lombok.experimental.SuperBuilder;

@SuperBuilder
// callSuper = false keeps the inherited env out of toString, it can hold registry credentials
@ToString(callSuper = false)
@EqualsAndHashCode
@Getter
@NoArgsConstructor
public abstract class AbstractHelm extends AbstractExecScript {
    private static final String DEFAULT_IMAGE = "alpine/helm:4.3.0";

    protected static final String RELEASE_FILE = "release.json";
    protected static final String MANIFEST_FILE = "manifest.yaml";
    protected static final String INLINE_VALUES_FILE = ".kestra-values.yaml";
    protected static final String KUBECONFIG_FILE = ".kubeconfig";

    protected static final ObjectMapper JSON = JacksonMapper.ofJson();

    @Schema(
        title = "Task runner",
        description = "Runner used to launch the Helm CLI container; defaults to Docker with an empty entrypoint."
    )
    @Builder.Default
    @PluginProperty(group = "execution")
    @Valid
    protected TaskRunner<?> taskRunner = Docker.builder()
        .type(Docker.class.getName())
        .entryPoint(new ArrayList<>())
        .build();

    @Schema(
        title = "Container image",
        description = "Image providing the `helm` binary. Defaults to `" + DEFAULT_IMAGE + "`. This plugin targets Helm 4; a Helm 3 image will reject flags such as `--rollback-on-failure` and `--force-replace`."
    )
    @Builder.Default
    @PluginProperty(group = "execution")
    protected Property<String> containerImage = Property.ofValue(DEFAULT_IMAGE);

    protected ScriptOutput execute(RunContext runContext, List<String> commands, List<String> outputFiles) throws Exception {
        return execute(runContext, commands, outputFiles, Map.of());
    }

    // withEnv replaces the task's own env, so it is merged here and the lib's variables win over a same-named one.
    protected ScriptOutput execute(
        RunContext runContext,
        List<String> commands,
        List<String> outputFiles,
        Map<String, String> libEnv
    ) throws Exception {
        var rOutputFiles = new ArrayList<>(runContext.render(this.getOutputFiles()).asList(String.class));
        rOutputFiles.addAll(outputFiles);

        var rEnv = new HashMap<>(runContext.render(this.getEnv()).asMap(String.class, String.class));
        rEnv.putAll(libEnv);

        return this.commands(runContext)
            .withEnv(rEnv)
            .withInterpreter(this.getInterpreter())
            .withBeforeCommands(this.getBeforeCommands())
            .withBeforeCommandsWithOptions(true)
            .withCommands(Property.ofValue(commands))
            .withOutputFiles(rOutputFiles)
            .run();
    }

    // Helm's files are in the other outputs, and a glob must not expose the kubeconfig or inline values
    protected Map<String, URI> userOutputFiles(ScriptOutput output) {
        var files = new HashMap<>(output.getOutputFiles());
        files.keySet().removeAll(List.of(RELEASE_FILE, MANIFEST_FILE, KUBECONFIG_FILE, INLINE_VALUES_FILE));
        return files;
    }

    protected String readOutputFile(RunContext runContext, ScriptOutput output, String name) throws Exception {
        URI uri = output.getOutputFiles().get(name);

        if (uri == null) {
            throw new IllegalStateException("Helm did not produce the expected output file '" + name + "'.");
        }

        try (InputStream stream = runContext.storage().getFile(uri)) {
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    // Helm writes "Pulled:" and "Digest:" to stdout ahead of the JSON when a chart comes from an
    // OCI registry, so the captured file is not valid JSON on its own. Parsing from the first
    // brace keeps that banner out without discarding anything Helm meant as output.
    protected static Release parseRelease(String raw, String fileName) throws Exception {
        int start = raw.indexOf('{');

        if (start < 0) {
            // Capped: Helm echoes rendered values on some failures, which can include a secret.
            String output = raw.strip();
            throw new IllegalStateException(
                "Helm returned no JSON in '" + fileName + "'. Output was: "
                    + (output.length() > 500 ? output.substring(0, 500) + "... (truncated)" : output)
            );
        }

        return JSON.readValue(raw.substring(start), Release.class);
    }

    // Refused before any file or container: the lib reads every object's namespace from it, and helm would act on it first.
    protected static String releaseNamespace(RunContext runContext, Property<String> namespace) throws IllegalVariableEvaluationException {
        var rNamespace = runContext.render(namespace).as(String.class).orElse("default");
        if (rNamespace.isBlank() || "-".equals(rNamespace) || rNamespace.contains("/")) {
            throw new IllegalArgumentException("The `namespace` property must be a Kubernetes namespace name, such as `web`: not blank, not `-` and with no `/`.");
        }
        return rNamespace;
    }

    protected ChartArgs chartArgs(
        RunContext runContext,
        ChartSource chart,
        Property<Map<String, Object>> values,
        Property<List<String>> valuesFrom
    ) throws Exception {
        if (chart == null) {
            throw new IllegalArgumentException("`chart` is required.");
        }

        ChartSource.ResolvedChart resolved = chart.resolve(runContext);
        var chartArguments = HelmArguments.chart(resolved);

        var rValuesFrom = runContext.render(valuesFrom).asList(String.class);
        var valuesFiles = new ArrayList<>(rValuesFrom);

        var rValues = runContext.render(values).asMap(String.class, Object.class);
        if (!rValues.isEmpty()) {
            runContext.workingDir().createFile(
                INLINE_VALUES_FILE,
                JacksonMapper.ofYaml().writeValueAsBytes(rValues)
            );
            valuesFiles.add(INLINE_VALUES_FILE);
        }

        var valuesArguments = HelmArguments.values(valuesFiles);

        var env = new HashMap<>(chartArguments.env());
        env.putAll(valuesArguments.env());

        return new ChartArgs(chartArguments.text(), valuesArguments.text(), env, resolved.reference(), rValuesFrom);
    }

    protected record ChartArgs(String chart, String values, Map<String, String> env, String reference, List<String> valuesReferences) {
    }

    protected static String quote(String value) {
        return "'" + value.replace("'", "'\\''") + "'";
    }

    protected static String outputFile(String name) {
        return name;
    }
}
