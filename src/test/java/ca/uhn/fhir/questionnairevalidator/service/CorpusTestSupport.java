package ca.uhn.fhir.questionnairevalidator.service;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.parser.DataFormatException;
import ca.uhn.fhir.parser.IParser;
import ca.uhn.fhir.questionnairevalidator.config.ValidationBeansConfig;
import ca.uhn.fhir.questionnairevalidator.dto.ValidationIssueDto;
import org.hl7.fhir.common.hapi.validation.support.ValidationSupportChain;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Shared production validation chain for corpus tests. Reloading NPM packages
 * per test class exhausts the surefire heap; one chain is enough and identical.
 *
 * <p>Also holds the fixture / {@code expectations.tsv} loading and the assertions
 * that the corpus tests have in common.
 */
final class CorpusTestSupport {

	private static final ValidationBeansConfig CONFIG = new ValidationBeansConfig();
	private static final FhirContext FHIR_CONTEXT = CONFIG.fhirContextR4();

	private static final Pattern CORE_QUE_INVARIANT =
			Pattern.compile("Constraint failed:\\s*que-(0|[1-9]|1[0-3])\\b");

	/** Built on first use, so corpora that only read fixtures do not load the NPM packages. */
	private static final class Production {
		static final ValidationSupportChain CHAIN = CONFIG.localValidationSupportChain(FHIR_CONTEXT);
		static final QuestionnaireValidationService SERVICE =
				new QuestionnaireValidationService(FHIR_CONTEXT, CHAIN);
	}

	/** One row of a three-column expectations.tsv: filename, minIssues, messageSubstring. */
	record Case(String filename, int minIssues, String messageSubstring) {}

	private CorpusTestSupport() {}

	static FhirContext fhirContext() {
		return FHIR_CONTEXT;
	}

	static ValidationSupportChain chain() {
		return Production.CHAIN;
	}

	static QuestionnaireValidationService service() {
		return Production.SERVICE;
	}

	/** Lines of {@code <corpusDir>expectations.tsv}, without blank lines and # comments. */
	static List<String> expectationLines(String theCorpusDir) throws IOException {
		String resource = theCorpusDir + "expectations.tsv";
		InputStream in = CorpusTestSupport.class.getClassLoader().getResourceAsStream(resource);
		assertNotNull(in, "Missing classpath resource " + resource);
		List<String> lines = new ArrayList<>();
		try (BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
			String line;
			while ((line = reader.readLine()) != null) {
				line = line.trim();
				if (!line.isEmpty() && !line.startsWith("#")) {
					lines.add(line);
				}
			}
		}
		assertFalse(lines.isEmpty(), "No corpus cases loaded from " + resource);
		return lines;
	}

	/** Expectation lines split on tabs; every line must have exactly {@code theColumns} columns. */
	static List<String[]> expectationRows(String theCorpusDir, int theColumns) throws IOException {
		List<String[]> rows = new ArrayList<>();
		for (String line : expectationLines(theCorpusDir)) {
			String[] parts = line.split("\t", theColumns);
			assertEquals(theColumns, parts.length, "Bad expectations line: " + line);
			rows.add(parts);
		}
		return rows;
	}

	static Stream<Case> loadCases(String theCorpusDir) throws IOException {
		return expectationRows(theCorpusDir, 3).stream()
				.map(parts -> new Case(parts[0], Integer.parseInt(parts[1]), parts[2]));
	}

	static String readFixture(String theCorpusDir, String theFilename) {
		String path = theCorpusDir + theFilename;
		try (InputStream in = CorpusTestSupport.class.getClassLoader().getResourceAsStream(path)) {
			assertNotNull(in, "Missing fixture " + path);
			return new String(in.readAllBytes(), StandardCharsets.UTF_8);
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	/**
	 * Fails unless the *.json files in the corpus directory are exactly the given filenames.
	 * Pass the names with duplicates removed if the corpus allows several rows per fixture.
	 */
	static void assertFixturesMatchExpectations(String theCorpusDir, List<String> theExpectedFilenames)
			throws IOException {
		URL dir = CorpusTestSupport.class.getClassLoader().getResource(theCorpusDir);
		assertNotNull(dir, "Missing classpath dir " + theCorpusDir);
		if (!"file".equals(dir.getProtocol())) {
			// ClassLoader has no directory listing for jars; only checked when running from
			// target/test-classes.
			return;
		}
		Path path;
		try {
			path = Path.of(dir.toURI());
		} catch (URISyntaxException e) {
			throw new IOException(e);
		}
		List<String> onDisk;
		try (Stream<Path> files = Files.list(path)) {
			onDisk = files.map(p -> p.getFileName().toString())
					.filter(name -> name.endsWith(".json"))
					.sorted()
					.toList();
		}
		assertEquals(
				theExpectedFilenames.stream().sorted().toList(),
				onDisk,
				"expectations.tsv filenames and classpath " + theCorpusDir + "*.json files are out of sync");
	}

	static void assertValidJson(String theFilename, String theJson) {
		List<ValidationIssueDto> jsonErrors = JsonSyntaxChecker.check(theJson);
		assertTrue(
				jsonErrors.isEmpty(),
				() -> theFilename + " has JSON syntax errors: " + describeIssues(jsonErrors));
	}

	/** The fixture must be valid JSON and must parse as FHIR without any parser error. */
	static void assertParsesCleanly(String theFilename, String theJson) {
		assertValidJson(theFilename, theJson);

		CollectingParserErrorHandler handler = new CollectingParserErrorHandler();
		DataFormatException caught = null;
		try {
			IParser parser = FHIR_CONTEXT.newJsonParser();
			parser.setParserErrorHandler(handler);
			parser.parseResource(theJson);
		} catch (DataFormatException e) {
			caught = e;
		}
		DataFormatException parseException = caught;
		assertTrue(
				handler.getErrors().isEmpty() && parseException == null,
				() -> theFilename + " has FHIR parse errors (belongs in fhir-parse-malformed): "
						+ describeParseErrors(handler.getErrors(), parseException));
	}

	static List<ValidationIssueDto> issuesContaining(List<ValidationIssueDto> theIssues, String theText) {
		return theIssues.stream()
				.filter(i -> i.getMessage() != null && i.getMessage().contains(theText))
				.toList();
	}

	static void assertMinIssues(Case theCase, List<ValidationIssueDto> theIssues) {
		int found = issuesContaining(theIssues, theCase.messageSubstring()).size();
		assertTrue(
				found >= theCase.minIssues(),
				() -> theCase.filename() + " expected >= " + theCase.minIssues()
						+ " issue(s) containing \"" + theCase.messageSubstring()
						+ "\", found " + found + ". All issues:\n" + describeIssues(theIssues));
	}

	/** For control rows (minIssues 0): the message must not be reported at all. */
	static void assertNoMatchingIssue(Case theCase, List<ValidationIssueDto> theIssues) {
		assertEquals(
				0,
				issuesContaining(theIssues, theCase.messageSubstring()).size(),
				() -> theCase.filename() + " expected no issue containing \""
						+ theCase.messageSubstring() + "\". All issues:\n" + describeIssues(theIssues));
	}

	/** Core que-0…que-13 only; these belong in que-invariant/. */
	static void assertNotCoreQueInvariant(Case theCase) {
		assertFalse(
				CORE_QUE_INVARIANT.matcher(theCase.messageSubstring()).find(),
				() -> theCase.filename() + " expected substring is a core que-* invariant — "
						+ "use que-invariant/ instead");
	}

	static boolean isErrorOrFatal(ValidationIssueDto theIssue) {
		if (theIssue.getSeverity() == null) {
			return false;
		}
		String severity = theIssue.getSeverity().toLowerCase(Locale.ROOT);
		return "error".equals(severity) || "fatal".equals(severity);
	}

	static String describeIssues(List<ValidationIssueDto> theIssues) {
		StringBuilder out = new StringBuilder();
		for (ValidationIssueDto issue : theIssues) {
			out.append("  [")
					.append(issue.getSeverity())
					.append(" @ ").append(issue.getLine()).append(':').append(issue.getColumn())
					.append(' ').append(issue.getMessage())
					.append("]\n");
		}
		return out.toString();
	}

	static String describeParseErrors(
			List<CollectingParserErrorHandler.ParseError> theErrors, DataFormatException theException) {
		StringBuilder out = new StringBuilder();
		for (CollectingParserErrorHandler.ParseError error : theErrors) {
			out.append('[').append(error.message()).append("] ");
		}
		if (theException != null) {
			out.append("[DataFormatException: ").append(theException.getMessage()).append(']');
		}
		return out.toString();
	}
}
