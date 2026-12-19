package com.repoimpact.tia;

import com.repoimpact.git.ChangeType;
import com.repoimpact.impact.ImpactedMethod;
import com.repoimpact.model.Confidence;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static com.repoimpact.tia.TiaFixture.byTest;
import static com.repoimpact.tia.TiaFixture.changed;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Test impact on real source trees: the analyzer builds the graph, discovery finds the tests. */
class TestImpactEngineTest {

    private static final String SAVE = "shop.PaymentRepository#save(java.lang.String)";
    private static final String DELETE = "shop.PaymentRepository#delete(java.lang.String)";

    private static TiaFixture shop() throws IOException {
        TiaFixture f = new TiaFixture();
        f.write("src/main/java/shop/PaymentRepository.java", """
                package shop;
                public class PaymentRepository {
                    public void save(String id) {
                    }
                    public void delete(String id) {
                    }
                }
                """);
        f.write("src/main/java/shop/PaymentService.java", """
                package shop;
                public class PaymentService {
                    private final PaymentRepository repo = new PaymentRepository();
                    public void processPayment(String id) {
                        repo.save(id);
                    }
                    public void refund(String id) {
                        repo.delete(id);
                    }
                }
                """);
        f.write("src/main/java/shop/OrderService.java", """
                package shop;
                public class OrderService {
                    private final PaymentService payments = new PaymentService();
                    public void createOrder(String id) {
                        payments.processPayment(id);
                    }
                    public String describe() {
                        return "order";
                    }
                }
                """);
        f.write("src/main/java/shop/Unrelated.java", """
                package shop;
                public class Unrelated {
                    public int noop() {
                        return 1;
                    }
                }
                """);
        f.write("src/test/java/shop/PaymentServiceTest.java", """
                package shop;
                import org.junit.jupiter.api.Test;
                class PaymentServiceTest {
                    private final PaymentService svc = new PaymentService();
                    @Test void processPayment() {
                        svc.processPayment("1");
                    }
                    @Test void refund() {
                        svc.refund("1");
                    }
                }
                """);
        f.write("src/test/java/shop/OrderServiceTest.java", """
                package shop;
                import org.junit.jupiter.api.Test;
                class OrderServiceTest {
                    @Test void createOrder() {
                        new OrderService().createOrder("1");
                    }
                    @Test void describes() {
                        new OrderService().describe();
                    }
                }
                """);
        f.write("src/test/java/shop/UnrelatedTest.java", """
                package shop;
                import org.junit.jupiter.api.Test;
                class UnrelatedTest {
                    @Test void noop() {
                        new Unrelated().noop();
                    }
                }
                """);
        return f;
    }

    private static Set<String> ids(TestImpactReport r, Recommendation rec) {
        return r.impacts().stream().filter(i -> i.recommendation() == rec).map(TestImpact::testId)
                .collect(Collectors.toSet());
    }

    @Test
    void directAndTransitiveCallsAreSelectedWithHighConfidence() throws IOException {
        try (TiaFixture f = shop()) {
            TestImpactReport r = f.analyze(changed(ChangeType.MODIFIED, SAVE));
            Map<String, TestImpact> impact = byTest(r);

            TestImpact direct = impact.get("shop.PaymentServiceTest#processPayment()");
            assertEquals(Recommendation.SELECTED, direct.recommendation());
            assertEquals(TestConfidence.HIGH, direct.confidence());
            assertEquals(ImpactType.DIRECT, direct.impactType());
            assertEquals(List.of("shop.PaymentServiceTest#processPayment()", "shop.PaymentService#processPayment(java.lang.String)",
                    SAVE), direct.path());

            TestImpact indirect = impact.get("shop.OrderServiceTest#createOrder()");
            assertEquals(Recommendation.SELECTED, indirect.recommendation());
            assertEquals(TestConfidence.HIGH, indirect.confidence());
            assertEquals(ImpactType.INDIRECT, indirect.impactType());
            assertEquals(3, indirect.distance(), "test -> createOrder -> processPayment -> save");
            assertEquals(4, indirect.path().size());
            assertTrue(indirect.reason().contains("CONFIRMED"), indirect.reason());
        }
    }

    @Test
    void testsThatDoNotReachTheChangeAreNotSelected() throws IOException {
        try (TiaFixture f = shop()) {
            TestImpactReport r = f.analyze(changed(ChangeType.MODIFIED, SAVE));
            assertEquals(Set.of("shop.PaymentServiceTest#processPayment()", "shop.OrderServiceTest#createOrder()"),
                    ids(r, Recommendation.SELECTED));
            assertFalse(byTest(r).containsKey("shop.UnrelatedTest#noop()"));
        }
    }

    @Test
    void namingSimilarityAloneIsOnlyAnAdditionalCandidate() throws IOException {
        try (TiaFixture f = shop()) {
            TestImpactReport r = f.analyze(changed(ChangeType.MODIFIED, SAVE));
            Map<String, TestImpact> impact = byTest(r);

            // PaymentServiceTest#refund calls only refund() -> delete(); it never reaches save().
            TestImpact naming = impact.get("shop.PaymentServiceTest#refund()");
            assertNotNull(naming);
            assertEquals(Recommendation.OPTIONAL, naming.recommendation());
            assertEquals(TestConfidence.LOW, naming.confidence());
            assertEquals(ImpactType.CANDIDATE, naming.impactType());
            assertTrue(naming.reason().startsWith("Naming convention only"), naming.reason());
            assertEquals(Set.of("shop.PaymentServiceTest#refund()", "shop.OrderServiceTest#describes()"),
                    ids(r, Recommendation.OPTIONAL));
        }
    }

    @Test
    void selectiveModeSkipsCandidatesAndConservativeModeKeepsThem() throws IOException {
        try (TiaFixture f = shop()) {
            TestImpactReport r = f.analyze(changed(ChangeType.MODIFIED, SAVE));
            Set<String> selective = TestSelector.select(r.impacts(), SelectionMode.SELECTIVE).stream()
                    .map(TestImpact::testId).collect(Collectors.toSet());
            Set<String> conservative = TestSelector.select(r.impacts(), SelectionMode.CONSERVATIVE).stream()
                    .map(TestImpact::testId).collect(Collectors.toSet());

            assertEquals(2, selective.size());
            assertEquals(4, conservative.size());
            assertTrue(conservative.containsAll(selective));
            assertFalse(conservative.contains("shop.UnrelatedTest#noop()"));
        }
    }

    @Test
    void oneProductionMethodCoveredByManyTestsAndOneTestCoveringManyMethods() throws IOException {
        try (TiaFixture f = shop()) {
            f.write("src/test/java/shop/PaymentFlowTest.java", """
                    package shop;
                    import org.junit.jupiter.api.Test;
                    class PaymentFlowTest {
                        @Test void wholeFlow() {
                            PaymentService s = new PaymentService();
                            s.processPayment("1");
                            s.refund("1");
                        }
                    }
                    """);
            // many tests, one method
            TestImpactReport saveOnly = f.analyze(changed(ChangeType.MODIFIED, SAVE));
            assertTrue(ids(saveOnly, Recommendation.SELECTED).containsAll(Set.of(
                    "shop.PaymentServiceTest#processPayment()", "shop.OrderServiceTest#createOrder()", "shop.PaymentFlowTest#wholeFlow()")));
            // one test, many methods: changing either makes it affected
            assertTrue(ids(f.analyze(changed(ChangeType.MODIFIED, DELETE)), Recommendation.SELECTED)
                    .contains("shop.PaymentFlowTest#wholeFlow()"));
            assertTrue(ids(saveOnly, Recommendation.SELECTED).contains("shop.PaymentFlowTest#wholeFlow()"));
        }
    }

    @Test
    void changedProductionMethodWithoutAnyTestSelectsNothing() throws IOException {
        try (TiaFixture f = shop()) {
            f.write("src/main/java/shop/Orphan.java", "package shop;\npublic class Orphan {\n    public void alone() {\n    }\n}\n");
            TestImpactReport r = f.analyze(changed(ChangeType.MODIFIED, "shop.Orphan#alone()"));
            assertTrue(r.impacts().stream().noneMatch(i -> i.recommendation() != Recommendation.UNMAPPED), r.impacts().toString());
            assertEquals(0, r.summary().selected());
            assertEquals(1.0, r.summary().reductionSelective(), 0.0);
        }
    }

    @Test
    void helperMethodsOfTheTestClassCarryTheCall() throws IOException {
        try (TiaFixture f = shop()) {
            f.write("src/test/java/shop/HelperTest.java", """
                    package shop;
                    import org.junit.jupiter.api.Test;
                    class HelperTest {
                        private void arrange() {
                            new PaymentRepository().save("1");
                        }
                        @Test void usesHelper() {
                            arrange();
                        }
                        @Test void doesNot() {
                        }
                    }
                    """);
            TestImpactReport r = f.analyze(changed(ChangeType.MODIFIED, SAVE));
            TestImpact i = byTest(r).get("shop.HelperTest#usesHelper()");
            assertEquals(Recommendation.SELECTED, i.recommendation());
            assertEquals(ImpactType.DIRECT, i.impactType());
            assertTrue(i.reason().contains("helper"), i.reason());
            assertEquals(Recommendation.UNMAPPED, byTest(r).get("shop.HelperTest#doesNot()").recommendation(),
                    "it calls nothing, so nothing can be said about it");
        }
    }

    @Test
    void setupMethodsFieldInitializersAndConstructorsRunForEveryTest() throws IOException {
        try (TiaFixture f = new TiaFixture()) {
            f.write("src/main/java/p/Clock.java", "package p;\npublic class Clock {\n    public static long now() {\n        return 1;\n    }\n}\n");
            f.write("src/main/java/p/Db.java", "package p;\npublic class Db {\n    public static void reset() {\n    }\n}\n");
            f.write("src/test/java/p/SetupTest.java", """
                    package p;
                    import org.junit.jupiter.api.BeforeEach;
                    import org.junit.jupiter.api.Test;
                    class SetupTest {
                        private final long created = Clock.now();
                        @BeforeEach void setUp() {
                            Db.reset();
                        }
                        @Test void first() {
                        }
                        @Test void second() {
                        }
                    }
                    """);
            TestImpactReport viaSetup = f.analyze(changed(ChangeType.MODIFIED, "p.Db#reset()"));
            assertEquals(Set.of("p.SetupTest#first()", "p.SetupTest#second()"), ids(viaSetup, Recommendation.SELECTED));
            assertTrue(byTest(viaSetup).get("p.SetupTest#first()").reason().contains("setup code"));

            TestImpactReport viaField = f.analyze(changed(ChangeType.MODIFIED, "p.Clock#now()"));
            assertEquals(Set.of("p.SetupTest#first()", "p.SetupTest#second()"), ids(viaField, Recommendation.SELECTED));
        }
    }

    @Test
    void nestedTestsRunTheEnclosingClassSetup() throws IOException {
        try (TiaFixture f = new TiaFixture()) {
            f.write("src/main/java/p/Db.java", "package p;\npublic class Db {\n    public static void reset() {\n    }\n}\n");
            f.write("src/test/java/p/OuterTest.java", """
                    package p;
                    import org.junit.jupiter.api.BeforeEach;
                    import org.junit.jupiter.api.Nested;
                    import org.junit.jupiter.api.Test;
                    class OuterTest {
                        @BeforeEach void setUp() {
                            Db.reset();
                        }
                        @Nested class WhenEmpty {
                            @Test void inner() {
                            }
                        }
                    }
                    """);
            TestImpactReport r = f.analyze(changed(ChangeType.MODIFIED, "p.Db#reset()"));
            assertEquals(Set.of("p.OuterTest.WhenEmpty#inner()"), ids(r, Recommendation.SELECTED));
        }
    }

    @Test
    void inheritedTestsFollowTheConcreteClassOverrides() throws IOException {
        try (TiaFixture f = new TiaFixture()) {
            f.write("src/main/java/p/Factory.java", """
                    package p;
                    public class Factory {
                        public static Object memory() { return "m"; }
                        public static Object disk() { return "d"; }
                    }
                    """);
            f.write("src/test/java/p/AbstractStoreTest.java", """
                    package p;
                    import org.junit.jupiter.api.Test;
                    abstract class AbstractStoreTest {
                        abstract Object create();
                        @Test void stores() {
                            create();
                        }
                    }
                    """);
            f.write("src/test/java/p/MemoryStoreTest.java", "package p;\nclass MemoryStoreTest extends AbstractStoreTest {\n    Object create() {\n        return Factory.memory();\n    }\n}\n");
            f.write("src/test/java/p/DiskStoreTest.java", "package p;\nclass DiskStoreTest extends AbstractStoreTest {\n    Object create() {\n        return Factory.disk();\n    }\n}\n");

            TestImpactReport r = f.analyze(changed(ChangeType.MODIFIED, "p.Factory#memory()"));

            assertEquals(Set.of("p.MemoryStoreTest#stores()"), ids(r, Recommendation.SELECTED),
                    "the sibling subclass's own factory must not pull in its tests");
            assertEquals(TestConfidence.HIGH, byTest(r).get("p.MemoryStoreTest#stores()").confidence());
        }
    }

    @Test
    void anInheritedTestMethodThatChangedAffectsEverySubclass() throws IOException {
        try (TiaFixture f = new TiaFixture()) {
            f.write("src/test/java/p/AbstractStoreTest.java", """
                    package p;
                    import org.junit.jupiter.api.Test;
                    abstract class AbstractStoreTest {
                        @Test void stores() {
                        }
                    }
                    """);
            f.write("src/test/java/p/OneTest.java", "package p;\nclass OneTest extends AbstractStoreTest {\n}\n");
            f.write("src/test/java/p/TwoTest.java", "package p;\nclass TwoTest extends AbstractStoreTest {\n}\n");
            TestImpactReport r = f.analyze(changed(ChangeType.MODIFIED, "p.AbstractStoreTest#stores()"));
            assertEquals(Set.of("p.OneTest#stores()", "p.TwoTest#stores()"), ids(r, Recommendation.SELECTED));
            assertTrue(byTest(r).get("p.OneTest#stores()").reason().contains("test method itself"));
        }
    }

    @Test
    void interfaceDispatchGivesMediumConfidence() throws IOException {
        try (TiaFixture f = new TiaFixture()) {
            f.write("src/main/java/p/Shape.java", "package p;\npublic interface Shape {\n    double area();\n}\n");
            f.write("src/main/java/p/Circle.java", "package p;\npublic class Circle implements Shape {\n    public double area() {\n        return 3;\n    }\n}\n");
            f.write("src/test/java/p/ShapeTest.java", """
                    package p;
                    import org.junit.jupiter.api.Test;
                    class ShapeTest {
                        @Test void area() {
                            Shape s = new Circle();
                            s.area();
                        }
                    }
                    """);
            TestImpactReport r = f.analyze(changed(ChangeType.MODIFIED, "p.Circle#area()"));
            TestImpact i = byTest(r).get("p.ShapeTest#area()");
            assertEquals(Recommendation.SELECTED, i.recommendation(), "MEDIUM evidence is recommended");
            assertEquals(TestConfidence.MEDIUM, i.confidence());
            assertTrue(i.reason().contains("INFERRED"), i.reason());
        }
    }

    @Test
    void aTestThatChangedIsSelectedItself() throws IOException {
        try (TiaFixture f = shop()) {
            TestImpactReport r = f.analyze(changed(ChangeType.MODIFIED, "shop.UnrelatedTest#noop()"));
            TestImpact i = byTest(r).get("shop.UnrelatedTest#noop()");
            assertEquals(Recommendation.SELECTED, i.recommendation());
            assertEquals(ImpactType.DIRECT, i.impactType());
            assertEquals(TestConfidence.HIGH, i.confidence());
            assertEquals(0, i.distance());
        }
    }

    @Test
    void aChangedTestHelperAffectsTheTestsThatUseIt() throws IOException {
        try (TiaFixture f = new TiaFixture()) {
            f.write("src/test/java/p/HelperTest.java", """
                    package p;
                    import org.junit.jupiter.api.Test;
                    class HelperTest {
                        private int arrange() {
                            return 1;
                        }
                        @Test void uses() {
                            arrange();
                        }
                        @Test void ignores() {
                        }
                    }
                    """);
            TestImpactReport r = f.analyze(changed(ChangeType.MODIFIED, "p.HelperTest#arrange()"));
            assertEquals(Set.of("p.HelperTest#uses()"), ids(r, Recommendation.SELECTED));
        }
    }

    @Test
    void deletedTestsAreNeitherDiscoveredNorSelected() throws IOException {
        try (TiaFixture f = shop()) {
            TestImpactReport r = f.analyze(changed(ChangeType.DELETED, "shop.RemovedTest#gone()"),
                    changed(ChangeType.MODIFIED, SAVE));
            assertTrue(r.tests().stream().noneMatch(t -> t.testId().startsWith("shop.RemovedTest")));
            assertTrue(byTest(r).keySet().stream().noneMatch(id -> id.startsWith("shop.RemovedTest")));
            assertEquals(2, r.summary().selected());
        }
    }

    @Test
    void callersOfADeletedMethodStartTheSearch() throws IOException {
        try (TiaFixture f = new TiaFixture()) {
            f.write("src/main/java/p/Caller.java", "package p;\npublic class Caller {\n    public void run() {\n    }\n}\n");
            f.write("src/test/java/p/CallerTest.java", """
                    package p;
                    import org.junit.jupiter.api.Test;
                    class CallerTest {
                        @Test void runs() {
                            new Caller().run();
                        }
                    }
                    """);
            ImpactedMethod caller = new ImpactedMethod("p.Caller#run()", "p.Caller", "p/Caller.java",
                    ImpactedMethod.Relationship.DIRECT, 1, Confidence.CONFIRMED,
                    List.of("p.Gone#legacy()", "p.Caller#run()"));
            TestImpactReport r = new TestImpactAnalyzer().analyze(f.dir,
                    List.of(changed(ChangeType.DELETED, "p.Gone#legacy()")), List.of(caller));
            assertEquals(Set.of("p.CallerTest#runs()"), ids(r, Recommendation.SELECTED));
            assertTrue(byTest(r).get("p.CallerTest#runs()").reason().contains("deleted method"));
        }
    }

    @Test
    void reflectionByNameIsAWeakCandidateOnly() throws IOException {
        try (TiaFixture f = new TiaFixture()) {
            f.write("src/main/java/p/Hidden.java", "package p;\npublic class Hidden {\n    private void secret() {\n    }\n}\n");
            f.write("src/test/java/p/ReflectTest.java", """
                    package p;
                    import org.junit.jupiter.api.Test;
                    class ReflectTest {
                        @Test void viaReflection() throws Exception {
                            Hidden.class.getDeclaredMethod("secret");
                        }
                    }
                    """);
            TestImpactReport r = f.analyze(changed(ChangeType.MODIFIED, "p.Hidden#secret()"));
            TestImpact i = byTest(r).get("p.ReflectTest#viaReflection()");
            assertEquals(Recommendation.OPTIONAL, i.recommendation());
            assertEquals(TestConfidence.LOW, i.confidence());
            assertTrue(i.reason().contains("reflection"), i.reason());
            assertTrue(r.dependencies().stream().anyMatch(d -> d.strategy() == MappingStrategy.REFLECTION
                    && d.confidence() == Confidence.UNKNOWN));
        }
    }

    @Test
    void testsThatNeverCallProductionCodeAreUnmapped() throws IOException {
        try (TiaFixture f = shop()) {
            f.write("src/test/java/shop/PureTest.java", """
                    package shop;
                    import org.junit.jupiter.api.Test;
                    class PureTest {
                        @Test void arithmetic() {
                            int x = 1 + 1;
                        }
                    }
                    """);
            TestImpactReport r = f.analyze(changed(ChangeType.MODIFIED, SAVE));
            TestImpact i = byTest(r).get("shop.PureTest#arithmetic()");
            assertEquals(Recommendation.UNMAPPED, i.recommendation());
            assertFalse(TestSelector.select(r.impacts(), SelectionMode.CONSERVATIVE).contains(i));
            assertEquals(1, r.summary().unmapped());
        }
    }

    @Test
    void disabledTestsAreCountedButNeverRecommended() throws IOException {
        try (TiaFixture f = shop()) {
            f.write("src/test/java/shop/SkippedTest.java", """
                    package shop;
                    import org.junit.jupiter.api.Disabled;
                    import org.junit.jupiter.api.Test;
                    class SkippedTest {
                        @Disabled @Test void off() {
                            new PaymentRepository().save("1");
                        }
                    }
                    """);
            TestImpactReport r = f.analyze(changed(ChangeType.MODIFIED, SAVE));
            assertFalse(byTest(r).containsKey("shop.SkippedTest#off()"));
            assertEquals(1, r.summary().disabledTests());
        }
    }

    @Test
    void junit4TestsAreMappedLikeJunit5Tests() throws IOException {
        try (TiaFixture f = shop()) {
            f.write("src/test/java/shop/LegacyRepoTest.java", """
                    package shop;
                    import org.junit.Before;
                    import org.junit.Test;
                    public class LegacyRepoTest {
                        private PaymentRepository repo;
                        @Before public void init() { repo = new PaymentRepository(); }
                        @Test public void saves() { repo.save("1"); }
                    }
                    """);
            TestImpactReport r = f.analyze(changed(ChangeType.MODIFIED, SAVE));
            TestImpact i = byTest(r).get("shop.LegacyRepoTest#saves()");
            assertEquals(Recommendation.SELECTED, i.recommendation());
            assertEquals(TestConfidence.HIGH, i.confidence());
        }
    }

    @Test
    void summaryCountsAreConsistent() throws IOException {
        try (TiaFixture f = shop()) {
            TestImpactReport r = f.analyze(changed(ChangeType.MODIFIED, SAVE));
            TestImpactSummary s = r.summary();
            assertEquals(5, s.totalTests());
            assertEquals(2, s.selected());
            assertEquals(2, s.optional());
            assertEquals(0, s.unmapped());
            assertEquals(1, s.notAffected());
            assertEquals(s.totalTests(), s.selected() + s.optional() + s.unmapped() + s.notAffected());
            assertEquals(0.6, s.reductionSelective(), 1e-9);
            assertEquals(0.2, s.reductionConservative(), 1e-9);
            assertEquals(1, s.changedMethods());
            assertEquals(Integer.valueOf(2), s.byConfidence().get("HIGH"));
            assertTrue(s.analysisMillis() >= 0);
        }
    }

    @Test
    void recomputingGivesTheSameResult() throws IOException {
        try (TiaFixture f = shop()) {
            TestImpactReport a = f.analyze(changed(ChangeType.MODIFIED, SAVE));
            TestImpactReport b = f.analyze(changed(ChangeType.MODIFIED, SAVE));
            assertEquals(a.impacts(), b.impacts());
            assertEquals(a.dependencies(), b.dependencies());
            assertEquals(a.tests(), b.tests());
        }
    }

    @Test
    void dependenciesRecordTheEntryPointIntoProductionCode() throws IOException {
        try (TiaFixture f = shop()) {
            TestImpactReport r = f.analyze(changed(ChangeType.MODIFIED, SAVE));
            TestDependency d = r.dependencies().stream()
                    .filter(x -> x.testId().equals("shop.PaymentServiceTest#processPayment()")
                            && x.productionMethodId().equals("shop.PaymentService#processPayment(java.lang.String)"))
                    .findFirst().orElseThrow();
            assertEquals(Confidence.CONFIRMED, d.confidence());
            assertEquals(MappingStrategy.DIRECT_CALL, d.strategy());
            assertEquals(List.of("shop.PaymentServiceTest#processPayment()", "shop.PaymentService#processPayment(java.lang.String)"),
                    d.callPath());
        }
    }
}
