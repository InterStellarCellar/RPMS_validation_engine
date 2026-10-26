package ca.uhn.fhir.questionnairevalidator.service;

import ca.uhn.fhir.questionnairevalidator.dto.ValidateResponse;
import ca.uhn.fhir.questionnairevalidator.dto.ValidationIssueDto;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Corpus test for remote terminology validation against a mocked FHIR Tx server.
 *
 * <p>Fixtures under {@code classpath:remote-terminology/*.json} are valid JSON and clean FHIR
 * parse. Validation runs with {@link QuestionnaireValidationService#validate(String, String)}
 * pointing at {@link MockFhirTerminologyServer}.
 *
 * <p>Expectations live in {@code expectations.tsv} (filename, minIssues, messageSubstring,
 * mockMode). Modes other than {@code DEFAULT} reconfigure the mock per case.
 */
class RemoteTerminologyCorpusTest {

	private static final String CORPUS_DIR = "remote-terminology/";
	private static final String ACCEPT_ALL_SENTINEL = "ACCEPT_ALL_SENTINEL";
	private static final String EMPTY_SEARCH_NO_REMOTE_SENTINEL = "EMPTY_SEARCH_NO_REMOTE";
	private static final String UNRESOLVED_VS_SILENT_SENTINEL = "UNRESOLVED_VS_SILENT";

	private static MockFhirTerminologyServer ourMockTx;
	private static QuestionnaireValidationService ourService;
	private static String ourRemoteUrl;

	@BeforeAll
	static void init() throws IOException {
		ourMockTx = MockFhirTerminologyServer.start();
		ourRemoteUrl = ourMockTx.baseUrl();
		ourService = CorpusTestSupport.service();
	}

	@AfterAll
	static void shutdown() {
		if (ourMockTx != null) {
			ourMockTx.close();
		}
	}

	@BeforeEach
	void resetMock() {
		ourMockTx.setMode(MockFhirTerminologyServer.Mode.DEFAULT);
		ourMockTx.clearRequestLog();
		// Cached validators hold terminology results; the mock changes behaviour per case.
		ourService.clearValidatorCache();
	}

	record Case(String filename, int minIssues, String messageSubstring, MockFhirTerminologyServer.Mode mockMode) {}

	static Stream<Case> corpusCases() throws IOException {
		List<Case> cases = new ArrayList<>();
		for (String line : CorpusTestSupport.expectationLines(CORPUS_DIR)) {
			// filename \t minIssues \t substring \t mockMode [\t # note...]
			String[] parts = line.split("\t", 5);
			assertTrue(parts.length >= 4, "Bad expectations line (need 4+ cols): " + line);
			MockFhirTerminologyServer.Mode mode =
					MockFhirTerminologyServer.Mode.valueOf(parts[3].trim());
			cases.add(new Case(parts[0], Integer.parseInt(parts[1]), parts[2], mode));
		}
		return cases.stream();
	}

	@ParameterizedTest(name = "{0} [{3}] → {2}")
	@MethodSource("corpusCases")
	@Timeout(value = 45, unit = TimeUnit.SECONDS)
	void fixture_reportsRemoteTerminologyIssue(Case theCase) {
		String json = CorpusTestSupport.readFixture(CORPUS_DIR, theCase.filename());
		CorpusTestSupport.assertParsesCleanly(theCase.filename(), json);

		ourMockTx.setMode(theCase.mockMode());
		ourMockTx.clearRequestLog();

		ValidateResponse response;
		try {
			response = ourService.validate(json, ourRemoteUrl);
		} catch (Exception ex) {
			String msg = ex.getMessage() == null ? "" : ex.getMessage();
			String lower = msg.toLowerCase(Locale.ROOT);
			if (theCase.mockMode() == MockFhirTerminologyServer.Mode.VALIDATE_MALFORMED_PARAMETERS
					&& theCase.messageSubstring().equals("result")) {
				assertTrue(
						lower.contains("result"),
						() -> theCase.filename() + " expected exception mentioning 'result', got: " + ex);
				return;
			}
			if (theCase.mockMode() == MockFhirTerminologyServer.Mode.VALIDATE_HTTP_500
					&& theCase.messageSubstring().equals("The Remote Terminology server")) {
				// HAPI may surface HTTP 500 as an exception rather than a validation issue.
				assertTrue(
						lower.contains("500") || lower.contains("internal") || msg.contains("Mock Tx"),
						() -> theCase.filename() + " expected HTTP 500-ish exception, got: " + ex);
				return;
			}
			throw ex;
		}

		List<ValidationIssueDto> issues = response.getIssues();

		if (ACCEPT_ALL_SENTINEL.equals(theCase.messageSubstring())) {
			boolean remoteFailure = issues.stream()
					.map(ValidationIssueDto::getMessage)
					.filter(m -> m != null)
					.anyMatch(m -> m.contains("The Remote Terminology server")
							&& m.toLowerCase(Locale.ROOT).contains("0000-0"));
			assertFalse(
					remoteFailure,
					() -> theCase.filename()
							+ " ACCEPT_ALL_CODES should not emit a remote failure for 0000-0. Issues:\n"
							+ CorpusTestSupport.describeIssues(issues)
							+ "\nRequests:\n"
							+ String.join("\n", ourMockTx.requestLog()));
			return;
		}

		if (EMPTY_SEARCH_NO_REMOTE_SENTINEL.equals(theCase.messageSubstring())
				|| UNRESOLVED_VS_SILENT_SENTINEL.equals(theCase.messageSubstring())) {
			boolean remoteWrapper = issues.stream()
					.map(ValidationIssueDto::getMessage)
					.filter(m -> m != null)
					.anyMatch(m -> m.contains("The Remote Terminology server"));
			assertFalse(
					remoteWrapper,
					() -> theCase.filename()
							+ " sentinel " + theCase.messageSubstring()
							+ " should not produce remote Tx wrappers. Issues:\n"
							+ CorpusTestSupport.describeIssues(issues)
							+ "\nRequests:\n"
							+ String.join("\n", ourMockTx.requestLog()));
			return;
		}

		long matchCount = issues.stream()
				.filter(i -> i.getMessage() != null && i.getMessage().contains(theCase.messageSubstring()))
				.count();
		assertTrue(
				matchCount >= theCase.minIssues(),
				() -> theCase.filename() + " expected >= " + theCase.minIssues()
						+ " issue(s) containing \"" + theCase.messageSubstring()
						+ "\", found " + matchCount + ". All issues:\n" + CorpusTestSupport.describeIssues(issues)
						+ "\nMock mode=" + theCase.mockMode() + " base=" + ourRemoteUrl
						+ "\nRequests:\n" + String.join("\n", ourMockTx.requestLog()));
	}

	@Test
	void expectations_coverEveryFixtureFile() throws IOException {
		CorpusTestSupport.assertFixturesMatchExpectations(
				CORPUS_DIR, corpusCases().map(Case::filename).distinct().toList());
	}

	@Test
	void mockServer_baseUrlIsHttpLocalhost() {
		assertTrue(ourRemoteUrl.startsWith("http://127.0.0.1:"));
		assertTrue(ourRemoteUrl.endsWith("/fhir"));
	}
}
