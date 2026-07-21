package ca.uhn.fhir.questionnairevalidator.service;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.fhirpath.IFhirPath;
import ca.uhn.fhir.questionnairevalidator.dto.ValidationIssueDto;
import ca.uhn.fhir.validation.ResultSeverityEnum;
import org.hl7.fhir.r4.model.Base;
import org.hl7.fhir.r4.model.CodeType;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.DomainResource;
import org.hl7.fhir.r4.model.Element;
import org.hl7.fhir.r4.model.Expression;
import org.hl7.fhir.r4.model.Extension;
import org.hl7.fhir.r4.model.IdType;
import org.hl7.fhir.r4.model.Questionnaire;
import org.hl7.fhir.r4.model.Resource;
import org.hl7.fhir.r4.model.StringType;
import org.hl7.fhir.r4.model.Type;
import org.hl7.fhir.r4.model.UriType;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static ca.uhn.fhir.questionnairevalidator.service.ValidatorSupport.LINK_ID_LITERAL;
import static ca.uhn.fhir.questionnairevalidator.service.ValidatorSupport.newIssue;

/**
 * Authoring-time checks for embedded FHIRPath on a Questionnaire: parse
 * {@code text/fhirpath} (and implied-FHIRPath strings), plus static smells
 * (variable self-reference, unknown {@code linkId} literals, undeclared {@code %} vars).
 *
 * <p>Does not compile CQL, execute {@code application/x-fhir-query}, or evaluate
 * expressions against a QuestionnaireResponse.
 */
class ExpressionFhirPathValidator {

	static final String LANG_FHIRPATH = "text/fhirpath";
	static final String LANG_CQL = "text/cql";
	static final String LANG_FHIR_QUERY = "application/x-fhir-query";

	/** Extract extensions whose string-valued slices below hold FHIRPath. */
	private static final Set<String> EXTRACT_PARENT_URLS = Set.of(
			ExtensionUrls.DEFINITION_EXTRACT, ExtensionUrls.TEMPLATE_EXTRACT, ExtensionUrls.OBSERVATION_EXTRACT_ENTRY);

	private static final Set<String> EXTRACT_SLICE_NAMES = Set.of(
			"fullUrl", "ifNoneMatch", "ifModifiedSince", "ifMatch", "ifNoneExist", "resourceId");

	/** Monitoring UX expression sites: unknown linkId literals are errors (not warnings). */
	private static final Set<String> ESCALATED_LINK_ID_URLS = Set.of(
			ExtensionUrls.CALCULATED_EXPRESSION,
			ExtensionUrls.ENABLE_WHEN_EXPRESSION,
			ExtensionUrls.INITIAL_EXPRESSION);

	/** Always-legal FHIRPath / SDC environment names (no leading %). */
	private static final Set<String> BUILTIN_ENV = Set.of(
			"resource",
			"rootResource",
			"context",
			"factory",
			"terminologies",
			"questionnaire",
			"qitem",
			"patient",
			"encounter",
			"location",
			"user",
			"study",
			"healthCareService",
			"ucum",
			"sct",
			"loinc",
			"today",
			"now");

	private static final Pattern ENV_VAR = Pattern.compile("%([A-Za-z_][A-Za-z0-9_]*)");

	/** HAPI's parse error for the FHIRPath functions SDC adds on top of the base language. */
	private static final Pattern SDC_CUSTOM_FUNCTION =
			Pattern.compile("The name (weight|ordinal|answers|sum) is not a valid function name");

	private final IFhirPath myFhirPath;
	private final JsonElementLocator myLocator;
	private final Set<String> myLinkIds = new LinkedHashSet<>();
	private final Set<String> myDeclaredEnv = new LinkedHashSet<>(BUILTIN_ENV);
	private final List<ValidationIssueDto> myIssues = new ArrayList<>();

	private ExpressionFhirPathValidator(FhirContext theFhirContext, String theJson) {
		myFhirPath = theFhirContext.newFhirPath();
		myLocator = new JsonElementLocator(theJson);
	}

	static List<ValidationIssueDto> validate(
			Questionnaire theQuestionnaire, String theJson, FhirContext theFhirContext) {
		ExpressionFhirPathValidator validator = new ExpressionFhirPathValidator(theFhirContext, theJson);
		validator.collectContext(theQuestionnaire);
		validator.walkQuestionnaire(theQuestionnaire);
		return validator.myIssues;
	}

	/** Gathers every linkId and every environment variable name the Questionnaire declares. */
	private void collectContext(Questionnaire theQuestionnaire) {
		collectLinkIds(theQuestionnaire.getItem());
		collectDeclaredFromExtensions(theQuestionnaire.getExtension());
		collectDeclaredFromExtensions(theQuestionnaire.getModifierExtension());
		collectDeclaredFromItems(theQuestionnaire.getItem());
		for (Resource resource : theQuestionnaire.getContained()) {
			if (resource instanceof DomainResource domain) {
				collectDeclaredFromExtensions(domain.getExtension());
				collectDeclaredFromExtensions(domain.getModifierExtension());
			}
		}
	}

	private void collectLinkIds(List<Questionnaire.QuestionnaireItemComponent> theItems) {
		for (Questionnaire.QuestionnaireItemComponent item : theItems) {
			if (item.hasLinkId()) {
				myLinkIds.add(item.getLinkId());
			}
			collectLinkIds(item.getItem());
		}
	}

	private void collectDeclaredFromItems(List<Questionnaire.QuestionnaireItemComponent> theItems) {
		for (Questionnaire.QuestionnaireItemComponent item : theItems) {
			collectDeclaredFromExtensions(item.getExtension());
			collectDeclaredFromExtensions(item.getModifierExtension());
			for (Questionnaire.QuestionnaireItemAnswerOptionComponent option : item.getAnswerOption()) {
				collectDeclaredFromExtensions(option.getExtension());
			}
			for (Questionnaire.QuestionnaireItemInitialComponent initial : item.getInitial()) {
				collectDeclaredFromExtensions(initial.getExtension());
			}
			for (Questionnaire.QuestionnaireItemEnableWhenComponent enableWhen : item.getEnableWhen()) {
				collectDeclaredFromExtensions(enableWhen.getExtension());
			}
			collectDeclaredFromItems(item.getItem());
		}
	}

	private void collectDeclaredFromExtensions(List<Extension> theExtensions) {
		for (Extension extension : theExtensions) {
			String url = extension.getUrl();
			if (ExtensionUrls.LAUNCH_CONTEXT.equals(url)) {
				for (Extension child : extension.getExtension()) {
					if (isRelativeSlice(child.getUrl(), "name")
							&& child.getValue() instanceof Coding coding
							&& coding.hasCode()) {
						myDeclaredEnv.add(coding.getCode());
					}
				}
			}
			if (ExtensionUrls.ASSEMBLE_CONTEXT.equals(url) || ExtensionUrls.EXTRACT_ALLOCATE_ID.equals(url)) {
				addPrimitiveName(extension.getValue());
			}
			// Any named Expression (a variable, but also e.g. a named calculatedExpression) declares its name.
			if (extension.getValue() instanceof Expression expression && expression.hasName()) {
				myDeclaredEnv.add(expression.getName());
			}
			collectDeclaredFromExtensions(extension.getExtension());
		}
	}

	private void addPrimitiveName(Type theValue) {
		if (theValue instanceof StringType stringType && stringType.hasValue()) {
			myDeclaredEnv.add(stringType.getValue());
		} else if (theValue instanceof IdType idType && idType.hasValue()) {
			myDeclaredEnv.add(idType.getValue());
		} else if (theValue instanceof CodeType codeType && codeType.hasValue()) {
			myDeclaredEnv.add(codeType.getValue());
		} else if (theValue instanceof UriType uriType && uriType.hasValue()) {
			myDeclaredEnv.add(uriType.getValue());
		}
	}

	private void walkQuestionnaire(Questionnaire theQuestionnaire) {
		walkExtensions(theQuestionnaire.getExtension(), "Questionnaire", "extension");
		walkExtensions(theQuestionnaire.getModifierExtension(), "Questionnaire", "modifierExtension");
		walkItems(theQuestionnaire.getItem(), "Questionnaire");
		List<Resource> contained = theQuestionnaire.getContained();
		for (int i = 0; i < contained.size(); i++) {
			Resource resource = contained.get(i);
			if (resource instanceof DomainResource domain) {
				String base = "Questionnaire.contained[" + i + "]";
				walkExtensions(domain.getExtension(), base, "extension");
				walkExtensions(domain.getModifierExtension(), base, "modifierExtension");
			}
		}
	}

	private void walkItems(List<Questionnaire.QuestionnaireItemComponent> theItems, String theParentPath) {
		for (int i = 0; i < theItems.size(); i++) {
			Questionnaire.QuestionnaireItemComponent item = theItems.get(i);
			String path = theParentPath + ".item[" + i + "]";
			walkExtensions(item.getExtension(), path, "extension");
			walkExtensions(item.getModifierExtension(), path, "modifierExtension");
			walkBackboneExtensions(item.getAnswerOption(), path, "answerOption");
			walkBackboneExtensions(item.getInitial(), path, "initial");
			walkBackboneExtensions(item.getEnableWhen(), path, "enableWhen");
			walkBackboneExtensions(item.getCode(), path, "code");
			walkItems(item.getItem(), path);
		}
	}

	private void walkBackboneExtensions(List<? extends Base> theElements, String theParentPath, String theField) {
		for (int i = 0; i < theElements.size(); i++) {
			Base element = theElements.get(i);
			if (element instanceof Element typed) {
				walkExtensions(typed.getExtension(), theParentPath + "." + theField + "[" + i + "]", "extension");
			}
		}
	}

	private void walkExtensions(List<Extension> theExtensions, String theParentPath, String theField) {
		for (int i = 0; i < theExtensions.size(); i++) {
			handleExtension(theExtensions.get(i), theParentPath + "." + theField + "[" + i + "]", null);
		}
	}

	private void handleExtension(Extension theExtension, String thePath, String theParentUrl) {
		String url = theExtension.getUrl() == null ? "" : theExtension.getUrl();
		Type value = theExtension.getValue();
		if (value instanceof Expression expression) {
			handleExpression(expression, url, thePath + ".valueExpression");
		} else if (value instanceof StringType stringType && isImpliedFhirPathString(url, theParentUrl)) {
			handleFhirPathString(stringType.getValue(), labelUrl(url, theParentUrl), thePath + ".valueString");
		}

		List<Extension> nested = theExtension.getExtension();
		for (int i = 0; i < nested.size(); i++) {
			handleExtension(nested.get(i), thePath + ".extension[" + i + "]", url);
		}
	}

	private void handleExpression(Expression theExpression, String theUrl, String theValuePath) {
		String language = theExpression.hasLanguage() ? theExpression.getLanguage().trim() : "";
		if (!language.isEmpty() && !LANG_FHIRPATH.equals(language)) {
			addIssue(
					ResultSeverityEnum.INFORMATION,
					"Expression language '" + language + "' is not validated at authoring time",
					theValuePath + ".language",
					language);
			return;
		}

		boolean hasExpression = theExpression.hasExpression() && !theExpression.getExpression().isBlank();
		if (!hasExpression) {
			if (!theExpression.hasReference()) {
				addIssue(
						ResultSeverityEnum.ERROR,
						"Missing FHIRPath in " + shortName(theUrl),
						theValuePath + ".expression",
						null);
			}
			return;
		}

		String expr = theExpression.getExpression();
		String label = shortName(theUrl);
		String exprPath = theValuePath + ".expression";
		parseFhirPath(expr, label, exprPath);

		if (ExtensionUrls.VARIABLE.equals(theUrl) && theExpression.hasName()) {
			checkVariableSelfReference(theExpression.getName(), expr, exprPath);
		}
		checkUnknownLinkIds(expr, exprPath, theUrl);
		checkUndeclaredEnv(expr, exprPath);
	}

	private void handleFhirPathString(String theExpr, String theUrl, String thePath) {
		if (theExpr == null || theExpr.isBlank()) {
			addIssue(ResultSeverityEnum.ERROR, "Missing FHIRPath in " + shortName(theUrl), thePath, theExpr);
			return;
		}
		parseFhirPath(theExpr, shortName(theUrl), thePath);
		checkUnknownLinkIds(theExpr, thePath, theUrl);
		checkUndeclaredEnv(theExpr, thePath);
	}

	private void parseFhirPath(String theExpr, String theLabel, String thePath) {
		try {
			myFhirPath.parse(theExpr);
		} catch (Throwable t) {
			String detail = t.getMessage();
			if (detail == null || detail.isBlank()) {
				detail = t.getClass().getSimpleName();
			}
			Matcher sdcFunction = SDC_CUSTOM_FUNCTION.matcher(detail);
			if (sdcFunction.find()) {
				// SDC defines these FHIRPath functions; HAPI's parser does not know them, so the
				// expression cannot be checked here. Say so instead of reporting a false error.
				addIssue(
						ResultSeverityEnum.INFORMATION,
						"SDC function " + sdcFunction.group(1) + "() in " + theLabel
								+ " is not checked (not supported by the FHIRPath parser)",
						thePath,
						theExpr);
				return;
			}
			addIssue(ResultSeverityEnum.ERROR, "Invalid FHIRPath in " + theLabel + ": " + detail, thePath, theExpr);
		}
	}

	private void checkVariableSelfReference(String theName, String theExpr, String thePath) {
		Pattern self = Pattern.compile("%" + Pattern.quote(theName) + "(?![A-Za-z0-9_])");
		if (self.matcher(theExpr).find()) {
			addIssue(
					ResultSeverityEnum.ERROR,
					"Variable '" + theName + "' refers to itself in its FHIRPath expression",
					thePath,
					theExpr);
		}
	}

	private void checkUnknownLinkIds(String theExpr, String thePath, String theExtensionUrl) {
		ResultSeverityEnum severity = escalateUnknownLinkId(theExtensionUrl)
				? ResultSeverityEnum.ERROR
				: ResultSeverityEnum.WARNING;
		Matcher matcher = LINK_ID_LITERAL.matcher(theExpr);
		Set<String> seen = new LinkedHashSet<>();
		while (matcher.find()) {
			String linkId = matcher.group(1);
			if (seen.add(linkId) && !myLinkIds.contains(linkId)) {
				addIssue(
						severity,
						"FHIRPath references unknown linkId '" + linkId + "'",
						thePath,
						theExpr);
			}
		}
	}

	static boolean escalateUnknownLinkId(String theExtensionUrl) {
		return theExtensionUrl != null && ESCALATED_LINK_ID_URLS.contains(theExtensionUrl);
	}

	private void checkUndeclaredEnv(String theExpr, String thePath) {
		Matcher matcher = ENV_VAR.matcher(theExpr);
		Set<String> seen = new LinkedHashSet<>();
		while (matcher.find()) {
			String name = matcher.group(1);
			if (seen.add(name) && !myDeclaredEnv.contains(name)) {
				addIssue(
						ResultSeverityEnum.WARNING,
						"FHIRPath references undeclared environment variable '%" + name + "'",
						thePath,
						theExpr);
			}
		}
	}

	private void addIssue(ResultSeverityEnum theSeverity, String theMessage, String thePath, String theValue) {
		myIssues.add(newIssue(myLocator, theSeverity, theMessage, thePath, theValue));
	}

	/** String-valued extensions that SDC defines as FHIRPath even though they are not Expressions. */
	private static boolean isImpliedFhirPathString(String theUrl, String theParentUrl) {
		if (ExtensionUrls.TEMPLATE_EXTRACT_VALUE.equals(theUrl)
				|| ExtensionUrls.TEMPLATE_EXTRACT_CONTEXT.equals(theUrl)) {
			return true;
		}
		if (ExtensionUrls.CONSTRAINT.equals(theParentUrl) && isRelativeSlice(theUrl, "expression")) {
			return true;
		}
		if (theParentUrl != null && EXTRACT_PARENT_URLS.contains(theParentUrl)) {
			return EXTRACT_SLICE_NAMES.contains(sliceName(theUrl));
		}
		return false;
	}

	/** True when the extension URL names the given slice, written bare, as {@code .../name} or as {@code ...#name}. */
	private static boolean isRelativeSlice(String theUrl, String theSlice) {
		if (theUrl == null || theUrl.isBlank()) {
			return false;
		}
		return theSlice.equals(theUrl)
				|| theUrl.endsWith("/" + theSlice)
				|| theUrl.endsWith("#" + theSlice);
	}

	/** The part of the URL after the last {@code #} or {@code /}. */
	private static String sliceName(String theUrl) {
		if (theUrl == null) {
			return "";
		}
		int hash = theUrl.lastIndexOf('#');
		if (hash >= 0 && hash < theUrl.length() - 1) {
			return theUrl.substring(hash + 1);
		}
		int slash = theUrl.lastIndexOf('/');
		return slash >= 0 ? theUrl.substring(slash + 1) : theUrl;
	}

	/** The URL to name in messages: a nested slice is reported under its parent extension. */
	private static String labelUrl(String theUrl, String theParentUrl) {
		if (theUrl != null && theUrl.contains("StructureDefinition/")) {
			return theUrl;
		}
		if (theParentUrl != null && !theParentUrl.isBlank()) {
			return theParentUrl;
		}
		return theUrl;
	}

	/** Human-readable extension name for messages, e.g. {@code calculatedExpression}. */
	static String shortName(String theUrl) {
		if (theUrl == null || theUrl.isBlank()) {
			return "expression";
		}
		String last = sliceName(theUrl);
		if (last.startsWith("sdc-questionnaire-")) {
			return last.substring("sdc-questionnaire-".length());
		}
		if (last.startsWith("questionnaire-")) {
			return last.substring("questionnaire-".length());
		}
		return last;
	}

	static boolean isSkippedLanguage(String theLanguage) {
		if (theLanguage == null) {
			return false;
		}
		String language = theLanguage.trim().toLowerCase(Locale.ROOT);
		return LANG_CQL.equals(language) || LANG_FHIR_QUERY.equals(language);
	}
}
