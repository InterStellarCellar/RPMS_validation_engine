package ca.uhn.fhir.questionnairevalidator.service;

import ca.uhn.fhir.questionnairevalidator.dto.ValidationIssueDto;
import ca.uhn.fhir.validation.ResultSeverityEnum;
import org.hl7.fhir.r4.model.BooleanType;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.DateTimeType;
import org.hl7.fhir.r4.model.DateType;
import org.hl7.fhir.r4.model.DecimalType;
import org.hl7.fhir.r4.model.Extension;
import org.hl7.fhir.r4.model.IntegerType;
import org.hl7.fhir.r4.model.Quantity;
import org.hl7.fhir.r4.model.Questionnaire;
import org.hl7.fhir.r4.model.Reference;
import org.hl7.fhir.r4.model.StringType;
import org.hl7.fhir.r4.model.TimeType;
import org.hl7.fhir.r4.model.Type;
import org.hl7.fhir.r4.model.UriType;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static ca.uhn.fhir.questionnairevalidator.service.ValidatorSupport.newIssue;

/**
 * Authoring-time type-agreement checks: {@code answerOption} / {@code initial} /
 * {@code enableWhen.answer[x]} / {@code minValue}/{@code maxValue} vs {@code item.type},
 * and multiple {@code initialSelected} without {@code repeats}.
 *
 * <p>Always-on (no profile gate). FHIR detailed descriptions require answer/initial
 * value types to agree with {@code item.type}; HAPI does not enforce this as errors.
 */
class TypeConsistencyValidator {

	static final String MSG_ANSWER_OPTION_TYPE = "answerOption value type does not match item.type";
	static final String MSG_INITIAL_TYPE = "initial value type does not match item.type";
	static final String MSG_ENABLE_WHEN_ANSWER_TYPE =
			"enableWhen answer type does not match question item.type";
	static final String MSG_MIN_MAX_TYPE = "minValue/maxValue type does not match item.type";
	static final String MSG_INITIAL_SELECTED = "multiple initialSelected requires repeats";

	private final JsonElementLocator myLocator;
	private final List<ValidationIssueDto> myIssues = new ArrayList<>();
	private final List<ItemSite> mySites;
	private final Map<String, ItemSite> myByLinkId;

	private TypeConsistencyValidator(Questionnaire theQuestionnaire, String theJson) {
		myLocator = new JsonElementLocator(theJson);
		mySites = ItemSite.collect(theQuestionnaire);
		myByLinkId = ItemSite.byLinkId(mySites);
	}

	static List<ValidationIssueDto> validate(Questionnaire theQuestionnaire, String theJson) {
		TypeConsistencyValidator validator = new TypeConsistencyValidator(theQuestionnaire, theJson);
		for (ItemSite site : validator.mySites) {
			validator.applyAnswerOptionTypes(site);
			validator.applyInitialTypes(site);
			validator.applyEnableWhenAnswerTypes(site);
			validator.applyMinMaxTypes(site);
			validator.applyInitialSelected(site);
		}
		return validator.myIssues;
	}

	private void applyAnswerOptionTypes(ItemSite theSite) {
		List<Questionnaire.QuestionnaireItemAnswerOptionComponent> options = theSite.item().getAnswerOption();
		for (int i = 0; i < options.size(); i++) {
			Type value = options.get(i).getValue();
			if (value == null) {
				continue;
			}
			if (!valueMatchesItemType(value, theSite.item().getType(), true)) {
				addIssue(
						ResultSeverityEnum.ERROR,
						MSG_ANSWER_OPTION_TYPE,
						theSite.path() + ".answerOption[" + i + "]",
						value.fhirType());
			}
		}
	}

	private void applyInitialTypes(ItemSite theSite) {
		List<Questionnaire.QuestionnaireItemInitialComponent> initials = theSite.item().getInitial();
		for (int i = 0; i < initials.size(); i++) {
			Type value = initials.get(i).getValue();
			if (value == null) {
				continue;
			}
			if (!valueMatchesItemType(value, theSite.item().getType(), false)) {
				addIssue(
						ResultSeverityEnum.ERROR,
						MSG_INITIAL_TYPE,
						theSite.path() + ".initial[" + i + "]",
						value.fhirType());
			}
		}
	}

	private void applyEnableWhenAnswerTypes(ItemSite theSite) {
		List<Questionnaire.QuestionnaireItemEnableWhenComponent> enableWhens = theSite.item().getEnableWhen();
		for (int i = 0; i < enableWhens.size(); i++) {
			Questionnaire.QuestionnaireItemEnableWhenComponent ew = enableWhens.get(i);
			if (ew.getOperator() == Questionnaire.QuestionnaireItemOperator.EXISTS) {
				continue;
			}
			if (!ew.hasQuestion() || ew.getQuestion().isBlank()) {
				continue;
			}
			ItemSite target = myByLinkId.get(ew.getQuestion());
			if (target == null || !target.item().hasType()) {
				continue;
			}
			Type answer = ew.getAnswer();
			if (answer == null) {
				continue;
			}
			if (!valueMatchesItemType(answer, target.item().getType(), false)) {
				addIssue(
						ResultSeverityEnum.ERROR,
						MSG_ENABLE_WHEN_ANSWER_TYPE,
						theSite.path() + ".enableWhen[" + i + "]",
						answer.fhirType());
			}
		}
	}

	private void applyMinMaxTypes(ItemSite theSite) {
		checkBoundExt(theSite, ExtensionUrls.MIN_VALUE);
		checkBoundExt(theSite, ExtensionUrls.MAX_VALUE);
	}

	private void checkBoundExt(ItemSite theSite, String theUrl) {
		List<Extension> extensions = theSite.item().getExtension();
		for (int i = 0; i < extensions.size(); i++) {
			Extension extension = extensions.get(i);
			if (!theUrl.equals(extension.getUrl())) {
				continue;
			}
			Type value = extension.getValue();
			if (value == null || !theSite.item().hasType()) {
				continue;
			}
			if (!boundMatchesItemType(value, theSite.item().getType())) {
				addIssue(
						ResultSeverityEnum.ERROR,
						MSG_MIN_MAX_TYPE,
						theSite.path() + ".extension[" + i + "]",
						theUrl);
			}
		}
	}

	private void applyInitialSelected(ItemSite theSite) {
		if (theSite.item().getRepeats()) {
			return;
		}
		int selected = 0;
		List<Questionnaire.QuestionnaireItemAnswerOptionComponent> options = theSite.item().getAnswerOption();
		for (Questionnaire.QuestionnaireItemAnswerOptionComponent option : options) {
			if (option.hasInitialSelected() && option.getInitialSelected()) {
				selected++;
			}
		}
		if (selected > 1) {
			addIssue(
					ResultSeverityEnum.ERROR,
					MSG_INITIAL_SELECTED,
					theSite.path() + ".answerOption",
					"initialSelected");
		}
	}

	/**
	 * @param theAnswerOptionContext when true, open-choice also allows string answerOption values
	 */
	static boolean valueMatchesItemType(
			Type theValue, Questionnaire.QuestionnaireItemType theItemType, boolean theAnswerOptionContext) {
		if (theValue == null || theItemType == null) {
			return true;
		}
		return switch (theItemType) {
			case BOOLEAN -> theValue instanceof BooleanType;
			case INTEGER -> theValue instanceof IntegerType;
			case DECIMAL -> theValue instanceof DecimalType;
			case DATE -> theValue instanceof DateType;
			case DATETIME -> theValue instanceof DateTimeType;
			case TIME -> theValue instanceof TimeType;
			case STRING, TEXT -> theValue instanceof StringType;
			case URL -> theValue instanceof StringType || theValue instanceof UriType;
			// choice / open-choice options may use any answerOption.value[x] shape
			// (integer|date|time|string|Coding|Reference) per the R4 element definition.
			case CHOICE, OPENCHOICE -> isAnswerOptionValueShape(theValue)
					|| (!theAnswerOptionContext && theValue instanceof Coding);
			case QUANTITY -> theValue instanceof Quantity;
			case REFERENCE -> theValue instanceof Reference;
			case ATTACHMENT -> "Attachment".equals(theValue.fhirType());
			// group and display items hold no answer, so there is nothing to compare.
			default -> true;
		};
	}

	/** R4 Questionnaire.item.answerOption.value[x] allowed shapes. */
	private static boolean isAnswerOptionValueShape(Type theValue) {
		return theValue instanceof IntegerType
				|| theValue instanceof DateType
				|| theValue instanceof TimeType
				|| theValue instanceof StringType
				|| theValue instanceof Coding
				|| theValue instanceof Reference;
	}

	static boolean boundMatchesItemType(Type theValue, Questionnaire.QuestionnaireItemType theItemType) {
		if (theValue == null || theItemType == null) {
			return true;
		}
		return switch (theItemType) {
			case INTEGER -> theValue instanceof IntegerType;
			case DECIMAL -> theValue instanceof DecimalType || theValue instanceof IntegerType;
			case QUANTITY -> theValue instanceof Quantity
					|| theValue instanceof DecimalType
					|| theValue instanceof IntegerType;
			case DATE -> theValue instanceof DateType;
			case DATETIME -> theValue instanceof DateTimeType || theValue instanceof DateType;
			case TIME -> theValue instanceof TimeType;
			// Bounds are not meaningful on other item types; any bound value is a mismatch.
			default -> false;
		};
	}

	private void addIssue(ResultSeverityEnum theSeverity, String theMessage, String thePath, String theValue) {
		myIssues.add(newIssue(myLocator, theSeverity, theMessage, thePath, theValue));
	}
}
