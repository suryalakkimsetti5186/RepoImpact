package tiarun;

import java.lang.annotation.Annotation;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** Runs one test method the way JUnit would (fixtures included), so a tracer can see what it executes. */
public final class TestRun {
    private static final Set<String> BEFORE = Set.of("Before", "BeforeEach");
    private static final Set<String> AFTER = Set.of("After", "AfterEach");
    private static final Set<String> BEFORE_ALL = Set.of("BeforeClass", "BeforeAll");
    private static final Set<String> AFTER_ALL = Set.of("AfterClass", "AfterAll");

    public static void main(String[] args) throws Exception {
        Class<?> cls = load(args[0]);
        String name = args[1];
        List<Class<?>> chain = new ArrayList<>();
        for (Class<?> c = cls; c != null; c = c.getEnclosingClass()) {
            chain.add(0, c);
        }
        for (Class<?> c : chain) {
            for (Method m : lifecycle(c, BEFORE_ALL)) {
                m.invoke(null);
            }
        }
        Object[] instances = new Object[chain.size()];
        Object outer = null;
        for (int i = 0; i < chain.size(); i++) {
            Class<?> c = chain.get(i);
            Constructor<?> k = outer == null ? c.getDeclaredConstructor() : c.getDeclaredConstructor(outer.getClass());
            k.setAccessible(true);
            outer = outer == null ? k.newInstance() : k.newInstance(outer);
            instances[i] = outer;
        }
        for (int i = 0; i < chain.size(); i++) {
            for (Method m : lifecycle(chain.get(i), BEFORE)) {
                m.invoke(instances[i]);
            }
        }
        Method test = find(cls, name);
        Object self = instances[instances.length - 1];
        try {
            test.setAccessible(true);
            if (test.getParameterCount() == 0) {
                test.invoke(self);
            } else {
                test.invoke(self, "p");
            }
        } finally {
            for (int i = chain.size() - 1; i >= 0; i--) {
                for (Method m : lifecycle(chain.get(i), AFTER)) {
                    m.invoke(instances[i]);
                }
            }
            for (int i = chain.size() - 1; i >= 0; i--) {
                for (Method m : lifecycle(chain.get(i), AFTER_ALL)) {
                    m.invoke(null);
                }
            }
        }
    }

    private static Class<?> load(String name) throws ClassNotFoundException {
        String n = name;
        while (true) {
            try {
                return Class.forName(n);
            } catch (ClassNotFoundException e) {
                int dot = n.lastIndexOf('.');
                if (dot < 0) {
                    throw e;
                }
                n = n.substring(0, dot) + "$" + n.substring(dot + 1);
            }
        }
    }

    private static Method find(Class<?> cls, String name) {
        for (Class<?> c = cls; c != null; c = c.getSuperclass()) {
            for (Method m : c.getDeclaredMethods()) {
                if (m.getName().equals(name) && !Modifier.isStatic(m.getModifiers())) {
                    return m;
                }
            }
        }
        throw new IllegalArgumentException("no method " + name + " in " + cls);
    }

    /** Superclass fixtures first, as JUnit does for before-methods; overridden ones are run once. */
    private static List<Method> lifecycle(Class<?> cls, Set<String> kinds) {
        List<Class<?>> hierarchy = new ArrayList<>();
        for (Class<?> c = cls; c != null && c != Object.class; c = c.getSuperclass()) {
            hierarchy.add(0, c);
        }
        boolean reverse = kinds == AFTER || kinds == AFTER_ALL;
        List<Method> out = new ArrayList<>();
        for (Class<?> c : hierarchy) {
            for (Method m : c.getDeclaredMethods()) {
                for (Annotation a : m.getAnnotations()) {
                    if (kinds.contains(a.annotationType().getSimpleName())) {
                        m.setAccessible(true);
                        out.add(m);
                    }
                }
            }
        }
        if (reverse) {
            java.util.Collections.reverse(out);
        }
        return out;
    }
}
