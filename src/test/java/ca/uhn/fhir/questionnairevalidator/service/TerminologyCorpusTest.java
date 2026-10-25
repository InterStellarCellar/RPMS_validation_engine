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
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Corpus test: every fixture under {@code classpath:terminology/*.json} must produce at least
 * one <b>local terminology / binding</b> issue via the production package-loaded chain.
 *
 * <p>All fixtures are <b>valid JSON</b> and <b>clean FHIR parse</b>. They exercise code-system
 * lookups, value-set membership, UCUM unit checks, and “system not supported / unknown”
 * warnings from {@code CommonCodeSystemsTerminologyService} / in-memory expansion — with
 * <b>no remote terminology server</b>.
 *
 * <p>Uses {@link ValidationBeansConfig#localValidationSupportChain} so terminology packages
 * (THO, UV Extensions, SDC, xver) are available.
 *
 * <p>Expectations live in {@code expectations.tsv}. Duplicate filenames are allowed for
 * multi-error combo fixtures.
 */
class TerminologyCorpusTest {

	private static final String CORPUS_DIR = "terminology/";

	private static final Pattern QUE_INVARIANT = Pattern.compile("Constraint failed:\\s*que-\\d");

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
	void fixture_reportsLocalTerminologyIssue(Case theCase) {
		String json = CorpusTestSupport.readFixture(CORPUS_DIR, theCase.filename());
		CorpusTestSupport.assertParsesCleanly(theCase.filename(), json);

		// Local-only — empty remote URL
		ValidateResponse response = ourService.validate(json, "");
		List<ValidationIssueDto> issues = response.getIssues();

		CorpusTestSupport.assertMinIssues(theCase, issues);

		assertFalse(
				QUE_INVARIANT.matcher(theCase.messageSubstring()).find(),
				() -> theCase.filename() + " expected substring looks like a que-* invariant — "
						+ "use que-invariant/ instead");

		List<ValidationIssueDto> matching = CorpusTestSupport.issuesContaining(issues, theCase.messageSubstring());
		assertTrue(
				matching.stream().anyMatch(i -> looksLikeTerminologyIssue(i.getMessage())),
				() -> theCase.filename() + " matched substring \"" + theCase.messageSubstring()
						+ "\" but none of the matching issues look terminology-related:\n"
						+ CorpusTestSupport.describeIssues(matching));
	}

	@Test
	void expectations_coverEveryFixtureFile() throws IOException {
		CorpusTestSupport.assertFixturesMatchExpectations(
				CORPUS_DIR, corpusCases().map(Case::filename).distinct().toList());
	}

	/**
	 * Heuristic: messages that indicate binding / code-system / UCUM / unsupported-system checks.
	 * Kept intentionally broad so ValueSet membership warnings still count.
	 */
	static boolean looksLikeTerminologyIssue(String theMessage) {
		if (theMessage == null) {
			return false;
		}
		String m = theMessage.toLowerCase(Locale.ROOT);
		return m.contains("unknown code")
				|| m.contains("wrong display")
				|| m.contains("not supported")
				|| m.contains("codesystem")
				|| m.contains("code system")
				|| m.contains("value set")
				|| m.contains("valueset")
				|| m.contains("binding")
				|| m.contains("ucum")
				|| m.contains("unitsofmeasure")
				|| m.contains("unit '")
				|| m.contains("processing unit")
				|| m.contains("a code with no system")
				|| m.contains("none of the codings")
				|| m.contains("not found in the value set")
				|| m.contains("could not be expanded")
				|| m.contains("unable to expand")
				|| m.contains("terminology");
	}
}
