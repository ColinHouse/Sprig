package dev.sprig.gradle;

import java.util.ArrayList;
import java.util.List;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.TaskAction;
import javax.inject.Inject;

/** Explicit lock update task. It is deliberately not attached to build/check. */
public abstract class SprigResolveTask extends SprigTask {
    private boolean offline;

    @Inject
    public SprigResolveTask(org.gradle.process.ExecOperations execOperations) {
        super(execOperations);
    }

    /**
     * Whether Gradle runs offline, read while the build is configured: a task
     * action may not ask its project, which the configuration cache does not keep.
     */
    @Input
    public boolean isOffline() {
        return offline;
    }

    public void setOffline(boolean offline) {
        this.offline = offline;
    }

    @TaskAction
    public void resolve() {
        List<String> arguments = new ArrayList<>(List.of("resolve", "--json"));
        if (offline) {
            arguments.add("--offline");
        }
        executeSprig(arguments);
    }
}
