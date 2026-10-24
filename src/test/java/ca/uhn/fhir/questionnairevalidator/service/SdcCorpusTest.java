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

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Corpus test: every fixture under {@code classpath:sdc/*.json} must produce at least
 * one SDC-profile instance-validation issue via the production package-loaded chain.
 *
 * <p>All fixtures are <b>valid JSON</b>, <b>clean FHIR parse</b>, and declare an SDC
 * {@code meta.profile}. They exercise SDC StructureDefinition constraints
 * ({@code sdc-*}, {@code tev-*}, {@code sdc-inv1}, {@code sdc-lcext-1}, {@code dev-1},
 * {@code cnl-*}, SDC cardinality, extension slice failures) — not core {@code que-0}…{@code que-13}
 * alone and not FHIR parse errors.
 *
 * <p>Uses {@link ValidationBeansConfig#localValidationSupportChain} so
 * {@code hl7.fhir.uv.sdc.r4} (and extensions/terminology packages) are loaded — unlike
 * {@link QueInvariantCorpusTest} / {@link InstanceStructuralCorpusTest}.
 *
 * <p>Expectations live in {@code expectations.tsv}. Duplicate filenames are allowed for
 * multi-error combo fixtures.
 */
class SdcCorpusTest {

	private static final String CORPUS_DIR = "sdc/";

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
	void fixture_reportsSdcIssue(Case theCase) {
		String json = CorpusTestSupport.readFixture(CORPUS_DIR, theCase.filename());
		CorpusTestSupport.assertParsesCleanly(theCase.filename(), json);

		assertTrue(
				json.contains("hl7.org/fhir/uv/sdc/StructureDefinition/"),
				() -> theCase.filename() + " must declare an SDC meta.profile");

		ValidateResponse response = ourService.validate(json, "");
		List<ValidationIssueDto> issues = response.getIssues();

		CorpusTestSupport.assertMinIssues(theCase, issues);

		// Expected substring itself must not be a core-only que-0…que-13 key
		CorpusTestSupport.assertNotCoreQueInvariant(theCase);
	}

	@Test
	void expectations_coverEveryFixtureFile() throws IOException {
		CorpusTestSupport.assertFixturesMatchExpectations(
				CORPUS_DIR, corpusCases().map(Case::filename).distinct().toList());
	}
}
