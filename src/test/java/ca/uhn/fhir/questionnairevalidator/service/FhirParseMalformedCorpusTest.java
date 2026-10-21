package ca.uhn.fhir.questionnairevalidator.service;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.parser.DataFormatException;
import ca.uhn.fhir.parser.IParser;
import ca.uhn.fhir.questionnairevalidator.dto.ValidationIssueDto;
import ca.uhn.fhir.questionnairevalidator.service.CorpusTestSupport.Case;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Corpus test: every fixture under {@code classpath:fhir-parse-malformed/*.json} must produce
 * at least one FHIR parse error via {@link CollectingParserErrorHandler} (or a
 * {@link DataFormatException}), without hanging.
 *
 * <p>All fixtures are <b>valid JSON</b> (no syntax errors). They exercise the HAPI FHIR parser
 * layer specifically — not the JSON syntax checker and not the instance validator.
 *
 * <p>Expectations (min issue count + message substring) live in {@code expectations.tsv}.
 */
class FhirParseMalformedCorpusTest {

	private static final String CORPUS_DIR = "fhir-parse-malformed/";

	private static FhirContext ourFhirContext;

	@BeforeAll
	static void initContext() {
		ourFhirContext = FhirContext.forR4();
	}

	static Stream<Case> corpusCases() throws IOException {
		return CorpusTestSupport.loadCases(CORPUS_DIR);
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("corpusCases")
	@Timeout(value = 5, unit = TimeUnit.SECONDS)
	void fixture_reportsFhirParseErrors(Case theCase) {
		String json = CorpusTestSupport.readFixture(CORPUS_DIR, theCase.filename());

		// Guard: the fixture must be valid JSON (no syntax errors)
		CorpusTestSupport.assertValidJson(theCase.filename(), json);

		// Run HAPI parse with collecting handler (same path as QuestionnaireValidationService)
		CollectingParserErrorHandler handler = new CollectingParserErrorHandler();
		DataFormatException parseException = null;
		try {
			IParser parser = ourFhirContext.newJsonParser();
			parser.setParserErrorHandler(handler);
			parser.parseResource(json);
		} catch (DataFormatException e) {
			parseException = e;
		}

		List<CollectingParserErrorHandler.ParseError> errors = new ArrayList<>(handler.getErrors());
		if (parseException != null) {
			String msg = parseException.getMessage();
			if (errors.stream().noneMatch(e -> msg != null && msg.equals(e.message()))) {
				errors.add(CollectingParserErrorHandler.parseErrorFromException(msg));
			}
		}

		// Must have at least minIssues errors
		assertTrue(
				errors.size() >= theCase.minIssues(),
				() -> theCase.filename() + " expected >= " + theCase.minIssues() + " parse errors, got "
						+ errors.size() + ": " + CorpusTestSupport.describeParseErrors(errors, null));

		// At least one error message must contain the expected substring
		assertTrue(
				errors.stream().anyMatch(e -> e.message() != null && e.message().contains(theCase.messageSubstring())),
				() -> theCase.filename() + " expected a message containing \"" + theCase.messageSubstring()
						+ "\", got: " + CorpusTestSupport.describeParseErrors(errors, null));

		// Verify issues can be located via JsonElementLocator (same as production path)
		List<ValidationIssueDto> issues = new JsonElementLocator(json).toIssues(errors);
		assertFalse(issues.isEmpty(), () -> theCase.filename() + " produced no issues from locator");
		for (ValidationIssueDto issue : issues) {
			assertEquals("error", issue.getSeverity(),
					() -> theCase.filename() + " issue severity should be 'error': " + issue.getMessage());
			assertNotNull(issue.getLine(),
					() -> theCase.filename() + " issue line is null: " + issue.getMessage());
			assertNotNull(issue.getColumn(),
					() -> theCase.filename() + " issue column is null: " + issue.getMessage());
			assertTrue(issue.getLine() >= 1,
					() -> theCase.filename() + " issue line < 1: " + issue.getMessage());
			assertTrue(issue.getColumn() >= 1,
					() -> theCase.filename() + " issue column < 1: " + issue.getMessage());
		}
	}

	@Test
	void expectations_coverEveryFixtureFile() throws IOException {
		CorpusTestSupport.assertFixturesMatchExpectations(
				CORPUS_DIR, corpusCases().map(Case::filename).toList());
	}
}
