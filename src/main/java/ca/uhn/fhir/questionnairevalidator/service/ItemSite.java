package ca.uhn.fhir.questionnairevalidator.service;

import org.hl7.fhir.r4.model.Questionnaire;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A Questionnaire item together with where it sits in the resource.
 *
 * @param item       the item
 * @param path       FHIRPath-style path of the item, e.g. {@code Questionnaire.item[0].item[2]}
 * @param parentPath path of the element that contains the item
 */
record ItemSite(Questionnaire.QuestionnaireItemComponent item, String path, String parentPath) {

	/** Every item of the Questionnaire, parents before their children, in document order. */
	static List<ItemSite> collect(Questionnaire theQuestionnaire) {
		List<ItemSite> sites = new ArrayList<>();
		collect(theQuestionnaire.getItem(), "Questionnaire", sites);
		return sites;
	}

	private static void collect(
			List<Questionnaire.QuestionnaireItemComponent> theItems, String theParentPath, List<ItemSite> theSites) {
		for (int i = 0; i < theItems.size(); i++) {
			Questionnaire.QuestionnaireItemComponent item = theItems.get(i);
			String path = theParentPath + ".item[" + i + "]";
			theSites.add(new ItemSite(item, path, theParentPath));
			collect(item.getItem(), path, theSites);
		}
	}

	/** Lookup by linkId. When a linkId is used more than once, the first item wins. */
	static Map<String, ItemSite> byLinkId(List<ItemSite> theSites) {
		Map<String, ItemSite> byLinkId = new LinkedHashMap<>();
		for (ItemSite site : theSites) {
			if (site.hasLinkId()) {
				byLinkId.putIfAbsent(site.item.getLinkId(), site);
			}
		}
		return byLinkId;
	}

	boolean hasLinkId() {
		return item.hasLinkId() && !item.getLinkId().isBlank();
	}
}
