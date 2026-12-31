package io.quarkiverse.mutationtesting.runtime;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.junit.platform.engine.TestExecutionResult;
import org.junit.platform.engine.support.descriptor.ClassSource;
import org.junit.platform.engine.support.descriptor.MethodSource;
import org.junit.platform.launcher.TestExecutionListener;
import org.junit.platform.launcher.TestIdentifier;
import org.junit.platform.launcher.TestPlan;

/**
 * Tells the application which test class is running, for {@link MutantCoverage}, records how every
 * test ended, for {@link MutantResults}, and sums up the mutation report when the tests are over. JUnit
 * finds this listener through the service loader whenever the extension is on the test class path.
 */
public class CurrentTestListener implements TestExecutionListener {

    private final Map<String, Started> started = new ConcurrentHashMap<>();

    @Override
    public void executionStarted(TestIdentifier testIdentifier) {
        if (!testIdentifier.isTest()) {
            return;
        }
        MethodSource source = methodOf(testIdentifier);
        if (source == null) {
            return;
        }
        System.setProperty(MutantCoverage.CURRENT_TEST_PROPERTY, source.getClassName());
        if (MutantResults.isRecording()) {
            started.put(testIdentifier.getUniqueId(),
                    new Started(ActiveMutant.current(), System.nanoTime()));
        }
    }

    @Override
    public void executionFinished(TestIdentifier testIdentifier, TestExecutionResult testExecutionResult) {
        String status = testExecutionResult.getStatus().name();
        if (!testIdentifier.isTest()) {
            if (testExecutionResult.getStatus() == TestExecutionResult.Status.FAILED) {
                testIdentifier.getSource()
                        .filter(ClassSource.class::isInstance)
                        .map(ClassSource.class::cast)
                        .ifPresent(source -> MutantResults.finished(ActiveMutant.current(),
                                source.getClassName(), "", status, 0));
            }
            return;
        }
        System.clearProperty(MutantCoverage.CURRENT_TEST_PROPERTY);
        Started start = started.remove(testIdentifier.getUniqueId());
        MethodSource source = methodOf(testIdentifier);
        if (start != null && source != null) {
            MutantResults.finished(start.mutant, source.getClassName(), source.getMethodName(), status,
                    (System.nanoTime() - start.nanos) / 1_000_000);
        }
    }

    @Override
    public void testPlanExecutionFinished(TestPlan testPlan) {
        String testClasses = System.clearProperty(MutantInvocations.TEST_CLASSES_PROPERTY);
        String running = System.getProperty(MutantInvocations.REPORT_PROPERTY);
        Optional<String> partOfTheTestClasses = running == null || testClasses == null
                || System.getProperty(MutantInvocations.ONLY_MUTANT_PROPERTY) != null
                || System.getProperty(MutantInvocations.ONLY_CLASSES_PROPERTY) != null
                        ? Optional.empty()
                        : OneJvmPerRun.partOfTheTestClasses(running, Integer.parseInt(testClasses));
        OneJvmPerRun.planFinished();
        System.clearProperty(MutantInvocations.RUN_STARTED_PROPERTY);
        String thresholdFailure = System.clearProperty(MutantInvocations.THRESHOLD_FAILURE_PROPERTY);
        String pitXml = System.clearProperty(MutantInvocations.PIT_XML_PROPERTY);
        Set<String> formats = parseFormats(System.clearProperty(MutantInvocations.REPORT_FORMATS_PROPERTY));
        String report = System.clearProperty(MutantInvocations.REPORT_PROPERTY);
        if (report == null) {
            System.clearProperty(MutantInvocations.MARK_LIKELY_EQUIVALENT_PROPERTY);
            return;
        }
        MutantInvocations.forgetTheCoverageNextTo(Path.of(report));
        if (!Files.exists(Path.of(report))) {
            System.clearProperty(MutantInvocations.MARK_LIKELY_EQUIVALENT_PROPERTY);
            return;
        }
        try {
            List<MutationReport.Entry> entries = MutantInvocations.finalizeLikelyEquivalent(Path.of(report));
            if (formats.contains("console")) {
                Path nonRepeatableTests = Path.of(report).resolveSibling(MutantInvocations.NON_REPEATABLE_TESTS_FILE);
                for (String line : MutationReport.summary(entries,
                        Files.exists(nonRepeatableTests) ? Files.readAllLines(nonRepeatableTests) : List.of())) {
                    System.out.println(line);
                }
                partOfTheTestClasses.ifPresent(System.out::println);
            }
            if (formats.contains("xml")) {
                Path sources = Path.of(report).resolveSibling(PitXmlReport.SOURCES_FILE);
                Path coverage = MutantInvocations.coverageNextTo(Path.of(report));
                List<String> xml = PitXmlReport.lines(entries,
                        Files.exists(sources) ? Files.readAllLines(sources) : List.of(),
                        Files.exists(coverage) ? Files.readAllLines(coverage) : List.of());
                if (pitXml != null && !pitXml.isBlank()) {
                    Path pitReport = Path.of(pitXml);
                    if (PitXmlReport.resolvePitXml(pitReport) == null) {
                        System.out.println("No report of PIT found at " + pitReport.toAbsolutePath().normalize());
                    }
                    xml = PitXmlReport.merge(xml, pitReport);
                }
                Files.write(Path.of(report).resolveSibling(PitXmlReport.FILE), xml);
            }
            if (formats.contains("json") || formats.contains("html")) {
                Path locations = Path.of(report).resolveSibling(ElementsReport.LOCATIONS_FILE);
                Path coverage = MutantInvocations.coverageNextTo(Path.of(report));
                String json = ElementsReport.json(entries,
                        Files.exists(locations) ? Files.readAllLines(locations) : List.of(),
                        Files.exists(coverage) ? Files.readAllLines(coverage) : List.of(),
                        CurrentTestListener::sourceAt);
                if (formats.contains("json")) {
                    Files.writeString(Path.of(report).resolveSibling(ElementsReport.JSON_FILE), json);
                }
                if (formats.contains("html")) {
                    Path script = Path.of(report).resolveSibling(ElementsReport.SCRIPT_FILE);
                    Files.writeString(Path.of(report).resolveSibling(ElementsReport.HTML_FILE),
                            ElementsReport.html(json, Files.exists(script) ? Files.readString(script) : null));
                }
            }
            if (thresholdFailure != null) {
                System.out.println(thresholdFailure);
            }
            if (formats.contains("console")) {
                System.out.println("Mutation report: " + report);
                if (formats.contains("html")) {
                    System.out.println("Mutation report page: "
                            + Path.of(report).resolveSibling(ElementsReport.HTML_FILE));
                }
            }
        } catch (IOException e) {
            System.out.println("Could not read the mutation report in " + report + ": " + e);
        } finally {
            System.clearProperty(MutantInvocations.MARK_LIKELY_EQUIVALENT_PROPERTY);
        }
    }

    private static String sourceAt(String path) {
        try {
            return Files.readString(Path.of(path));
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private static Set<String> parseFormats(String value) {
        if (value == null) {
            return Set.of("console", "xml");
        }
        Set<String> formats = new LinkedHashSet<>();
        for (String part : value.split(",")) {
            String trimmed = part.trim().toLowerCase(Locale.ROOT);
            if (!trimmed.isEmpty()) {
                formats.add(trimmed);
            }
        }
        return formats;
    }

    private static MethodSource methodOf(TestIdentifier testIdentifier) {
        return testIdentifier.getSource()
                .filter(MethodSource.class::isInstance)
                .map(MethodSource.class::cast)
                .orElse(null);
    }

    private record Started(String mutant, long nanos) {
    }
}
