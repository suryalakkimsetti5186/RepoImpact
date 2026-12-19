package com.repoimpact.tia.eval;

import com.sun.jdi.Bootstrap;
import com.sun.jdi.Method;
import com.sun.jdi.VirtualMachine;
import com.sun.jdi.connect.Connector;
import com.sun.jdi.connect.LaunchingConnector;
import com.sun.jdi.event.Event;
import com.sun.jdi.event.EventSet;
import com.sun.jdi.event.MethodEntryEvent;
import com.sun.jdi.event.VMDeathEvent;
import com.sun.jdi.event.VMDisconnectEvent;
import com.sun.jdi.request.MethodEntryRequest;

import java.io.InputStream;
import java.nio.file.Path;
import java.util.Collection;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Ground truth by execution: runs one test in a child JVM under the Java Debug Interface and records every
 * production method that is entered. Nothing here looks at RepoImpact's analysis.
 */
final class TestTracer {

    private TestTracer() {
    }

    /** Result of one traced run. {@code error} is null when the test body completed. */
    record Trace(Set<String> methods, String error) {
    }

    static Trace trace(Path classes, Collection<String> productionClasses, String testClass, String testMethod)
            throws Exception {
        LaunchingConnector connector = Bootstrap.virtualMachineManager().defaultConnector();
        Map<String, Connector.Argument> args = connector.defaultArguments();
        args.get("main").setValue("tiarun.TestRun " + testClass + " " + testMethod);
        args.get("options").setValue("-cp " + classes.toAbsolutePath() + " -Xshare:auto");
        args.get("suspend").setValue("true");
        VirtualMachine vm = connector.launch(args);
        StringBuilder output = new StringBuilder();
        Process process = vm.process();
        Thread outThread = drain(process.getInputStream(), output);
        Thread errThread = drain(process.getErrorStream(), output);

        // filters inside one request are ANDed, so every class pattern gets its own request
        for (String name : productionClasses) {
            for (String pattern : new String[]{name, name + "$*"}) {
                MethodEntryRequest request = vm.eventRequestManager().createMethodEntryRequest();
                request.addClassFilter(pattern);
                request.setSuspendPolicy(MethodEntryRequest.SUSPEND_EVENT_THREAD);
                request.enable();
            }
        }

        Set<String> seen = new TreeSet<>();
        vm.resume();
        boolean running = true;
        while (running) {
            EventSet events;
            try {
                events = vm.eventQueue().remove();
            } catch (com.sun.jdi.VMDisconnectedException gone) {
                break;
            }
            for (Event event : events) {
                if (System.getProperty("tia.debug") != null) { System.err.println("EV " + event); }
                if (event instanceof MethodEntryEvent entry) {
                    try {
                        String id = idOf(entry.method());
                        if (id != null) {
                            seen.add(id);
                        }
                    } catch (com.sun.jdi.VMDisconnectedException gone) {
                        running = false;
                    }
                } else if (event instanceof VMDeathEvent || event instanceof VMDisconnectEvent) {
                    running = false;
                }
            }
            if (running) {
                try {
                    events.resume();
                } catch (com.sun.jdi.VMDisconnectedException gone) {
                    running = false;
                }
            }
        }
        process.waitFor(10, java.util.concurrent.TimeUnit.SECONDS);
        outThread.join(2000);
        errThread.join(2000);
        String text = output.toString();
        if (System.getProperty("tia.debug") != null) { System.err.println("CHILD: " + text + " seen=" + seen); }
        return new Trace(seen, text.contains("Exception") ? text.strip() : null);
    }

    /** {@code pkg.Class#name(erased.params)}, the same shape RepoImpact uses; null for synthetic methods. */
    static String idOf(Method m) {
        if (m.isSynthetic() || m.isBridge() || m.name().equals("<clinit>") || m.name().startsWith("lambda$")) {
            return null;
        }
        String cls = m.declaringType().name().replace('$', '.');
        return cls + "#" + m.name() + "(" + String.join(",", m.argumentTypeNames()) + ")";
    }

    private static Thread drain(InputStream in, StringBuilder into) {
        Thread t = new Thread(() -> {
            try {
                byte[] buf = new byte[4096];
                int n;
                while ((n = in.read(buf)) > 0) {
                    synchronized (into) {
                        into.append(new String(buf, 0, n));
                    }
                }
            } catch (java.io.IOException ignored) {
                // the child is gone
            }
        }, "tracer-drain");
        t.setDaemon(true);
        t.start();
        return t;
    }
}
