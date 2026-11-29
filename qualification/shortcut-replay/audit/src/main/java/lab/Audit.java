package lab;

import org.junit.platform.engine.TestExecutionResult;
import org.junit.platform.launcher.TestExecutionListener;
import org.junit.platform.launcher.TestIdentifier;
import org.junit.platform.launcher.TestPlan;

public final class Audit implements TestExecutionListener {
    @Override public void testPlanExecutionStarted(TestPlan plan) { Trace.ready(); }
    @Override public void testPlanExecutionFinished(TestPlan plan) { Trace.done(); }
    @Override public void executionStarted(TestIdentifier identifier) { Trace.started(identifier.getUniqueId()); }
    @Override public void executionFinished(TestIdentifier identifier, TestExecutionResult result) {
        Trace.finished(identifier.getUniqueId());
    }
}
