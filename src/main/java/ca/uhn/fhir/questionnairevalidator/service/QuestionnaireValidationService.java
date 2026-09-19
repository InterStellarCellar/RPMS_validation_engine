package ca.uhn.fhir.questionnairevalidator.service;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.context.support.IValidationSupport;
import ca.uhn.fhir.parser.DataFormatException;
import ca.uhn.fhir.parser.IParser;
import ca.uhn.fhir.questionnairevalidator.config.ValidationBeansConfig;
import ca.uhn.fhir.questionnairevalidator.dto.ValidateResponse;
import ca.uhn.fhir.questionnairevalidator.dto.ValidationIssueDto;
import ca.uhn.fhir.questionnairevalidator.service.CollectingParserErrorHandler.ParseError;
import ca.uhn.fhir.sl.cache.Cache;
import ca.uhn.fhir.sl.cache.CacheFactory;
import ca.uhn.fhir.validation.FhirValidator;
import ca.uhn.fhir.validation.ResultSeverityEnum;
import ca.uhn.fhir.validation.SingleValidationMessage;
import ca.uhn.fhir.validation.ValidationResult;
import org.hl7.fhir.common.hapi.validation.support.ValidationSupportChain;
import org.hl7.fhir.common.hapi.validation.validator.FhirInstanceValidator;
import org.hl7.fhir.instance.model.api.IBaseResource;
import org.hl7.fhir.r4.model.Questionnaire;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Validates a Questionnaire given as JSON text and reports every problem with its position in
 * that text.
 *
 * <p>The checks run in stages, and a failing stage stops the run because later stages would only
 * add knock-on errors:
 * <ol>
 *   <li>JSON syntax ({@link JsonSyntaxChecker})
 *   <li>FHIR parsing ({@link CollectingParserErrorHandler})
 *   <li>HAPI instance validation against the loaded profiles and terminology
 *   <li>the authoring-time validators in this package
 * </ol>
 */
@Service
public class QuestionnaireValidationService {

	private final FhirContext myFhirContext;
	private final ValidationSupportChain myLocalValidationSupportChain;
	/**
	 * One validator per terminology target (key "" = local only). {@link FhirValidator} and
	 * {@link FhirInstanceValidator} are thread-safe for concurrent reuse; building a new one per
	 * request (validator, support chain with its terminology cache, remote client) is slow.
	 * Bounded and expiring because the key is a caller-supplied URL: the host is allow-listed but
	 * the path and query are free, so an unbounded map could be grown by a client.
	 */
	private final Cache<String, FhirValidator> myValidators =
			CacheFactory.build(TimeUnit.HOURS.toMillis(1), 16);

	public QuestionnaireValidationService(
			FhirContext theFhirContext, ValidationSupportChain theLocalValidationSupportChain) {
		myFhirContext = theFhirContext;
		myLocalValidationSupportChain = theLocalValidationSupportChain;
	}

	/**
	 * @param theRemoteTerminologyUrl empty/null for local-only; otherwise FHIR Tx base URL
	 */
	public ValidateResponse validate(String theJson, String theRemoteTerminologyUrl) {
		// Syntax first, with an error-recovering checker: standard parsers (Jackson here, and
		// JSON.parse in the browser) abort at the first syntax error, so they can only ever
		// report one. This reports every independent syntax problem with its real position.
		List<ValidationIssueDto> jsonErrors = JsonSyntaxChecker.check(theJson);
		if (!jsonErrors.isEmpty()) {
			return failed(jsonErrors);
		}

		// Parse with a handler that collects ALL parse problems instead of aborting on the first
		// (StrictErrorHandler) or silently dropping values (LenientErrorHandler). If anything was
		// collected — or parsing still threw — report those errors, located in the raw JSON, and
		// stop: running instance validation on a partially-parsed resource would only add
		// misleading knock-on errors (e.g. "missing" elements whose values failed to parse).
		CollectingParserErrorHandler parseErrorHandler = new CollectingParserErrorHandler();
		IBaseResource resource = null;
		DataFormatException parseException = null;
		try {
			IParser parser = myFhirContext.newJsonParser();
			parser.setParserErrorHandler(parseErrorHandler);
			resource = parser.parseResource(theJson);
		} catch (DataFormatException e) {
			parseException = e;
		}

		List<ParseError> parseErrors = new ArrayList<>(parseErrorHandler.getErrors());
		if (parseException != null && !hasMessage(parseErrors, parseException.getMessage())) {
			parseErrors.add(CollectingParserErrorHandler.parseErrorFromException(parseException.getMessage()));
		}
		if (!parseErrors.isEmpty()) {
			return failed(new JsonElementLocator(theJson).toIssues(parseErrors));
		}

		if (resource == null) {
			return failed(errorAtStart("Could not parse resource", "FHIR parse"));
		}
		if (!"Questionnaire".equals(resource.fhirType())) {
			return failed(errorAtStart(
					"Expected resourceType Questionnaire, found: " + resource.fhirType(), "resourceType"));
		}

		FhirValidator validator = myValidators.get(
				theRemoteTerminologyUrl == null ? "" : theRemoteTerminologyUrl.trim(), this::newValidator);
		ValidationResult result = validator.validateWithResult(resource);

		List<ValidationIssueDto> issues = new ArrayList<>();
		for (SingleValidationMessage message : result.getMessages()) {
			issues.add(toDto(message));
		}
		issues = InvariantLocationEnricher.enrich(resource, theJson, issues);
		if (resource instanceof Questionnaire questionnaire) {
			issues.addAll(authoringIssues(questionnaire, theJson));
		}
		issues = IssueDeduplicator.dedupe(issues);

		ValidateResponse response = new ValidateResponse();
		response.setIssues(issues);
		response.setOk(result.isSuccessful() && !hasErrorOrFatal(issues));
		return response;
	}

	/** Drop cached validators (and their terminology result caches). Used by tests that change server behaviour. */
	void clearValidatorCache() {
		myValidators.invalidateAll();
	}

	private FhirValidator newValidator(String theRemoteTerminologyUrl) {
		IValidationSupport support = ValidationBeansConfig.withOptionalRemote(
				myFhirContext, myLocalValidationSupportChain, theRemoteTerminologyUrl);
		FhirValidator validator = myFhirContext.newValidator();
		FhirInstanceValidator instanceValidator = new FhirInstanceValidator(myFhirContext);
		instanceValidator.setValidationSupport(support);
		validator.registerValidatorModule(instanceValidator);
		return validator;
	}

	/** The checks HAPI does not do. The order here is the order the issues are reported in. */
	private List<ValidationIssueDto> authoringIssues(Questionnaire theQuestionnaire, String theJson) {
		List<ValidationIssueDto> issues = new ArrayList<>();
		issues.addAll(ExpressionFhirPathValidator.validate(theQuestionnaire, theJson, myFhirContext));
		issues.addAll(MonitoringExpressionUxValidator.validate(theQuestionnaire, theJson));
		issues.addAll(ObservationExtractValidator.validate(theQuestionnaire, theJson));
		issues.addAll(RangeAndUnitSafetyValidator.validate(theQuestionnaire, theJson, myLocalValidationSupportChain));
		issues.addAll(CodingTrendabilityValidator.validate(theQuestionnaire, theJson));
		issues.addAll(TypeConsistencyValidator.validate(theQuestionnaire, theJson));
		return issues;
	}

	private static boolean hasMessage(List<ParseError> theErrors, String theMessage) {
		return theMessage != null && theErrors.stream().anyMatch(error -> theMessage.equals(error.message()));
	}

	private static ValidateResponse failed(List<ValidationIssueDto> theIssues) {
		ValidateResponse response = new ValidateResponse();
		response.setIssues(theIssues);
		response.setOk(false);
		return response;
	}

	/** A single error that has no better position than the start of the document. */
	private static List<ValidationIssueDto> errorAtStart(String theMessage, String theLocation) {
		ValidationIssueDto dto = new ValidationIssueDto();
		dto.setSeverity(ResultSeverityEnum.ERROR.getCode());
		dto.setMessage(theMessage);
		dto.setLine(1);
		dto.setColumn(1);
		dto.setLocation(theLocation);
		List<ValidationIssueDto> issues = new ArrayList<>();
		issues.add(dto);
		return issues;
	}

	private static boolean hasErrorOrFatal(List<ValidationIssueDto> theIssues) {
		for (ValidationIssueDto issue : theIssues) {
			String severity = issue.getSeverity();
			if ("error".equalsIgnoreCase(severity) || "fatal".equalsIgnoreCase(severity)) {
				return true;
			}
		}
		return false;
	}

	private static ValidationIssueDto toDto(SingleValidationMessage theMessage) {
		ValidationIssueDto dto = new ValidationIssueDto();
		if (theMessage.getSeverity() != null) {
			dto.setSeverity(theMessage.getSeverity().getCode());
		}
		dto.setMessage(theMessage.getMessage());
		dto.setLine(theMessage.getLocationLine());
		dto.setColumn(theMessage.getLocationCol());
		dto.setLocation(theMessage.getLocationString());
		return dto;
	}
}
