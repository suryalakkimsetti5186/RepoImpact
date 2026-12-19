package com.repoimpact.tia;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TestDiscoveryTest {

    private static Map<String, DiscoveredTest> discover(TiaFixture f) throws IOException {
        return TestDiscovery.discover(f.dir).tests().stream()
                .collect(Collectors.toMap(DiscoveredTest::testId, t -> t));
    }

    @Test
    void junit5TestIsDescribedFully() throws IOException {
        try (TiaFixture f = new TiaFixture()) {
            f.write("src/test/java/com/example/service/UserServiceTest.java", """
                    package com.example.service;

                    import org.junit.jupiter.api.BeforeEach;
                    import org.junit.jupiter.api.Test;

                    class UserServiceTest {
                        @BeforeEach
                        void setUp() {
                        }

                        @Test
                        void shouldCreateUser() {
                        }
                    }
                    """);
            Map<String, DiscoveredTest> tests = discover(f);

            assertEquals(Set.of("com.example.service.UserServiceTest#shouldCreateUser()"), tests.keySet());
            DiscoveredTest t = tests.values().iterator().next();
            assertEquals("com.example.service.UserServiceTest", t.className());
            assertEquals("shouldCreateUser", t.methodName());
            assertEquals(TestFramework.JUNIT5, t.framework());
            assertEquals("src/test/java/com/example/service/UserServiceTest.java", t.file());
            assertEquals("com.example.service", t.packageName());
            assertEquals(List.of("Test"), t.annotations());
            assertEquals(TestKind.STANDARD, t.kind());
            assertFalse(t.disabled());
            assertNull(t.inheritedFrom());
        }
    }

    @Test
    void junit4TestIsRecognisedByItsImport() throws IOException {
        try (TiaFixture f = new TiaFixture()) {
            f.write("src/test/java/a/OldStyleTest.java", """
                    package a;

                    import org.junit.Before;
                    import org.junit.Test;

                    public class OldStyleTest {
                        @Before public void init() {}
                        @Test public void works() {}
                    }
                    """);
            Map<String, DiscoveredTest> tests = discover(f);
            assertEquals(TestFramework.JUNIT4, tests.get("a.OldStyleTest#works()").framework());
            assertEquals(1, tests.size(), "the @Before method is not a test");
        }
    }

    @Test
    void wildcardAndQualifiedAnnotationsAreResolved() throws IOException {
        try (TiaFixture f = new TiaFixture()) {
            f.write("src/test/java/a/WildTest.java", """
                    package a;
                    import org.junit.jupiter.api.*;
                    class WildTest { @Test void one() {} }
                    """);
            f.write("src/test/java/a/QualifiedTest.java", """
                    package a;
                    public class QualifiedTest { @org.junit.Test public void two() {} }
                    """);
            Map<String, DiscoveredTest> tests = discover(f);
            assertEquals(TestFramework.JUNIT5, tests.get("a.WildTest#one()").framework());
            assertEquals(TestFramework.JUNIT4, tests.get("a.QualifiedTest#two()").framework());
        }
    }

    @Test
    void aClassNamedTestWithoutTestAnnotationsIsNotATestClass() throws IOException {
        try (TiaFixture f = new TiaFixture()) {
            f.write("src/test/java/a/FakeTest.java", """
                    package a;
                    class FakeTest {
                        void shouldLookLikeATest() {}
                        public static void main(String[] args) {}
                    }
                    """);
            f.write("src/main/java/a/Thing.java", "package a;\nclass Thing {\n    void test() {}\n}\n");
            assertTrue(discover(f).isEmpty());
        }
    }

    @Test
    void annotationsThatCannotBeResolvedToJUnitDoNotCount() throws IOException {
        try (TiaFixture f = new TiaFixture()) {
            f.write("src/test/java/a/NoImportTest.java", """
                    package a;
                    class NoImportTest { @Test void looksLikeATest() {} }
                    """);
            f.write("src/test/java/a/OtherTest.java", """
                    package a;
                    import com.acme.Test;
                    class OtherTest { @Test void notJunit() {} }
                    """);
            assertTrue(discover(f).isEmpty());
        }
    }

    @Test
    void testNgIsSkippedWithAWarning() throws IOException {
        try (TiaFixture f = new TiaFixture()) {
            f.write("src/test/java/a/NgTest.java", """
                    package a;
                    import org.testng.annotations.Test;
                    public class NgTest { @Test public void ng() {} }
                    """);
            TestDiscovery.Result r = TestDiscovery.discover(f.dir);
            assertTrue(r.tests().isEmpty());
            assertTrue(r.warnings().stream().anyMatch(w -> w.contains("TestNG")), r.warnings().toString());
        }
    }

    @Test
    void privateAndStaticMethodsAreNotRunByJUnit() throws IOException {
        try (TiaFixture f = new TiaFixture()) {
            f.write("src/test/java/a/ModifiersTest.java", """
                    package a;
                    import org.junit.jupiter.api.Test;
                    class ModifiersTest {
                        @Test private void hidden() {}
                        @Test static void shared() {}
                        @Test void ok() {}
                    }
                    """);
            assertEquals(Set.of("a.ModifiersTest#ok()"), discover(f).keySet());
        }
    }

    @Test
    void parameterizedRepeatedAndDynamicTestsAreRecognised() throws IOException {
        try (TiaFixture f = new TiaFixture()) {
            f.write("src/test/java/a/KindsTest.java", """
                    package a;
                    import org.junit.jupiter.api.RepeatedTest;
                    import org.junit.jupiter.api.TestFactory;
                    import org.junit.jupiter.params.ParameterizedTest;
                    import org.junit.jupiter.params.provider.ValueSource;
                    class KindsTest {
                        @ParameterizedTest @ValueSource(ints = {1, 2}) void param(int n) {}
                        @RepeatedTest(3) void repeated() {}
                        @TestFactory Object dynamic() { return null; }
                    }
                    """);
            f.write("src/test/java/a/LegacyParamTest.java", """
                    package a;
                    import org.junit.Test;
                    import org.junit.runner.RunWith;
                    import org.junit.runners.Parameterized;
                    @RunWith(Parameterized.class)
                    public class LegacyParamTest { @Test public void each() {} }
                    """);
            Map<String, DiscoveredTest> tests = discover(f);
            assertEquals(TestKind.PARAMETERIZED, tests.get("a.KindsTest#param(int)").kind());
            assertEquals(TestKind.REPEATED, tests.get("a.KindsTest#repeated()").kind());
            assertEquals(TestKind.DYNAMIC, tests.get("a.KindsTest#dynamic()").kind());
            assertEquals(TestKind.PARAMETERIZED, tests.get("a.LegacyParamTest#each()").kind());
        }
    }

    @Test
    void nestedClassTestsAreDiscoveredUnderTheirOwnClass() throws IOException {
        try (TiaFixture f = new TiaFixture()) {
            f.write("src/test/java/a/OuterTest.java", """
                    package a;
                    import org.junit.jupiter.api.Nested;
                    import org.junit.jupiter.api.Test;
                    class OuterTest {
                        @Test void outer() {}
                        @Nested class WhenEmpty {
                            @Test void inner() {}
                        }
                    }
                    """);
            Map<String, DiscoveredTest> tests = discover(f);
            assertEquals(Set.of("a.OuterTest#outer()", "a.OuterTest.WhenEmpty#inner()"), tests.keySet());
        }
    }

    @Test
    void inheritedTestsAppearOncePerConcreteSubclass() throws IOException {
        try (TiaFixture f = new TiaFixture()) {
            f.write("src/test/java/a/AbstractCodecTest.java", """
                    package a;
                    import org.junit.jupiter.api.Test;
                    abstract class AbstractCodecTest {
                        abstract Object create();
                        @Test void roundTrips() {}
                        @Test void rejectsNull() {}
                    }
                    """);
            f.write("src/test/java/a/HexCodecTest.java", """
                    package a;
                    class HexCodecTest extends AbstractCodecTest {
                        Object create() { return null; }
                    }
                    """);
            f.write("src/test/java/a/Base64CodecTest.java", """
                    package a;
                    import org.junit.jupiter.api.Test;
                    class Base64CodecTest extends AbstractCodecTest {
                        Object create() { return null; }
                        @Override void rejectsNull() {}
                        @Test void padding() {}
                    }
                    """);
            Map<String, DiscoveredTest> tests = discover(f);

            assertEquals(Set.of("a.HexCodecTest#roundTrips()", "a.HexCodecTest#rejectsNull()",
                    "a.Base64CodecTest#roundTrips()", "a.Base64CodecTest#padding()"), tests.keySet(),
                    "the abstract class is not run, and an override without @Test is not a test");
            DiscoveredTest inherited = tests.get("a.HexCodecTest#roundTrips()");
            assertEquals("a.AbstractCodecTest", inherited.inheritedFrom());
            assertEquals("a.AbstractCodecTest#roundTrips()", inherited.nodeId());
            assertNull(tests.get("a.Base64CodecTest#padding()").inheritedFrom());
        }
    }

    @Test
    void disabledTestsAreFlagged() throws IOException {
        try (TiaFixture f = new TiaFixture()) {
            f.write("src/test/java/a/SkippedTest.java", """
                    package a;
                    import org.junit.jupiter.api.Disabled;
                    import org.junit.jupiter.api.Test;
                    class SkippedTest {
                        @Disabled @Test void off() {}
                        @Test void on() {}
                    }
                    """);
            f.write("src/test/java/a/IgnoredTest.java", """
                    package a;
                    import org.junit.Ignore;
                    import org.junit.Test;
                    @Ignore
                    public class IgnoredTest { @Test public void any() {} }
                    """);
            Map<String, DiscoveredTest> tests = discover(f);
            assertTrue(tests.get("a.SkippedTest#off()").disabled());
            assertFalse(tests.get("a.SkippedTest#on()").disabled());
            assertTrue(tests.get("a.IgnoredTest#any()").disabled());
        }
    }

    @Test
    void lifecycleMethodsAndFixturesAreRecordedForTheMapper() throws IOException {
        try (TiaFixture f = new TiaFixture()) {
            f.write("src/test/java/a/FixtureTest.java", """
                    package a;
                    import org.junit.jupiter.api.*;
                    class FixtureTest {
                        private final Object shared = new Object();
                        @BeforeAll static void once() {}
                        @BeforeEach void each() {}
                        @AfterEach void cleanup() {}
                        @AfterAll static void last() {}
                        @Test void t() {}
                    }
                    """);
            TestDiscovery.Result r = TestDiscovery.discover(f.dir);
            TestClassInfo c = r.classes().get("a.FixtureTest");
            assertNotNull(c);
            Map<String, LifecycleKind> life = c.methods().stream().filter(m -> m.lifecycle() != null)
                    .collect(Collectors.toMap(m -> m.name(), m -> m.lifecycle()));
            assertEquals(Map.of("once", LifecycleKind.BEFORE_ALL, "each", LifecycleKind.BEFORE_EACH,
                    "cleanup", LifecycleKind.AFTER_EACH, "last", LifecycleKind.AFTER_ALL), life);
            assertEquals(1, c.initializerIds().size());
            assertEquals(1, r.tests().size(), "lifecycle methods are not tests");
            assertTrue(r.testFiles().contains("src/test/java/a/FixtureTest.java"));
        }
    }

    @Test
    void testsOutsideTheStandardFolderAreFoundWhenTheyCarryAnnotations() throws IOException {
        try (TiaFixture f = new TiaFixture()) {
            f.write("checks/a/OddlyPlacedTest.java", """
                    package a;
                    import org.junit.jupiter.api.Test;
                    class OddlyPlacedTest { @Test void found() {} }
                    """);
            TestDiscovery.Result r = TestDiscovery.discover(f.dir);
            assertEquals(1, r.tests().size());
            assertTrue(r.testFiles().contains("checks/a/OddlyPlacedTest.java"));
        }
    }

    @Test
    void reflectiveLookupsByNameAreRecorded() throws IOException {
        try (TiaFixture f = new TiaFixture()) {
            f.write("src/test/java/a/ReflectTest.java", """
                    package a;
                    import org.junit.jupiter.api.Test;
                    class ReflectTest {
                        @Test void viaReflection() throws Exception {
                            Thing.class.getDeclaredMethod("secret");
                        }
                    }
                    """);
            TestDiscovery.Result r = TestDiscovery.discover(f.dir);
            assertEquals(List.of(new ReflectiveRef("Thing", "secret")), r.reflection().get("a.ReflectTest#viaReflection()"));
        }
    }
}
