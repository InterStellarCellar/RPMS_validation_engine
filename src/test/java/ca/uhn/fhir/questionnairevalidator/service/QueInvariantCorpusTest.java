package ca.uhn.fhir.questionnairevalidator.service;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.context.support.DefaultProfileValidationSupport;
import ca.uhn.fhir.questionnairevalidator.dto.ValidateResponse;
import ca.uhn.fhir.questionnairevalidator.dto.ValidationIssueDto;
import ca.uhn.fhir.questionnairevalidator.service.CorpusTestSupport.Case;
import org.hl7.fhir.common.hapi.validation.support.CommonCodeSystemsTerminologyService;
import org.hl7.fhir.common.hapi.validation.support.InMemoryTerminologyServerValidationSupport;
import org.hl7.fhir.common.hapi.validation.support.SnapshotGeneratingValidationSupport;
import org.hl7.fhir.common.hapi.validation.support.ValidationSupportChain;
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
 * Corpus test: every fixture under {@code classpath:que-invariant/*.json} must produce at least
 * one HAPI instance-validation issue matching a {@code Constraint failed: que-N} message.
 *
 * <p>All fixtures are <b>valid JSON</b> and <b>valid FHIR parse</b>. They exercise
 * StructureDefinition invariants (que-0 through que-13) only.
 *
 * <p>Expectations (min matching issues + message substring) live in {@code expectations.tsv}.
 * Multiple rows may reference the same filename (for multi-invariant combo fixtures).
 */
class QueInvariantCorpusTest {

	private static final String CORPUS_DIR = "que-invariant/";

	private static QuestionnaireValidationService ourService;

	@BeforeAll
	static void init() {
		FhirContext ctx = FhirContext.forR4();
		ValidationSupportChain chain = new ValidationSupportChain(
				new DefaultProfileValidationSupport(ctx),
				new InMemoryTerminologyServerValidationSupport(ctx),
				new CommonCodeSystemsTerminologyService(ctx),
				new SnapshotGeneratingValidationSupport(ctx));
		ourService = new QuestionnaireValidationService(ctx, chain);
	}

	static Stream<Case> corpusCases() throws IOException {
		return CorpusTestSupport.loadCases(CORPUS_DIR);
	}

	@ParameterizedTest(name = "{0} \u2192 {2}")
	@MethodSource("corpusCases")
	@Timeout(value = 15, unit = TimeUnit.SECONDS)
	void fixture_reportsQueInvariantViolation(Case theCase) {
		String json = CorpusTestSupport.readFixture(CORPUS_DIR, theCase.filename());

		// Guard: must be valid JSON
		CorpusTestSupport.assertValidJson(theCase.filename(), json);

		// Run full validation (local-only, no remote terminology)
		ValidateResponse response = ourService.validate(json, "");
		List<ValidationIssueDto> issues = response.getIssues();

		// At least minIssues issue messages must contain the expected substring
		CorpusTestSupport.assertMinIssues(theCase, issues);
	}

	@Test
	void expectations_coverEveryFixtureFile() throws IOException {
		CorpusTestSupport.assertFixturesMatchExpectations(
				CORPUS_DIR, corpusCases().map(Case::filename).distinct().toList());
	}
}
