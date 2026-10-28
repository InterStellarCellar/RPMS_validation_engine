package ca.uhn.fhir.questionnairevalidator.service;

import ca.uhn.fhir.questionnairevalidator.dto.ValidationIssueDto;
import ca.uhn.fhir.questionnairevalidator.service.CorpusTestSupport.Case;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/**
 * Corpus test: every fixture under {@code classpath:expression-fhirpath/*.json} must
 * produce at least one authoring-time FHIRPath issue via
 * {@link ExpressionFhirPathValidator} (wired through the production validate path).
 *
 * <p>All fixtures are <b>valid JSON</b> and <b>clean FHIR parse</b>. They exercise
 * embedded {@code text/fhirpath} (and implied-FHIRPath strings), not CQL /
 * {@code application/x-fhir-query} (those stay in {@code known-gaps/}).
 *
 * <p>Expectations live in {@code expectations.tsv}. Duplicate filenames are allowed
 * for multi-issue fixtures.
 */
class ExpressionFhirPathCorpusTest {

	private static final String CORPUS_DIR = "expression-fhirpath/";

	private static QuestionnaireValidationService ourService;

	@BeforeAll
	static void init() {
		ourService = CorpusTestSupport.service();
	}

	static Stream<Case> corpusCases() throws IOException {
		return CorpusTestSupport.loadCases(CORPUS_DIR);
	}

	@ParameterizedTest(name = "{0} \u2192 {2}")
	@MethodSource("corpusCases")
	@Timeout(value = 30, unit = TimeUnit.SECONDS)
	void fixture_reportsFhirPathIssue(Case theCase) {
		String json = CorpusTestSupport.readFixture(CORPUS_DIR, theCase.filename());
		CorpusTestSupport.assertParsesCleanly(theCase.filename(), json);

		List<ValidationIssueDto> issues = ourService.validate(json, "").getIssues();
		CorpusTestSupport.assertMinIssues(theCase, issues);
	}

	@Test
	void expectations_coverEveryFixtureFile() throws IOException {
		CorpusTestSupport.assertFixturesMatchExpectations(
				CORPUS_DIR, corpusCases().map(Case::filename).distinct().toList());
	}
}
