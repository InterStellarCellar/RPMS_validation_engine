package ca.uhn.fhir.questionnairevalidator.service;

import ca.uhn.fhir.context.support.ConceptValidationOptions;
import ca.uhn.fhir.context.support.IValidationSupport;
import ca.uhn.fhir.context.support.ValidationSupportContext;
import ca.uhn.fhir.questionnairevalidator.dto.ValidationIssueDto;
import ca.uhn.fhir.validation.ResultSeverityEnum;
import org.hl7.fhir.instance.model.api.IBaseResource;
import org.hl7.fhir.r4.model.BooleanType;
import org.hl7.fhir.r4.model.CanonicalType;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.DateTimeType;
import org.hl7.fhir.r4.model.DateType;
import org.hl7.fhir.r4.model.DecimalType;
import org.hl7.fhir.r4.model.Extension;
import org.hl7.fhir.r4.model.IntegerType;
import org.hl7.fhir.r4.model.PrimitiveType;
import org.hl7.fhir.r4.model.Quantity;
import org.hl7.fhir.r4.model.Questionnaire;
import org.hl7.fhir.r4.model.Resource;
import org.hl7.fhir.r4.model.StringType;
import org.hl7.fhir.r4.model.TimeType;
import org.hl7.fhir.r4.model.Type;
import org.hl7.fhir.r4.model.UriType;
import org.hl7.fhir.r4.model.ValueSet;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

import static ca.uhn.fhir.questionnairevalidator.service.ValidatorSupport.extensionPath;
import static ca.uhn.fhir.questionnairevalidator.service.ValidatorSupport.firstExt;
import static ca.uhn.fhir.questionnairevalidator.service.ValidatorSupport.newIssue;

/**
 * Authoring-time range, unit, and clinical-safety checks on a Questionnaire.
 *
 * <p>Always-on (no profile gate). Physiological and unit-dimension warnings
 * fire only when {@code item.code} matches the curated vitals table.
 */
class RangeAndUnitSafetyValidator {

	static final String UCUM_SYSTEM = "http://unitsofmeasure.org";

	static final String MSG_MIN_GT_MAX = "minValue is greater than maxValue";
	static final String MSG_MIN_EQ_MAX = "minValue equals maxValue";
	static final String MSG_SLIDER = "sliderStepValue is larger than maxValue minus minValue";
	static final String MSG_VS_UNRESOLVED = "unitValueSet could not be resolved";
	static final String MSG_ANSWER_VS_UNRESOLVED = "answerValueSet could not be resolved";
	static final String MSG_INVALID_REGEX = "invalid regex syntax";
	static final String MSG_UNKNOWN_UCUM_PREFIX = "Unknown UCUM unit '";
	static final String MSG_DIMENSION = "unit dimension does not match concept (expected ";
	static final String MSG_PHYS = "declared value range is outside typical physiological bounds for ";
	static final String MSG_HIDDEN_REQUIRED = "hidden item should not be required";

	private final JsonElementLocator myLocator;
	private final IValidationSupport mySupport;
	private final ValidationSupportContext mySupportContext;
	private final Questionnaire myQuestionnaire;
	private final List<ValidationIssueDto> myIssues = new ArrayList<>();

	private RangeAndUnitSafetyValidator(
			Questionnaire theQuestionnaire, String theJson, IValidationSupport theSupport) {
		myLocator = new JsonElementLocator(theJson);
		mySupport = theSupport;
		mySupportContext = theSupport == null ? null : new ValidationSupportContext(theSupport);
		myQuestionnaire = theQuestionnaire;
	}

	static List<ValidationIssueDto> validate(
			Questionnaire theQuestionnaire, String theJson, IValidationSupport theSupport) {
		RangeAndUnitSafetyValidator validator =
				new RangeAndUnitSafetyValidator(theQuestionnaire, theJson, theSupport);
		validator.walkItems(theQuestionnaire.getItem(), "Questionnaire");
		return validator.myIssues;
	}

	private void walkItems(List<Questionnaire.QuestionnaireItemComponent> theItems, String theParentPath) {
		for (int i = 0; i < theItems.size(); i++) {
			walkItem(theItems.get(i), theParentPath + ".item[" + i + "]");
		}
	}

	private void walkItem(Questionnaire.QuestionnaireItemComponent theItem, String thePath) {
		applyMinMaxSlider(theItem, thePath);
		applyUnitValueSet(theItem, thePath);
		applyAnswerValueSet(theItem, thePath);
		applyRegex(theItem, thePath);
		applyUcumValidity(theItem, thePath);
		VitalsBoundsTable.Spec vital = firstVitalsSpec(theItem);
		if (vital != null) {
			applyUnitDimension(theItem, thePath, vital);
			applyPhysiologicalBounds(theItem, thePath, vital);
		}
		applyHiddenRequired(theItem, thePath);
		walkItems(theItem.getItem(), thePath);
	}

	private void applyMinMaxSlider(Questionnaire.QuestionnaireItemComponent theItem, String thePath) {
		Type min = firstExtValue(theItem, ExtensionUrls.MIN_VALUE);
		Type max = firstExtValue(theItem, ExtensionUrls.MAX_VALUE);
		Integer cmp = compareSameType(min, max);
		if (cmp != null) {
			if (cmp > 0) {
				addIssue(
						ResultSeverityEnum.ERROR,
						MSG_MIN_GT_MAX,
						extensionPath(thePath, theItem.getExtension(), ExtensionUrls.MIN_VALUE),
						ExtensionUrls.MIN_VALUE);
			} else if (cmp == 0) {
				addIssue(
						ResultSeverityEnum.WARNING,
						MSG_MIN_EQ_MAX,
						extensionPath(thePath, theItem.getExtension(), ExtensionUrls.MIN_VALUE),
						ExtensionUrls.MIN_VALUE);
			}
		}

		Type step = firstExtValue(theItem, ExtensionUrls.SLIDER_STEP);
		if (step == null || cmp == null || cmp > 0) {
			return;
		}
		BigDecimal stepValue = asNumber(step);
		BigDecimal minNumber = asNumber(min);
		BigDecimal maxNumber = asNumber(max);
		if (stepValue == null || minNumber == null || maxNumber == null) {
			return;
		}
		if (stepValue.compareTo(maxNumber.subtract(minNumber)) > 0) {
			addIssue(
					ResultSeverityEnum.ERROR,
					MSG_SLIDER,
					extensionPath(thePath, theItem.getExtension(), ExtensionUrls.SLIDER_STEP),
					ExtensionUrls.SLIDER_STEP);
		}
	}

	private void applyUnitValueSet(Questionnaire.QuestionnaireItemComponent theItem, String thePath) {
		if (mySupport == null) {
			return;
		}
		Extension extension = firstExt(theItem.getExtension(), ExtensionUrls.UNIT_VALUE_SET);
		if (extension == null) {
			return;
		}
		String canonical = canonicalValue(extension.getValue());
		if (canonical == null || canonical.isBlank()) {
			return;
		}
		if (resolveValueSet(canonical) == null) {
			addIssue(
					ResultSeverityEnum.ERROR,
					MSG_VS_UNRESOLVED,
					extensionPath(thePath, theItem.getExtension(), ExtensionUrls.UNIT_VALUE_SET),
					canonical);
		}
	}

	private void applyAnswerValueSet(Questionnaire.QuestionnaireItemComponent theItem, String thePath) {
		if (!theItem.hasAnswerValueSet() || theItem.getAnswerValueSet().isBlank()) {
			return;
		}
		String canonical = theItem.getAnswerValueSet().trim();
		if (resolveValueSet(canonical) != null) {
			return;
		}
		// Missing #contained fragments and placeholder example.* URLs are authoring errors.
		// Other absolute ValueSets (e.g. LOINC) are often remote-only — warn, do not fail.
		ResultSeverityEnum severity =
				canonical.startsWith("#") || isPlaceholderCanonical(canonical)
						? ResultSeverityEnum.ERROR
						: ResultSeverityEnum.WARNING;
		addIssue(severity, MSG_ANSWER_VS_UNRESOLVED, thePath + ".answerValueSet", canonical);
	}

	private static boolean isPlaceholderCanonical(String theCanonical) {
		String lower = theCanonical.toLowerCase(Locale.ROOT);
		return lower.contains("://example.org/")
				|| lower.contains("://example.com/")
				|| lower.contains("://www.example.org/")
				|| lower.contains("://www.example.com/");
	}

	private void applyRegex(Questionnaire.QuestionnaireItemComponent theItem, String thePath) {
		List<Extension> extensions = theItem.getExtension();
		for (int i = 0; i < extensions.size(); i++) {
			Extension extension = extensions.get(i);
			if (!ExtensionUrls.REGEX.equals(extension.getUrl())) {
				continue;
			}
			Type value = extension.getValue();
			if (!(value instanceof StringType stringType) || !stringType.hasValue()) {
				continue;
			}
			String pattern = stringType.getValue();
			try {
				Pattern.compile(pattern);
			} catch (PatternSyntaxException e) {
				addIssue(
						ResultSeverityEnum.ERROR,
						MSG_INVALID_REGEX,
						thePath + ".extension[" + i + "]",
						pattern);
			}
		}
	}

	private void applyUcumValidity(Questionnaire.QuestionnaireItemComponent theItem, String thePath) {
		if (mySupport == null) {
			return;
		}
		List<Extension> extensions = theItem.getExtension();
		checkUcumCoding(firstExt(extensions, ExtensionUrls.UNIT), thePath, extensions, ExtensionUrls.UNIT);
		for (int i = 0; i < extensions.size(); i++) {
			Extension extension = extensions.get(i);
			if (!ExtensionUrls.UNIT_OPTION.equals(extension.getUrl())) {
				continue;
			}
			checkUcumCoding(extension, thePath + ".extension[" + i + "]", extensions, ExtensionUrls.UNIT_OPTION);
		}
	}

	private void checkUcumCoding(
			Extension theExtension, String thePathOrExtensionPath, List<Extension> theExtensions, String theUrl) {
		if (theExtension == null) {
			return;
		}
		Coding coding = asCoding(theExtension.getValue());
		if (coding == null || !isUcum(coding) || !coding.hasCode() || coding.getCode().isBlank()) {
			return;
		}
		String code = coding.getCode().trim();
		IValidationSupport.CodeValidationResult result;
		try {
			result = mySupport.validateCode(
					mySupportContext,
					new ConceptValidationOptions(),
					UCUM_SYSTEM,
					code,
					null,
					null);
		} catch (RuntimeException e) {
			return;
		}
		if (result != null && !result.isOk()) {
			addIssue(
					ResultSeverityEnum.ERROR,
					MSG_UNKNOWN_UCUM_PREFIX + code + "'",
					thePathOrExtensionPath.contains(".extension[")
							? thePathOrExtensionPath
							: extensionPath(thePathOrExtensionPath, theExtensions, theUrl),
					code);
		}
	}

	/** A unit that measures something else than the vital sign coded on the item (e.g. kg on a heart rate). */
	private void applyUnitDimension(
			Questionnaire.QuestionnaireItemComponent theItem, String thePath, VitalsBoundsTable.Spec theSpec) {
		for (Coding unit : declaredUnits(theItem)) {
			if (!isUcum(unit) || !unit.hasCode() || unit.getCode().isBlank()) {
				continue;
			}
			String dim = VitalsBoundsTable.dimensionOf(unit.getCode().trim());
			if (dim != null && !dim.equals(theSpec.dimension())) {
				addIssue(
						ResultSeverityEnum.WARNING,
						MSG_DIMENSION + theSpec.dimension() + ")",
						extensionPath(thePath, theItem.getExtension(), ExtensionUrls.UNIT),
						unit.getCode());
			}
		}
	}

	/** minValue / maxValue outside what is physiologically plausible for the vital sign. */
	private void applyPhysiologicalBounds(
			Questionnaire.QuestionnaireItemComponent theItem, String thePath, VitalsBoundsTable.Spec theSpec) {
		Type min = firstExtValue(theItem, ExtensionUrls.MIN_VALUE);
		Type max = firstExtValue(theItem, ExtensionUrls.MAX_VALUE);
		String declaredUnit = declaredNumericUnit(theItem, min, max);
		BigDecimal convertedMin = convertBound(min, declaredUnit, theSpec);
		BigDecimal convertedMax = convertBound(max, declaredUnit, theSpec);
		boolean minLow = convertedMin != null && convertedMin.compareTo(theSpec.physMin()) < 0;
		boolean maxHigh = convertedMax != null && convertedMax.compareTo(theSpec.physMax()) > 0;
		boolean disjoint = (convertedMax != null && convertedMax.compareTo(theSpec.physMin()) < 0)
				|| (convertedMin != null && convertedMin.compareTo(theSpec.physMax()) > 0);
		if (minLow || maxHigh || disjoint) {
			String locationUrl = maxHigh || (disjoint && convertedMax != null)
					? ExtensionUrls.MAX_VALUE
					: ExtensionUrls.MIN_VALUE;
			if (firstExt(theItem.getExtension(), locationUrl) == null) {
				locationUrl = firstExt(theItem.getExtension(), ExtensionUrls.MIN_VALUE) != null
						? ExtensionUrls.MIN_VALUE
						: ExtensionUrls.MAX_VALUE;
			}
			addIssue(
					ResultSeverityEnum.WARNING,
					MSG_PHYS + theSpec.label(),
					extensionPath(thePath, theItem.getExtension(), locationUrl),
					locationUrl);
		}
	}

	private void applyHiddenRequired(Questionnaire.QuestionnaireItemComponent theItem, String thePath) {
		Type hidden = firstExtValue(theItem, ExtensionUrls.HIDDEN);
		if (!(hidden instanceof BooleanType booleanType) || !booleanType.booleanValue()) {
			return;
		}
		if (!theItem.getRequired()) {
			return;
		}
		addIssue(
				ResultSeverityEnum.WARNING,
				MSG_HIDDEN_REQUIRED,
				extensionPath(thePath, theItem.getExtension(), ExtensionUrls.HIDDEN),
				ExtensionUrls.HIDDEN);
	}

	private IBaseResource resolveValueSet(String theCanonical) {
		String url = theCanonical.trim();
		if (url.startsWith("#")) {
			return resolveContainedValueSet(url.substring(1));
		}
		if (mySupport == null) {
			return null;
		}
		IBaseResource resource = safeFetchValueSet(url);
		if (resource != null) {
			return resource;
		}
		int pipe = url.indexOf('|');
		if (pipe > 0) {
			resource = safeFetchValueSet(url.substring(0, pipe));
			if (resource != null) {
				return resource;
			}
		}
		try {
			return mySupport.fetchResource(ValueSet.class, url);
		} catch (RuntimeException e) {
			return null;
		}
	}

	private IBaseResource resolveContainedValueSet(String theId) {
		if (myQuestionnaire == null || theId == null || theId.isBlank()) {
			return null;
		}
		for (Resource contained : myQuestionnaire.getContained()) {
			if (contained instanceof ValueSet valueSet
					&& theId.equals(valueSet.getIdElement().getIdPart())) {
				return valueSet;
			}
		}
		return null;
	}

	private IBaseResource safeFetchValueSet(String theUrl) {
		try {
			return mySupport.fetchValueSet(theUrl);
		} catch (RuntimeException e) {
			return null;
		}
	}

	private static VitalsBoundsTable.Spec firstVitalsSpec(Questionnaire.QuestionnaireItemComponent theItem) {
		for (Coding coding : theItem.getCode()) {
			if (coding == null || !coding.hasSystem() || !coding.hasCode()) {
				continue;
			}
			VitalsBoundsTable.Spec spec = VitalsBoundsTable.lookup(coding.getSystem(), coding.getCode());
			if (spec != null) {
				return spec;
			}
		}
		return null;
	}

	private static List<Coding> declaredUnits(Questionnaire.QuestionnaireItemComponent theItem) {
		List<Coding> units = new ArrayList<>();
		Extension unit = firstExt(theItem.getExtension(), ExtensionUrls.UNIT);
		if (unit != null) {
			Coding coding = asCoding(unit.getValue());
			if (coding != null) {
				units.add(coding);
			}
		}
		for (Extension extension : theItem.getExtension()) {
			if (ExtensionUrls.UNIT_OPTION.equals(extension.getUrl())) {
				Coding coding = asCoding(extension.getValue());
				if (coding != null) {
					units.add(coding);
				}
			}
		}
		return units;
	}

	private static String declaredNumericUnit(
			Questionnaire.QuestionnaireItemComponent theItem, Type theMin, Type theMax) {
		String fromQuantity = quantityUnit(theMin);
		if (fromQuantity == null) {
			fromQuantity = quantityUnit(theMax);
		}
		if (fromQuantity != null) {
			return fromQuantity;
		}
		for (Coding coding : declaredUnits(theItem)) {
			if (isUcum(coding) && coding.hasCode() && !coding.getCode().isBlank()) {
				return coding.getCode().trim();
			}
		}
		return "";
	}

	private static BigDecimal convertBound(Type theBound, String theDeclaredUnit, VitalsBoundsTable.Spec theSpec) {
		BigDecimal raw = asNumber(theBound);
		if (raw == null) {
			return null;
		}
		String from = theDeclaredUnit == null ? "" : theDeclaredUnit;
		if (from.isEmpty()) {
			from = theSpec.physUnit();
		}
		return VitalsBoundsTable.convert(raw, from, theSpec.physUnit());
	}

	/**
	 * Compares two bounds of the same comparable type; the sign of the result is that of
	 * {@code left.compareTo(right)}. Returns {@code null} when they cannot be compared: a bound is
	 * missing, the types differ, or two quantities do not share a unit.
	 */
	private static Integer compareSameType(Type theLeft, Type theRight) {
		if (theLeft == null || theRight == null) {
			return null;
		}
		if (!theLeft.fhirType().equals(theRight.fhirType())) {
			return null;
		}
		if (theLeft instanceof IntegerType left && theRight instanceof IntegerType right) {
			return compareValues(left, right);
		}
		if (theLeft instanceof DecimalType left && theRight instanceof DecimalType right) {
			return compareValues(left, right);
		}
		if (theLeft instanceof DateType left && theRight instanceof DateType right) {
			return compareValues(left, right);
		}
		if (theLeft instanceof DateTimeType left && theRight instanceof DateTimeType right) {
			return compareValues(left, right);
		}
		if (theLeft instanceof TimeType left && theRight instanceof TimeType right) {
			return compareValues(left, right);
		}
		if (theLeft instanceof Quantity left && theRight instanceof Quantity right) {
			if (!left.hasValue() || !right.hasValue() || !sameQuantityUnit(left, right)) {
				return null;
			}
			return left.getValue().compareTo(right.getValue());
		}
		return null;
	}

	private static <T extends Comparable<T>> Integer compareValues(
			PrimitiveType<T> theLeft, PrimitiveType<T> theRight) {
		if (!theLeft.hasValue() || !theRight.hasValue()) {
			return null;
		}
		return theLeft.getValue().compareTo(theRight.getValue());
	}

	private static boolean sameQuantityUnit(Quantity theLeft, Quantity theRight) {
		String leftSystem = theLeft.hasSystem() ? theLeft.getSystem() : "";
		String rightSystem = theRight.hasSystem() ? theRight.getSystem() : "";
		String leftCode = theLeft.hasCode() ? theLeft.getCode() : "";
		String rightCode = theRight.hasCode() ? theRight.getCode() : "";
		return leftSystem.equals(rightSystem) && leftCode.equals(rightCode);
	}

	private static BigDecimal asNumber(Type theType) {
		if (theType instanceof IntegerType integerType && integerType.hasValue()) {
			return BigDecimal.valueOf(integerType.getValue());
		}
		if (theType instanceof DecimalType decimalType && decimalType.hasValue()) {
			return decimalType.getValue();
		}
		if (theType instanceof Quantity quantity && quantity.hasValue()) {
			return quantity.getValue();
		}
		return null;
	}

	private static String quantityUnit(Type theType) {
		if (theType instanceof Quantity quantity && quantity.hasCode() && !quantity.getCode().isBlank()) {
			return quantity.getCode().trim();
		}
		return null;
	}

	private static Coding asCoding(Type theValue) {
		if (theValue instanceof Coding coding) {
			return coding;
		}
		return null;
	}

	private static boolean isUcum(Coding theCoding) {
		return theCoding.hasSystem() && UCUM_SYSTEM.equals(theCoding.getSystem().trim());
	}

	private static String canonicalValue(Type theValue) {
		if (theValue instanceof CanonicalType canonicalType) {
			return canonicalType.getValue();
		}
		if (theValue instanceof UriType uriType) {
			return uriType.getValue();
		}
		if (theValue instanceof StringType stringType) {
			return stringType.getValue();
		}
		return null;
	}

	private static Type firstExtValue(Questionnaire.QuestionnaireItemComponent theItem, String theUrl) {
		Extension extension = firstExt(theItem.getExtension(), theUrl);
		return extension == null ? null : extension.getValue();
	}

	private void addIssue(ResultSeverityEnum theSeverity, String theMessage, String thePath, String theValue) {
		myIssues.add(newIssue(myLocator, theSeverity, theMessage, thePath, theValue));
	}
}
