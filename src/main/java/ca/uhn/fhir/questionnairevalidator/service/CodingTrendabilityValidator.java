package ca.uhn.fhir.questionnairevalidator.service;

import ca.uhn.fhir.questionnairevalidator.dto.ValidationIssueDto;
import ca.uhn.fhir.validation.ResultSeverityEnum;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.Expression;
import org.hl7.fhir.r4.model.Extension;
import org.hl7.fhir.r4.model.Questionnaire;

import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;

import static ca.uhn.fhir.questionnairevalidator.service.ValidatorSupport.LINK_ID_LITERAL;
import static ca.uhn.fhir.questionnairevalidator.service.ValidatorSupport.expressionExt;
import static ca.uhn.fhir.questionnairevalidator.service.ValidatorSupport.isFhirPathWithText;
import static ca.uhn.fhir.questionnairevalidator.service.ValidatorSupport.newIssue;

/**
 * Authoring-time coding / terminology checks for trendable Questionnaire items.
 *
 * <p>Requiring {@code item.code} on value-producing items is gated on monitoring
 * intent (versioned {@code url}+{@code version}, observation extract / link-period
 * extensions, or a scoring {@code calculatedExpression}). Incomplete and example
 * Codings are always checked when present. Does not look up codes on a terminology
 * server.
 */
class CodingTrendabilityValidator {

	static final String MSG_MISSING_ITEM_CODE = "value-producing item requires item.code";
	static final String MSG_CODING_INCOMPLETE = "Coding must include both system and code";
	static final String MSG_EXAMPLE_SYSTEM = "example CodeSystem is not a stable coded identity";
	static final String MSG_MISSING_ORDINAL = "scored choice answerOption requires ordinalValue or itemWeight";

	private final JsonElementLocator myLocator;
	private final List<ValidationIssueDto> myIssues = new ArrayList<>();
	private final List<ItemSite> mySites;
	private final Map<String, ItemSite> myByLinkId;
	private final boolean myRequireItemCode;
	private final ResultSeverityEnum myItemCodeSeverity;

	private CodingTrendabilityValidator(Questionnaire theQuestionnaire, String theJson) {
		myLocator = new JsonElementLocator(theJson);
		mySites = ItemSite.collect(theQuestionnaire);
		myByLinkId = ItemSite.byLinkId(mySites);
		myRequireItemCode = hasMonitoringIntent(theQuestionnaire);
		// url+version alone is how every published Questionnaire looks, not an RPM signal: warn only.
		// Observation-extract extensions or ordinal scoring are explicit monitoring intent: error.
		myItemCodeSeverity = hasStrongMonitoringIntent(theQuestionnaire)
				? ResultSeverityEnum.ERROR
				: ResultSeverityEnum.WARNING;
	}

	static List<ValidationIssueDto> validate(Questionnaire theQuestionnaire, String theJson) {
		CodingTrendabilityValidator validator = new CodingTrendabilityValidator(theQuestionnaire, theJson);
		for (ItemSite site : validator.mySites) {
			validator.applyItemCodingRules(site);
		}
		validator.applyOrdinalScoring();
		return validator.myIssues;
	}

	/**
	 * Monitoring / longitudinal authoring signals that make stable {@code item.code}
	 * mandatory on value-producing questions.
	 */
	static boolean hasMonitoringIntent(Questionnaire theQuestionnaire) {
		if (theQuestionnaire == null) {
			return false;
		}
		boolean hasUrl = theQuestionnaire.hasUrl() && !theQuestionnaire.getUrl().isBlank();
		boolean hasVersion = theQuestionnaire.hasVersion() && !theQuestionnaire.getVersion().isBlank();
		if (hasUrl && hasVersion) {
			return true;
		}
		if (hasMonitoringExtension(theQuestionnaire.getExtension())) {
			return true;
		}
		return hasMonitoringIntentInItems(theQuestionnaire.getItem());
	}

	/** Monitoring intent from extensions or scoring expressions, ignoring the weak url+version signal. */
	static boolean hasStrongMonitoringIntent(Questionnaire theQuestionnaire) {
		return theQuestionnaire != null
				&& (hasMonitoringExtension(theQuestionnaire.getExtension())
						|| hasMonitoringIntentInItems(theQuestionnaire.getItem()));
	}

	private static boolean hasMonitoringIntentInItems(List<Questionnaire.QuestionnaireItemComponent> theItems) {
		for (Questionnaire.QuestionnaireItemComponent item : theItems) {
			if (item == null) {
				continue;
			}
			if (hasMonitoringExtension(item.getExtension())) {
				return true;
			}
			Expression expression = expressionExt(item, ExtensionUrls.CALCULATED_EXPRESSION);
			if (expression != null
					&& isFhirPathWithText(expression)
					&& looksLikeOrdinalScoring(expression.getExpression())) {
				return true;
			}
			if (hasMonitoringIntentInItems(item.getItem())) {
				return true;
			}
		}
		return false;
	}

	private static boolean hasMonitoringExtension(List<Extension> theExtensions) {
		for (Extension extension : theExtensions) {
			if (extension == null) {
				continue;
			}
			String url = extension.getUrl();
			if (ExtensionUrls.OBSERVATION_EXTRACT.equals(url)
					|| ExtensionUrls.OBSERVATION_LINK_PERIOD.equals(url)
					|| ExtensionUrls.OBSERVATION_EXTRACT_CATEGORY.equals(url)) {
				return true;
			}
		}
		return false;
	}

	private void applyItemCodingRules(ItemSite theSite) {
		Questionnaire.QuestionnaireItemComponent item = theSite.item();
		boolean valueProducing = isValueProducing(item);

		List<Coding> codes = item.getCode();
		boolean hasUsable = false;
		for (int i = 0; i < codes.size(); i++) {
			Coding coding = codes.get(i);
			if (coding == null) {
				continue;
			}
			String codingPath = theSite.path() + ".code[" + i + "]";
			if (applyCodingShape(coding, codingPath)) {
				hasUsable = true;
			}
		}
		if (myRequireItemCode && valueProducing && !hasUsable) {
			addIssue(
					myItemCodeSeverity,
					MSG_MISSING_ITEM_CODE,
					theSite.path() + (item.hasLinkId() ? ".linkId" : ""),
					item.hasLinkId() ? item.getLinkId() : null);
		}

		List<Questionnaire.QuestionnaireItemAnswerOptionComponent> options = item.getAnswerOption();
		for (int i = 0; i < options.size(); i++) {
			Questionnaire.QuestionnaireItemAnswerOptionComponent option = options.get(i);
			if (option == null || !option.hasValueCoding()) {
				continue;
			}
			applyCodingShape(option.getValueCoding(), theSite.path() + ".answerOption[" + i + "].valueCoding");
		}
	}

	/**
	 * @return true when the coding has both system and code (after reporting issues)
	 */
	private boolean applyCodingShape(Coding theCoding, String thePath) {
		String system = theCoding.getSystem();
		String code = theCoding.getCode();
		boolean blankSystem = system == null || system.isBlank();
		boolean blankCode = code == null || code.isBlank();
		if (blankSystem || blankCode) {
			addIssue(ResultSeverityEnum.ERROR, MSG_CODING_INCOMPLETE, thePath, blankCode ? system : code);
			return false;
		}
		if (isExampleSystem(system)) {
			addIssue(ResultSeverityEnum.ERROR, MSG_EXAMPLE_SYSTEM, thePath + ".system", system);
		}
		return true;
	}

	private void applyOrdinalScoring() {
		for (ItemSite site : mySites) {
			Expression expression = expressionExt(site.item(), ExtensionUrls.CALCULATED_EXPRESSION);
			if (expression == null || !isFhirPathWithText(expression)) {
				continue;
			}
			String expr = expression.getExpression();
			if (!looksLikeOrdinalScoring(expr)) {
				continue;
			}
			Set<String> referenced = extractLinkIds(expr);
			if (referenced.isEmpty()) {
				checkSiblingChoices(site);
			} else {
				for (String linkId : referenced) {
					ItemSite target = myByLinkId.get(linkId);
					if (target != null) {
						checkChoiceOrdinals(target);
					}
				}
			}
		}
	}

	private void checkSiblingChoices(ItemSite theCalcSite) {
		for (ItemSite site : mySites) {
			if (site == theCalcSite) {
				continue;
			}
			if (!theCalcSite.parentPath().equals(site.parentPath())) {
				continue;
			}
			checkChoiceOrdinals(site);
		}
	}

	private void checkChoiceOrdinals(ItemSite theSite) {
		if (!isChoice(theSite.item())) {
			return;
		}
		List<Questionnaire.QuestionnaireItemAnswerOptionComponent> options = theSite.item().getAnswerOption();
		if (options.isEmpty()) {
			return;
		}
		for (int i = 0; i < options.size(); i++) {
			Questionnaire.QuestionnaireItemAnswerOptionComponent option = options.get(i);
			if (option == null || hasOrdinalOrWeight(option)) {
				continue;
			}
			addIssue(
					ResultSeverityEnum.ERROR,
					MSG_MISSING_ORDINAL,
					theSite.path() + ".answerOption[" + i + "]",
					theSite.item().hasLinkId() ? theSite.item().getLinkId() : null);
		}
	}

	private static boolean looksLikeOrdinalScoring(String theExpression) {
		if (ScoringExpressionHints.looksLikeOrdinalScoring(theExpression)) {
			return true;
		}
		if (theExpression == null || theExpression.isBlank()) {
			return false;
		}
		// Also treat linkId='…' references as scoring context for ordinal checks.
		return LINK_ID_LITERAL.matcher(theExpression).find();
	}

	private static Set<String> extractLinkIds(String theExpression) {
		Set<String> out = new LinkedHashSet<>();
		Matcher matcher = LINK_ID_LITERAL.matcher(theExpression);
		while (matcher.find()) {
			out.add(matcher.group(1));
		}
		return out;
	}

	private static boolean hasOrdinalOrWeight(Questionnaire.QuestionnaireItemAnswerOptionComponent theOption) {
		for (Extension extension : theOption.getExtension()) {
			String url = extension.getUrl();
			if (url == null) {
				continue;
			}
			if (ExtensionUrls.ORDINAL_VALUE.equals(url)
					|| ExtensionUrls.ITEM_WEIGHT.equals(url)
					|| ExtensionUrls.SDC_ITEM_WEIGHT.equals(url)
					|| url.endsWith("/ordinalValue")
					|| url.endsWith("/itemWeight")) {
				return true;
			}
		}
		return false;
	}

	static boolean isExampleSystem(String theSystem) {
		if (theSystem == null || theSystem.isBlank()) {
			return false;
		}
		String host = hostOf(theSystem);
		if (host == null || host.isBlank()) {
			String lower = theSystem.toLowerCase(Locale.ROOT);
			return lower.contains("example.org") || lower.contains("example.com");
		}
		String lower = host.toLowerCase(Locale.ROOT);
		return "example.org".equals(lower)
				|| lower.endsWith(".example.org")
				|| "example.com".equals(lower)
				|| lower.endsWith(".example.com");
	}

	private static String hostOf(String theSystem) {
		try {
			URI uri = URI.create(theSystem.trim());
			return uri.getHost();
		} catch (IllegalArgumentException e) {
			return null;
		}
	}

	private static boolean isValueProducing(Questionnaire.QuestionnaireItemComponent theItem) {
		Questionnaire.QuestionnaireItemType type = theItem.getType();
		return type != Questionnaire.QuestionnaireItemType.GROUP
				&& type != Questionnaire.QuestionnaireItemType.DISPLAY;
	}

	private static boolean isChoice(Questionnaire.QuestionnaireItemComponent theItem) {
		Questionnaire.QuestionnaireItemType type = theItem.getType();
		return type == Questionnaire.QuestionnaireItemType.CHOICE
				|| type == Questionnaire.QuestionnaireItemType.OPENCHOICE;
	}

	private void addIssue(ResultSeverityEnum theSeverity, String theMessage, String thePath, String theValue) {
		myIssues.add(newIssue(myLocator, theSeverity, theMessage, thePath, theValue));
	}
}
