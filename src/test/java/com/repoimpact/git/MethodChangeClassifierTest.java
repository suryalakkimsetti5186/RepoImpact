package com.repoimpact.git;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Task 4: every method of a changed file is classified as added, deleted, modified, renamed or unchanged. */
class MethodChangeClassifierTest {

    private static final String PRICING_V1 = """
            public class Pricing {
                public double calculateTotal(double price, int quantity) {
                    double subtotal = price * quantity;
                    double tax = subtotal * 0.18;
                    return subtotal + tax;
                }

                public double applyDiscount(double amount) {
                    double rate = 0.1;
                    double saving = amount * rate;
                    return amount - saving;
                }

                public int count() {
                    return 1;
                }
            }
            """;

    private final MethodChangeClassifier classifier = new MethodChangeClassifier();

    private interface Edit {
        void apply(GitFixture repo) throws Exception;
    }

    /** Commits {@code files} (name, content pairs), applies {@code edit}, commits again and classifies. */
    private MethodChangeReport run(String[] files, Edit edit) throws Exception {
        try (GitFixture repo = new GitFixture()) {
            for (int i = 0; i < files.length; i += 2) {
                repo.write(files[i], files[i + 1]);
            }
            String c1 = repo.commit("first");
            edit.apply(repo);
            String c2 = repo.commit("second");
            MethodChangeReport report = classifier.classify(repo.dir, c1, c2);
            for (MethodChange c : report.changes()) {
                assertEquals(c1, c.oldRevision());
                assertEquals(c2, c.newRevision());
            }
            return report;
        }
    }

    private static MethodChange find(MethodChangeReport r, String id) {
        return r.changes().stream().filter(c -> id.equals(c.newId()) || id.equals(c.oldId())).findFirst()
                .orElseThrow(() -> new AssertionError("no change for " + id + " in " + r.changes()));
    }

    private static Map<String, MethodChangeType> types(MethodChangeReport r) {
        return r.changes().stream().collect(Collectors.toMap(MethodChange::currentId, MethodChange::type));
    }

    // ---- the five classifications ----------------------------------------------

    @Test
    void anAddedMethod() throws Exception {
        MethodChangeReport r = run(new String[] {"Pricing.java", PRICING_V1}, repo -> repo.write("Pricing.java",
                PRICING_V1.replace("    public int count()", """
                            public double shipping(double weight) {
                                double base = 5.0;
                                return base + weight * 0.5;
                            }

                            public int count()""")));
        assertEquals(MethodChangeType.ADDED, find(r, "Pricing#shipping(double)").type());
        assertNull(find(r, "Pricing#shipping(double)").oldId());
        assertEquals(MethodChangeType.UNCHANGED, find(r, "Pricing#count()").type());
        assertEquals(MethodChangeType.UNCHANGED, find(r, "Pricing#calculateTotal(double,int)").type());
    }

    @Test
    void aDeletedMethod() throws Exception {
        MethodChangeReport r = run(new String[] {"Pricing.java", PRICING_V1}, repo -> repo.write("Pricing.java", """
                public class Pricing {
                    public double calculateTotal(double price, int quantity) {
                        double subtotal = price * quantity;
                        double tax = subtotal * 0.18;
                        return subtotal + tax;
                    }

                    public int count() {
                        return 1;
                    }
                }
                """));
        MethodChange gone = find(r, "Pricing#applyDiscount(double)");
        assertEquals(MethodChangeType.DELETED, gone.type());
        assertNull(gone.newId());
        assertTrue(gone.startLine() > 0 && gone.endLine() > gone.startLine(), "old line range is kept");
    }

    @Test
    void aMethodWhoseBodyChangedIsModified() throws Exception {
        MethodChangeReport r = run(new String[] {"Pricing.java", PRICING_V1},
                repo -> repo.write("Pricing.java", PRICING_V1.replace("0.18", "0.20")));
        MethodChange c = find(r, "Pricing#calculateTotal(double,int)");
        assertEquals(MethodChangeType.MODIFIED, c.type());
        assertEquals(c.oldId(), c.newId());
        assertTrue(c.similarity() > 0.8 && c.similarity() < 1.0, "similarity " + c.similarity());
        assertEquals(MethodChangeType.UNCHANGED, find(r, "Pricing#applyDiscount(double)").type());
    }

    @Test
    void aRenamedMethodIsDetectedWithItsConfidence() throws Exception {
        MethodChangeReport r = run(new String[] {"Pricing.java", PRICING_V1},
                repo -> repo.write("Pricing.java", PRICING_V1.replace("applyDiscount", "reducePrice")));
        MethodChange c = find(r, "Pricing#reducePrice(double)");
        assertEquals(MethodChangeType.RENAMED, c.type());
        assertEquals("Pricing#applyDiscount(double)", c.oldId());
        assertEquals(RenameConfidence.HIGH, c.renameConfidence());
        assertFalse(c.flags().contains(ChangeFlag.SIGNATURE_CHANGED));
        assertEquals(1, r.changes().stream().filter(x -> x.type() == MethodChangeType.RENAMED).count());
        assertTrue(r.ofType(MethodChangeType.ADDED).isEmpty() && r.ofType(MethodChangeType.DELETED).isEmpty());
    }

    @Test
    void aRenamedAndSlightlyEditedMethodIsStillARenameButWithLessConfidence() throws Exception {
        MethodChangeReport r = run(new String[] {"Pricing.java", PRICING_V1},
                repo -> repo.write("Pricing.java", PRICING_V1.replace("applyDiscount", "reducePrice").replace("0.1;", "0.15;")
                        .replace("amount - saving", "Math.max(0, amount - saving)")));
        MethodChange c = find(r, "Pricing#reducePrice(double)");
        assertEquals(MethodChangeType.RENAMED, c.type());
        assertNotNull(c.renameConfidence());
        assertTrue(c.similarity() < 1.0);
    }

    @Test
    void anUntouchedMethodIsUnchanged() throws Exception {
        MethodChangeReport r = run(new String[] {"Pricing.java", PRICING_V1, "Other.java", "public class Other { void x() { } }"},
                repo -> repo.write("Other.java", "public class Other { void x() { } void y() { } }"));
        assertEquals(Map.of("Other#x()", MethodChangeType.UNCHANGED, "Other#y()", MethodChangeType.ADDED), types(r));
        // Pricing.java did not change, so it is not part of the report
    }

    // ---- the harder cases ---------------------------------------------------------

    @Test
    void aParameterChangeIsAModificationWithAChangedSignature() throws Exception {
        MethodChangeReport r = run(new String[] {"Pricing.java", PRICING_V1}, repo -> repo.write("Pricing.java",
                PRICING_V1.replace("applyDiscount(double amount)", "applyDiscount(double amount, int percent)")));
        MethodChange c = find(r, "Pricing#applyDiscount(double,int)");
        assertEquals(MethodChangeType.MODIFIED, c.type());
        assertEquals("Pricing#applyDiscount(double)", c.oldId());
        assertTrue(c.flags().contains(ChangeFlag.SIGNATURE_CHANGED));
    }

    @Test
    void aReturnTypeChangeIsFlagged() throws Exception {
        MethodChangeReport r = run(new String[] {"Pricing.java", PRICING_V1},
                repo -> repo.write("Pricing.java", PRICING_V1.replace("public int count()", "public long count()")));
        MethodChange c = find(r, "Pricing#count()");
        assertEquals(MethodChangeType.MODIFIED, c.type());
        assertTrue(c.flags().contains(ChangeFlag.RETURN_TYPE_CHANGED));
    }

    @Test
    void aMethodMovedToAnotherClassIsARenameWithAMovedFlag() throws Exception {
        String tools = "public class Tools {\n    public int placeholder() { return 2; }\n}\n";
        MethodChangeReport r = run(new String[] {"Pricing.java", PRICING_V1, "Tools.java", tools}, repo -> {
            repo.write("Pricing.java", PRICING_V1.replace("""
                        public double applyDiscount(double amount) {
                            double rate = 0.1;
                            double saving = amount * rate;
                            return amount - saving;
                        }

                    """, ""));
            repo.write("Tools.java", """
                    public class Tools {
                        public int placeholder() { return 2; }

                        public double applyDiscount(double amount) {
                            double rate = 0.1;
                            double saving = amount * rate;
                            return amount - saving;
                        }
                    }
                    """);
        });
        MethodChange c = find(r, "Tools#applyDiscount(double)");
        assertEquals(MethodChangeType.RENAMED, c.type());
        assertEquals("Pricing#applyDiscount(double)", c.oldId());
        assertTrue(c.flags().contains(ChangeFlag.MOVED_CLASS));
        assertEquals(RenameConfidence.MEDIUM, c.renameConfidence(), "a move without any other evidence is not HIGH");
    }

    @Test
    void aFileRenameKeepsEveryMethodUnchanged() throws Exception {
        MethodChangeReport r = run(new String[] {"Pricing.java", PRICING_V1}, repo -> {
            repo.delete("Pricing.java");
            repo.write("billing/Pricing.java", PRICING_V1); // same class, new folder
        });
        assertEquals(Set.of(MethodChangeType.UNCHANGED), r.changes().stream().map(MethodChange::type).collect(Collectors.toSet()));
        assertTrue(r.changes().stream().allMatch(c -> c.flags().contains(ChangeFlag.FILE_MOVED)));
        assertEquals("billing/Pricing.java", find(r, "Pricing#count()").newFile());
        assertEquals("Pricing.java", find(r, "Pricing#count()").oldFile());
    }

    @Test
    void aClassRenamedWithItsFileIsFoundAsMovedMethods() throws Exception {
        MethodChangeReport r = run(new String[] {"Pricing.java", PRICING_V1}, repo -> {
            repo.delete("Pricing.java");
            repo.write("Billing.java", PRICING_V1.replace("class Pricing", "class Billing"));
        });
        MethodChange c = find(r, "Billing#calculateTotal(double,int)");
        assertEquals(MethodChangeType.RENAMED, c.type());
        assertEquals("Pricing#calculateTotal(double,int)", c.oldId());
        assertTrue(c.flags().contains(ChangeFlag.MOVED_CLASS));
        // the trivial count() carries too little evidence to be called "the same method"
        assertEquals(MethodChangeType.ADDED, find(r, "Billing#count()").type());
        assertEquals(MethodChangeType.DELETED, find(r, "Pricing#count()").type());
    }

    @Test
    void aFormattingOnlyChangeLeavesTheMethodUnchanged() throws Exception {
        MethodChangeReport r = run(new String[] {"Pricing.java", PRICING_V1}, repo -> repo.write("Pricing.java",
                PRICING_V1.replace("double subtotal = price * quantity;", "double   subtotal=price*quantity; // total before tax")));
        MethodChange c = find(r, "Pricing#calculateTotal(double,int)");
        assertEquals(MethodChangeType.UNCHANGED, c.type());
        assertTrue(c.flags().contains(ChangeFlag.FORMATTING_ONLY));
        assertEquals(1.0, c.similarity(), 0.0001);
    }

    @Test
    void onlyTheModifiedOverloadIsModified() throws Exception {
        String v1 = """
                public class Printer {
                    public void print(String text) {
                        String line = text.trim();
                        System.out.println(line);
                    }

                    public void print(int number) {
                        String line = String.valueOf(number);
                        System.out.println(line);
                    }
                }
                """;
        MethodChangeReport r = run(new String[] {"Printer.java", v1},
                repo -> repo.write("Printer.java", v1.replace("text.trim()", "text.strip()")));
        assertEquals(MethodChangeType.MODIFIED, find(r, "Printer#print(java.lang.String)").type());
        assertEquals(MethodChangeType.UNCHANGED, find(r, "Printer#print(int)").type());
    }

    // ---- not inventing renames ----------------------------------------------------

    @Test
    void twoEqualCandidatesAreReportedAsDeletionsAndAdditionNotAGuessedRename() throws Exception {
        String twinBody = """
                        double base = value * 2;
                        double extra = base + 10;
                        return extra * 3;
                """;
        String v1 = "public class Twins {\n    double first(double value) {\n" + twinBody
                + "    }\n\n    double second(double value) {\n" + twinBody + "    }\n}\n";
        String v2 = "public class Twins {\n    double third(double value) {\n" + twinBody + "    }\n}\n";
        MethodChangeReport r = run(new String[] {"Twins.java", v1}, repo -> repo.write("Twins.java", v2));
        assertEquals(Map.of("Twins#first(double)", MethodChangeType.DELETED, "Twins#second(double)", MethodChangeType.DELETED,
                "Twins#third(double)", MethodChangeType.ADDED), types(r));
    }

    @Test
    void unrelatedDeletedAndAddedMethodsAreNotPaired() throws Exception {
        String v2 = PRICING_V1.substring(0, PRICING_V1.indexOf("    public double applyDiscount"))
                + """
                    public String describe(String name) {
                        String upper = name.toUpperCase();
                        return "Product: " + upper + "!";
                    }

                    public int count() {
                        return 1;
                    }
                }
                """;
        MethodChangeReport r = run(new String[] {"Pricing.java", PRICING_V1}, repo -> repo.write("Pricing.java", v2));
        assertEquals(MethodChangeType.DELETED, find(r, "Pricing#applyDiscount(double)").type());
        assertEquals(MethodChangeType.ADDED, find(r, "Pricing#describe(java.lang.String)").type());
    }

    @Test
    void trivialGettersAreNeverCalledRenames() throws Exception {
        String v1 = "public class Bean {\n    int a;\n    int b;\n    int getA() { return a; }\n}\n";
        String v2 = "public class Bean {\n    int a;\n    int b;\n    int getB() { return b; }\n}\n";
        MethodChangeReport r = run(new String[] {"Bean.java", v1}, repo -> repo.write("Bean.java", v2));
        assertEquals(Map.of("Bean#getA()", MethodChangeType.DELETED, "Bean#getB()", MethodChangeType.ADDED), types(r));
    }

    // ---- constructors, files and initializers ----------------------------------------

    @Test
    void constructorsAreClassifiedSeparatelyFromMethods() throws Exception {
        String v1 = """
                public class Account {
                    private double balance;

                    public Account(double opening) {
                        this.balance = opening;
                        this.balance = this.balance + 1;
                        log("opened");
                    }

                    void log(String m) { }
                }
                """;
        String v2 = v1.replace("this.balance + 1", "this.balance + 2");
        MethodChangeReport r = run(new String[] {"Account.java", v1}, repo -> repo.write("Account.java", v2));
        MethodChange c = find(r, "Account#<init>(double)");
        assertEquals(MethodChangeType.MODIFIED, c.type());
        assertTrue(c.flags().contains(ChangeFlag.CONSTRUCTOR));
    }

    @Test
    void aConstructorIsNeverPairedWithAMethod() throws Exception {
        String body = "        double a = value * 2;\n        double b = a + 10;\n        total = b * 3;\n";
        String v1 = "public class Holder {\n    double total;\n    Holder(double value) {\n" + body + "    }\n}\n";
        String v2 = "public class Holder {\n    double total;\n    void compute(double value) {\n" + body + "    }\n}\n";
        MethodChangeReport r = run(new String[] {"Holder.java", v1}, repo -> repo.write("Holder.java", v2));
        assertEquals(Map.of("Holder#<init>(double)", MethodChangeType.DELETED, "Holder#compute(double)", MethodChangeType.ADDED), types(r));
    }

    @Test
    void addedAndDeletedFilesCarryTheirFileFlags() throws Exception {
        MethodChangeReport r = run(new String[] {"Pricing.java", PRICING_V1, "Old.java", "public class Old { void legacy() { } }"},
                repo -> {
                    repo.delete("Old.java");
                    repo.write("New.java", "public class New { void fresh() { } }");
                });
        assertTrue(find(r, "Old#legacy()").flags().contains(ChangeFlag.FILE_DELETED));
        assertTrue(find(r, "New#fresh()").flags().contains(ChangeFlag.FILE_ADDED));
        assertEquals(MethodChangeType.DELETED, find(r, "Old#legacy()").type());
        assertEquals(MethodChangeType.ADDED, find(r, "New#fresh()").type());
    }

    @Test
    void initializersAreTrackedButNeverRenamed() throws Exception {
        String v1 = "public class Cfg {\n    static int build() { return 1; }\n    static final int SIZE = build();\n}\n";
        String v2 = "public class Cfg {\n    static int build() { return 1; }\n    static final int LIMIT = build();\n}\n";
        MethodChangeReport r = run(new String[] {"Cfg.java", v1}, repo -> repo.write("Cfg.java", v2));
        assertEquals(MethodChangeType.DELETED, find(r, "Cfg#<field:SIZE>()").type());
        assertEquals(MethodChangeType.ADDED, find(r, "Cfg#<field:LIMIT>()").type());
        assertTrue(find(r, "Cfg#<field:LIMIT>()").flags().contains(ChangeFlag.INITIALIZER));
    }

    @Test
    void aFileThatCannotBeParsedIsReportedNotSilentlyDropped() throws Exception {
        MethodChangeReport r = run(new String[] {"Pricing.java", PRICING_V1, "Good.java", "public class Good { void a() { } }"},
                repo -> {
                    repo.write("Pricing.java", "public class Pricing { void broken( { }");
                    repo.write("Good.java", "public class Good { void a() { } void b() { } }");
                });
        assertTrue(r.warnings().stream().anyMatch(w -> w.contains("Pricing.java")), "warnings: " + r.warnings());
        assertEquals(MethodChangeType.ADDED, find(r, "Good#b()").type());
    }

    @Test
    void agreesWithTheChangeDetectorWhenThereAreNoRenames() throws Exception {
        try (GitFixture repo = new GitFixture()) {
            repo.write("Pricing.java", PRICING_V1);
            String c1 = repo.commit("first");
            repo.write("Pricing.java", PRICING_V1.replace("0.18", "0.20").replace("    public int count() {\n        return 1;\n    }\n", ""));
            String c2 = repo.commit("second");
            Map<String, ChangeType> detected = new ChangeDetector().detect(repo.dir, c1, c2).methods().stream()
                    .collect(Collectors.toMap(ChangedMethod::methodId, ChangedMethod::type));
            Map<String, MethodChangeType> classified = types(classifier.classify(repo.dir, c1, c2));
            for (Map.Entry<String, ChangeType> e : detected.entrySet()) {
                assertEquals(MethodChangeType.valueOf(e.getValue().name()), classified.get(e.getKey()), e.getKey());
            }
            assertEquals(MethodChangeType.UNCHANGED, classified.get("Pricing#applyDiscount(double)"));
            assertEquals(List.of(), classified.keySet().stream().filter(k -> k.contains("<")).toList());
        }
    }

    @Test
    void aMethodMovedIntoABrandNewFileIsStillFoundBecauseBothFilesAreInTheDiff() throws Exception {
        // The classifier only reads files the diff touches, which is enough for a move: the source file loses the
        // method and the destination file (new or existing) gains it, so both are always part of the diff.
        MethodChangeReport r = run(new String[] {"Pricing.java", PRICING_V1}, repo -> {
            repo.write("Pricing.java", PRICING_V1.replace("""
                        public double applyDiscount(double amount) {
                            double rate = 0.1;
                            double saving = amount * rate;
                            return amount - saving;
                        }

                    """, ""));
            repo.write("Discounts.java", """
                    public class Discounts {
                        public double applyDiscount(double amount) {
                            double rate = 0.1;
                            double saving = amount * rate;
                            return amount - saving;
                        }
                    }
                    """);
        });
        MethodChange c = find(r, "Discounts#applyDiscount(double)");
        assertEquals(MethodChangeType.RENAMED, c.type());
        assertEquals("Pricing#applyDiscount(double)", c.oldId());
        assertTrue(c.flags().contains(ChangeFlag.MOVED_CLASS));
        assertEquals(RenameConfidence.MEDIUM, c.renameConfidence());
    }

    @Test
    void aMethodDeletedAndWrittenBackElsewhereInTheSameFileIsUnchanged() throws Exception {
        String reordered = """
                public class Pricing {
                    public int count() {
                        return 1;
                    }

                    public double applyDiscount(double amount) {
                        double rate = 0.1;
                        double saving = amount * rate;
                        return amount - saving;
                    }

                    public double calculateTotal(double price, int quantity) {
                        double subtotal = price * quantity;
                        double tax = subtotal * 0.18;
                        return subtotal + tax;
                    }
                }
                """;
        MethodChangeReport r = run(new String[] {"Pricing.java", PRICING_V1}, repo -> repo.write("Pricing.java", reordered));
        for (MethodChange c : r.changes()) {
            assertEquals(MethodChangeType.UNCHANGED, c.type(), c.toString());
        }
    }
}
