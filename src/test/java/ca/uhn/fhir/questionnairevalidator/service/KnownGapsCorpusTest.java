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
 * Documentation corpus: fixtures under {@code classpath:known-gaps/*.json} are intentionally
 * flawed Questionnaires that the current validator does <b>not</b> reject with {@code error}/
 * {@code fatal}.
 *
 * <p>See {@code known-gaps/README.md} for gapKey definitions. When a fixture starts failing,
 * either move it to a failure corpus (behavior improved) or update the README / delete it
 * after confirming the new behavior is desired.
 */
class KnownGapsCorpusTest {

	private static final String CORPUS_DIR = "known-gaps/";

	private static QuestionnaireValidationService ourService;

	@BeforeAll
	static void init() {
		ourService = CorpusTestSupport.service();
	}

	record Case(String filename, int maxErrorFatal, String gapKey) {}

	static Stream<Case> corpusCases() throws IOException {
		return CorpusTestSupport.expectationRows(CORPUS_DIR, 3).stream()
				.map(parts -> new Case(parts[0], Integer.parseInt(parts[1]), parts[2]));
	}

	@ParameterizedTest(name = "{0} [{2}]")
	@MethodSource("corpusCases")
	@Timeout(value = 60, unit = TimeUnit.SECONDS)
	void fixture_documentsKnownGap_withoutErrorFatal(Case theCase) {
		String json = CorpusTestSupport.readFixture(CORPUS_DIR, theCase.filename());
		CorpusTestSupport.assertParsesCleanly(theCase.filename(), json);

		ValidateResponse response = ourService.validate(json, "");
		List<ValidationIssueDto> errors = response.getIssues().stream()
				.filter(CorpusTestSupport::isErrorOrFatal)
				.toList();

		assertTrue(
				errors.size() <= theCase.maxErrorFatal(),
				() -> theCase.filename() + " gapKey=" + theCase.gapKey()
						+ " expected <= " + theCase.maxErrorFatal()
						+ " error/fatal issue(s), found " + errors.size()
						+ ". If validation improved, move this fixture to a failure corpus.\n"
						+ CorpusTestSupport.describeIssues(errors));
	}

	@Test
	void expectations_coverEveryFixtureFile() throws IOException {
		CorpusTestSupport.assertFixturesMatchExpectations(
				CORPUS_DIR, corpusCases().map(Case::filename).distinct().toList());
	}
}
