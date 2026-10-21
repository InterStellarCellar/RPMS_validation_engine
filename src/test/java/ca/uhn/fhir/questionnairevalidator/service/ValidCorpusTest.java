package ca.uhn.fhir.questionnairevalidator.service;

import ca.uhn.fhir.questionnairevalidator.dto.ValidateResponse;
import ca.uhn.fhir.questionnairevalidator.dto.ValidationIssueDto;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Corpus test: every fixture under {@code classpath:valid/*.json} must be a <b>valid</b>
 * Questionnaire — well-formed JSON, clean FHIR parse, and {@link ValidateResponse#isOk()}
 * with <b>zero</b> {@code error}/{@code fatal} issues.
 *
 * <p>Warnings and information messages are allowed (e.g. {@code que-0}, {@code dom-6},
 * best-practice SDC advice). This suite is the negative-control counterpart to the
 * failure corpora ({@code json-malformed}, {@code fhir-parse-malformed},
 * {@code que-invariant}, {@code instance-structural}, {@code sdc}).
 *
 * <p>Uses the production package-loaded chain ({@link ValidationBeansConfig}) so SDC /
 * extensions / terminology / xver packages match the running webapp.
 *
 * <p>Expectations live in {@code expectations.tsv}:
 * {@code filename <tab> max_error_fatal <tab> note}.
 */
class ValidCorpusTest {

	private static final String CORPUS_DIR = "valid/";

	private static QuestionnaireValidationService ourService;

	@BeforeAll
	static void init() {
		ourService = CorpusTestSupport.service();
	}

	record Case(String filename, int maxErrorFatal, String note) {}

	static Stream<Case> corpusCases() throws IOException {
		return CorpusTestSupport.expectationRows(CORPUS_DIR, 3).stream()
				.map(parts -> new Case(parts[0], Integer.parseInt(parts[1]), parts[2]));
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("corpusCases")
	@Timeout(value = 60, unit = TimeUnit.SECONDS)
	void fixture_isValidQuestionnaire(Case theCase) {
		String json = CorpusTestSupport.readFixture(CORPUS_DIR, theCase.filename());
		CorpusTestSupport.assertParsesCleanly(theCase.filename(), json);

		ValidateResponse response = ourService.validate(json, "");
		List<ValidationIssueDto> issues = response.getIssues();
		List<ValidationIssueDto> errors = issues.stream()
				.filter(CorpusTestSupport::isErrorOrFatal)
				.toList();

		assertTrue(
				response.isOk(),
				() -> theCase.filename() + " expected ok=true. Issues:\n" + CorpusTestSupport.describeIssues(issues));
		assertTrue(
				errors.size() <= theCase.maxErrorFatal(),
				() -> theCase.filename() + " expected <= " + theCase.maxErrorFatal()
						+ " error/fatal issue(s), found " + errors.size()
						+ ".\nErrors:\n" + CorpusTestSupport.describeIssues(errors)
						+ "\nAll issues:\n" + CorpusTestSupport.describeIssues(issues));
	}

	@Test
	void expectations_coverEveryFixtureFile() throws IOException {
		CorpusTestSupport.assertFixturesMatchExpectations(
				CORPUS_DIR, corpusCases().map(Case::filename).distinct().toList());
	}
}
