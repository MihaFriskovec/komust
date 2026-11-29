package io.komust.gradle.replay;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.CodeSource;
import java.util.Base64;
import java.util.Collections;
import org.junit.platform.engine.TestExecutionResult;
import org.junit.platform.engine.support.descriptor.ClassSource;
import org.junit.platform.engine.support.descriptor.MethodSource;
import org.junit.platform.launcher.TestExecutionListener;
import org.junit.platform.launcher.TestIdentifier;
import org.junit.platform.launcher.TestPlan;

/** An observer in the consumer's existing launcher and test JVM. */
public final class ReplayJUnitListener implements TestExecutionListener {
    private static final String DIRECTORY = System.getProperty("komust.replay.eventDirectory");
    private static final long PID = ProcessHandle.current().pid();

    @Override public void testPlanExecutionStarted(TestPlan plan) {
        write("PLAN", "", "", "STARTED", Runtime.version().toString(), "");
        attestQualifiedClass();
    }

    @Override public void testPlanExecutionFinished(TestPlan plan) {
        write("PLAN", "", "", "FINISHED", "", "");
    }

    @Override public void executionStarted(TestIdentifier identifier) {
        event(identifier, "STARTED", "");
    }

    @Override public void executionSkipped(TestIdentifier identifier, String reason) {
        event(identifier, "SKIPPED", reason);
    }

    @Override public void executionFinished(TestIdentifier identifier, TestExecutionResult result) {
        String outcome = result.getStatus() == TestExecutionResult.Status.SUCCESSFUL
            ? "PASSED" : result.getStatus().name();
        event(identifier, outcome, result.getThrowable()
            .map(failure -> failure.getClass().getName() + ": " + failure.getMessage()).orElse(""));
    }

    private static void event(TestIdentifier identifier, String outcome, String detail) {
        write(identifier.isTest() ? "TEST" : "CONTAINER", identifier.getUniqueId(),
            identifier.getDisplayName(), outcome, detail, outcome.equals("STARTED") || outcome.equals("SKIPPED") ? "" : artifact(identifier));
    }

    private static String artifact(TestIdentifier identifier) {
        var source = identifier.getSource().orElse(null);
        String className;
        if (source instanceof MethodSource) {
            className = ((MethodSource) source).getClassName();
        } else if (source instanceof ClassSource) {
            className = ((ClassSource) source).getClassName();
        } else {
            return "";
        }
        try {
            var type = Class.forName(className, false, Thread.currentThread().getContextClassLoader());
            CodeSource origin = type.getProtectionDomain().getCodeSource();
            return origin == null || origin.getLocation() == null ? "" : origin.getLocation().toExternalForm();
        } catch (ClassNotFoundException | LinkageError | SecurityException unavailable) {
            return "";
        }
    }

    private static void attestQualifiedClass() {
        String name = System.getProperty("komust.replay.irClass");
        if (name == null || DIRECTORY == null) return;
        try {
            var type = Class.forName(name, false, Thread.currentThread().getContextClassLoader());
            var origin = type.getProtectionDomain().getCodeSource();
            if (origin == null || origin.getLocation() == null) return;
            var location = Path.of(origin.getLocation().toURI()).toRealPath();
            Files.writeString(Path.of(DIRECTORY, "ir-owner-" + PID + ".txt"),
                name + "\t" + location + "\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (ReflectiveOperationException | LinkageError | SecurityException | java.net.URISyntaxException unavailable) {
            // The routing proof will reject a missing attestation.
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    private static synchronized void write(String... fields) {
        if (DIRECTORY == null) return;

        var encoded = new String[fields.length];
        for (int index = 0; index < fields.length; index++) {
            encoded[index] = Base64.getEncoder().encodeToString(fields[index].getBytes(StandardCharsets.UTF_8));
        }
        try {
            Files.write(Path.of(DIRECTORY, "events-" + PID + ".tsv"),
                Collections.singleton(String.join("\t", encoded)), StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }
}
