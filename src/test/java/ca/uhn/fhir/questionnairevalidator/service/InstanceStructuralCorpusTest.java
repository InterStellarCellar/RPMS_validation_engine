package ca.uhn.fhir.questionnairevalidator.service;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.context.support.DefaultProfileValidationSupport;
import ca.uhn.fhir.parser.DataFormatException;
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
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * Corpus test: every fixture under {@code classpath:instance-structural/*.json} must
 * produce at least one {@code FhirInstanceValidator} issue that is <b>not</b> a
 * {@code Constraint failed: que-*} invariant.
 *
 * <p>All fixtures are <b>valid JSON</b> and <b>clean FHIR parse</b> (zero
 * {@link CollectingParserErrorHandler} errors, no thrown {@link DataFormatException}).
 * They exercise post-parse instance-validation structural rules: missing required
 * elements, DomainResource/Narrative constraints, datatype invariants, format checks,
 * and enableWhen link resolution.
 *
 * <p>Expectations (min matching issues + message substring) live in {@code expectations.tsv}.
 * Multiple rows may reference the same filename (for multi-error combo fixtures).
 */
class InstanceStructuralCorpusTest {

	private static final String CORPUS_DIR = "instance-structural/";

	private static final Pattern QUE_INVARIANT = Pattern.compile("Constraint failed: que-\\d");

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
	void fixture_reportsInstanceStructuralIssue(Case theCase) {
		String json = CorpusTestSupport.readFixture(CORPUS_DIR, theCase.filename());

		// Guards 1 and 2: must be valid JSON with zero FHIR parse errors
		// (those belong in fhir-parse-malformed)
		CorpusTestSupport.assertParsesCleanly(theCase.filename(), json);

		// Run full validation (local-only, no remote terminology)
		ValidateResponse response = ourService.validate(json, "");
		List<ValidationIssueDto> issues = response.getIssues();

		// At least minIssues issue messages must contain the expected substring
		CorpusTestSupport.assertMinIssues(theCase, issues);

		// Guard 3: the matching issues must NOT be que-* invariants (those belong in que-invariant)
		boolean matchedSubstringIsQueInvariant = QUE_INVARIANT.matcher(theCase.messageSubstring()).find();
		assertFalse(
				matchedSubstringIsQueInvariant,
				() -> theCase.filename() + " expected substring looks like a que-* invariant — "
						+ "move this fixture to que-invariant/ instead");
	}

	@Test
	void expectations_coverEveryFixtureFile() throws IOException {
		CorpusTestSupport.assertFixturesMatchExpectations(
				CORPUS_DIR, corpusCases().map(Case::filename).distinct().toList());
	}
}
