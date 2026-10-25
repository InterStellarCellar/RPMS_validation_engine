package ca.uhn.fhir.questionnairevalidator.service;

import ca.uhn.fhir.questionnairevalidator.dto.ValidateResponse;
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
 * Corpus test: fixtures under {@code classpath:profile-canonical/*.json} exercise
 * {@code meta.profile} resolution / type checks / application and canonical-reference
 * format/resolution issues ({@code derivedFrom}, {@code answerValueSet}, {@code url},
 * {@code definition}, extension {@code url}/{@code valueCanonical}, fragment
 * {@code Reference}s, {@code Identifier.system}).
 *
 * <p>All fixtures are <b>valid JSON</b> and <b>clean FHIR parse</b>. Uses the production
 * package-loaded chain ({@link ValidationBeansConfig#localValidationSupportChain}) so SDC /
 * extensions / terminology packages are available for profile application cases.
 *
 * <p>These are <b>not</b> JSON syntax errors, FHIR parse errors, core {@code que-0}…{@code que-13}
 * alone, or general structural misses (see sibling corpora). Expectations live in
 * {@code expectations.tsv}; duplicate filenames are allowed for multi-error combos.
 */
class ProfileCanonicalCorpusTest {

	private static final String CORPUS_DIR = "profile-canonical/";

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
	void fixture_reportsProfileOrCanonicalIssue(Case theCase) {
		String json = CorpusTestSupport.readFixture(CORPUS_DIR, theCase.filename());
		CorpusTestSupport.assertParsesCleanly(theCase.filename(), json);

		ValidateResponse response = ourService.validate(json, "");
		List<ValidationIssueDto> issues = response.getIssues();

		CorpusTestSupport.assertMinIssues(theCase, issues);

		CorpusTestSupport.assertNotCoreQueInvariant(theCase);
	}

	@Test
	void expectations_coverEveryFixtureFile() throws IOException {
		CorpusTestSupport.assertFixturesMatchExpectations(
				CORPUS_DIR, corpusCases().map(Case::filename).distinct().toList());
	}
}
