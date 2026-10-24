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
 * Corpus test: every fixture under {@code classpath:uv-extensions/*.json} must produce at
 * least one UV-extensions instance-validation issue via the production package-loaded chain.
 *
 * <p>All fixtures are <b>valid JSON</b>, <b>clean FHIR parse</b>, and exercise
 * {@code hl7.fhir.uv.extensions.r4} StructureDefinitions applicable to Questionnaire
 * (wrong {@code value[x]} types, complex-extension slice cardinality, {@code var-1},
 * wrong extension context, binding/canonical issues) — not core {@code que-0}…{@code que-13}
 * alone, not SDC profile constraints, and not FHIR parse errors.
 *
 * <p>Uses {@link ValidationBeansConfig#localValidationSupportChain} so the UV extensions
 * package (and companions) are loaded.
 *
 * <p>Expectations live in {@code expectations.tsv}. Duplicate filenames are allowed for
 * multi-error combo fixtures.
 */
class UvExtensionsCorpusTest {

	private static final String CORPUS_DIR = "uv-extensions/";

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
	void fixture_reportsUvExtensionIssue(Case theCase) {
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
