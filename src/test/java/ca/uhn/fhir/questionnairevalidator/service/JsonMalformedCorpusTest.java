package ca.uhn.fhir.questionnairevalidator.service;

import ca.uhn.fhir.questionnairevalidator.dto.ValidationIssueDto;
import ca.uhn.fhir.questionnairevalidator.service.CorpusTestSupport.Case;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Corpus test: every fixture under {@code classpath:json-malformed/*.json} must produce at least
 * one JSON-syntax ({@code fatal} / {@code location=JSON}) issue via {@link JsonSyntaxChecker},
 * without hanging. Expectations (min issue count + message substring) live in
 * {@code expectations.tsv}.
 */
class JsonMalformedCorpusTest {

	private static final String CORPUS_DIR = "json-malformed/";

	static Stream<Case> corpusCases() throws IOException {
		return CorpusTestSupport.loadCases(CORPUS_DIR);
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("corpusCases")
	@Timeout(value = 2, unit = TimeUnit.SECONDS)
	void fixture_reportsJsonSyntaxFatals(Case theCase) {
		String json = CorpusTestSupport.readFixture(CORPUS_DIR, theCase.filename());
		List<ValidationIssueDto> issues = JsonSyntaxChecker.check(json);

		assertTrue(
				issues.size() >= theCase.minIssues(),
				() -> theCase.filename() + " expected >= " + theCase.minIssues() + " issues, got "
						+ issues.size() + ": " + describe(issues));
		// Depth fixtures hit MAX_ERRORS (50) then abort; others should stay well below.
		int maxAllowed = theCase.filename().startsWith("51-") || theCase.filename().startsWith("52-")
				? 50
				: 49;
		assertTrue(
				issues.size() <= maxAllowed,
				() -> theCase.filename() + " too many issues (possible hang/spin): " + describe(issues));

		for (ValidationIssueDto issue : issues) {
			assertEquals("fatal", issue.getSeverity(), () -> theCase.filename() + ": " + describe(issues));
			assertEquals("JSON", issue.getLocation(), () -> theCase.filename() + ": " + describe(issues));
			assertNotNull(issue.getLine());
			assertNotNull(issue.getColumn());
			assertTrue(issue.getLine() >= 1);
			assertTrue(issue.getColumn() >= 1);
		}

		assertTrue(
				issues.stream().anyMatch(i -> i.getMessage() != null && i.getMessage().contains(theCase.messageSubstring())),
				() -> theCase.filename() + " expected a message containing \"" + theCase.messageSubstring()
						+ "\", got: " + describe(issues));
	}

	@Test
	void expectations_coverEveryFixtureFile() throws IOException {
		CorpusTestSupport.assertFixturesMatchExpectations(
				CORPUS_DIR, corpusCases().map(Case::filename).toList());
	}

	private static String describe(List<ValidationIssueDto> theIssues) {
		StringBuilder out = new StringBuilder();
		for (ValidationIssueDto issue : theIssues) {
			out.append('[')
					.append(issue.getLine())
					.append(':')
					.append(issue.getColumn())
					.append(' ')
					.append(issue.getMessage())
					.append("] ");
		}
		return out.toString();
	}
}
