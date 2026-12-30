import com.sun.jdi.Bootstrap;
import com.sun.jdi.ReferenceType;
import com.sun.jdi.event.BreakpointEvent;
import com.sun.jdi.event.ClassPrepareEvent;
import com.sun.jdi.event.VMDeathEvent;
import com.sun.jdi.event.VMDisconnectEvent;
import java.util.ArrayList;
import java.util.List;

/** Use actual VM breakpoints, including one in a local class emitted from the same source. */
public final class DebugProbe {
    public static void main(String[] args) throws Exception {
        String main = args[0];
        String file = args[1];
        var connector = Bootstrap.virtualMachineManager().defaultConnector();
        var launch = connector.defaultArguments();
        launch.get("options").setValue("-cp classes");
        launch.get("main").setValue(main);
        var vm = connector.launch(launch);
        try {
            var prepare = vm.eventRequestManager().createClassPrepareRequest();
            prepare.addClassFilter(main + "*");
            prepare.enable();
            var reached = new ArrayList<Integer>();
            while (true) {
                var events = vm.eventQueue().remove(15000);
                if (events == null) throw new AssertionError("Timed out after " + reached);
                for (var event : events) {
                    if (event instanceof ClassPrepareEvent ready) {
                        ReferenceType type = ready.referenceType();
                        // Only the module and the class that implements inner have source statements.
                        if (!type.name().equals(main) && type.methodsByName("fn$inner").isEmpty()) continue;
                        if (!type.availableStrata().contains("Sprig")
                                || !type.sourceNames("Sprig").equals(List.of(file))
                                || !type.sourcePaths("Sprig").equals(List.of(file))
                                || !type.sourceNames("Java").getFirst().endsWith(".java")
                                || type.sourceDebugExtension().contains(System.getProperty("user.dir"))) {
                            throw new AssertionError(type.name() + " strata " + type.availableStrata());
                        }
                        for (int line : List.of(6, 3)) {
                            for (var location : type.locationsOfLine("Sprig", file, line)) {
                                vm.eventRequestManager().createBreakpointRequest(location).enable();
                            }
                        }
                    } else if (event instanceof BreakpointEvent breakpoint) {
                        var where = breakpoint.location();
                        if (!where.sourceName("Sprig").equals(file)
                                || where.lineNumber("Java") == where.lineNumber("Sprig")) {
                            throw new AssertionError(where);
                        }
                        reached.add(where.lineNumber("Sprig"));
                    } else if (event instanceof VMDeathEvent || event instanceof VMDisconnectEvent) {
                        if (!reached.equals(List.of(6, 3))) throw new AssertionError("Hit " + reached);
                        System.out.println("Sprig breakpoints hit " + reached);
                        return;
                    }
                }
                events.resume();
            }
        } finally {
            vm.process().destroyForcibly();
        }
    }
}
