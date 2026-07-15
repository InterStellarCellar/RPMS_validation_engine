package ca.uhn.fhir.questionnairevalidator.service;

/** Canonical URLs of the FHIR core and SDC extensions the authoring-time validators look at. */
final class ExtensionUrls {

	private static final String CORE = "http://hl7.org/fhir/StructureDefinition/";
	private static final String SDC = "http://hl7.org/fhir/uv/sdc/StructureDefinition/sdc-questionnaire-";

	static final String MIN_VALUE = CORE + "minValue";
	static final String MAX_VALUE = CORE + "maxValue";
	static final String REGEX = CORE + "regex";
	static final String VARIABLE = CORE + "variable";
	static final String ORDINAL_VALUE = CORE + "ordinalValue";
	static final String ITEM_WEIGHT = CORE + "itemWeight";
	static final String CONSTRAINT = CORE + "questionnaire-constraint";
	static final String HIDDEN = CORE + "questionnaire-hidden";
	static final String SLIDER_STEP = CORE + "questionnaire-sliderStepValue";
	static final String UNIT = CORE + "questionnaire-unit";
	static final String UNIT_OPTION = CORE + "questionnaire-unitOption";
	static final String UNIT_VALUE_SET = CORE + "questionnaire-unitValueSet";

	static final String SDC_ITEM_WEIGHT = SDC + "itemWeight";
	static final String CALCULATED_EXPRESSION = SDC + "calculatedExpression";
	static final String ENABLE_WHEN_EXPRESSION = SDC + "enableWhenExpression";
	static final String INITIAL_EXPRESSION = SDC + "initialExpression";
	static final String LAUNCH_CONTEXT = SDC + "launchContext";
	static final String ASSEMBLE_CONTEXT = SDC + "assembleContext";
	static final String EXTRACT_ALLOCATE_ID = SDC + "extractAllocateId";
	static final String DEFINITION_EXTRACT = SDC + "definitionExtract";
	static final String TEMPLATE_EXTRACT = SDC + "templateExtract";
	static final String TEMPLATE_EXTRACT_VALUE = SDC + "templateExtractValue";
	static final String TEMPLATE_EXTRACT_CONTEXT = SDC + "templateExtractContext";
	static final String OBSERVATION_EXTRACT = SDC + "observationExtract";
	static final String OBSERVATION_EXTRACT_ENTRY = SDC + "observationExtractEntry";
	static final String OBSERVATION_EXTRACT_CATEGORY = SDC + "observationExtractCategory";
	static final String OBSERVATION_LINK_PERIOD = SDC + "observationLinkPeriod";

	private ExtensionUrls() {}
}
