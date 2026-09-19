package ca.uhn.fhir.questionnairevalidator.service;

import ca.uhn.fhir.questionnairevalidator.dto.ValidationIssueDto;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Removes issues that report the same problem twice.
 *
 * <p>HAPI often emits both a core terminology issue and a remote terminology server wrapper for
 * the same coding. The policy is:
 * <ul>
 *   <li>If a remote terminology wrapper exists for a location, keep that (remote code-system check).
 *   <li>Otherwise keep the core message (structural / local / common-code-system issues).
 *   <li>If a circular enableWhen error is present, drop HAPI's "comes after" forward-reference
 *       warnings: the ordering smell is redundant once the mutual dependency is reported.
 * </ul>
 */
final class IssueDeduplicator {

	private static final Pattern UNKNOWN_CODE_PATTERN =
			Pattern.compile("Unknown code\\s+['\"]([^'\"]+)['\"]", Pattern.CASE_INSENSITIVE);
	private static final Pattern SYSTEM_CODE_PATTERN = Pattern.compile("(https?://[^\\s#'\"<>]+#[^\\s'\".,;:)\\]]+)");

	private IssueDeduplicator() {}

	static List<ValidationIssueDto> dedupe(List<ValidationIssueDto> theIssues) {
		Collection<ValidationIssueDto> unique = bestIssuePerKey(theIssues);

		List<ValidationIssueDto> remoteWrappers = new ArrayList<>();
		boolean hasCircularEnableWhen = false;
		for (ValidationIssueDto issue : unique) {
			if (isRemoteTerminologyWrapper(issue.getMessage())) {
				remoteWrappers.add(issue);
			}
			if (isCircularEnableWhenError(issue)) {
				hasCircularEnableWhen = true;
			}
		}

		List<ValidationIssueDto> kept = new ArrayList<>();
		for (ValidationIssueDto issue : unique) {
			boolean coreTwinOfRemoteWrapper = !isRemoteTerminologyWrapper(issue.getMessage())
					&& remoteWrappers.stream().anyMatch(remote -> sameLocationAndSeverity(remote, issue));
			boolean redundantForwardRef = hasCircularEnableWhen && isEnableWhenForwardRefWarning(issue);
			if (!coreTwinOfRemoteWrapper && !redundantForwardRef) {
				kept.add(issue);
			}
		}
		return kept;
	}

	/** One issue per {@link #dedupeKey}, in order of first appearance. */
	private static Collection<ValidationIssueDto> bestIssuePerKey(List<ValidationIssueDto> theIssues) {
		Map<String, ValidationIssueDto> bestByKey = new LinkedHashMap<>();
		for (ValidationIssueDto issue : theIssues) {
			String key = dedupeKey(issue);
			ValidationIssueDto existing = bestByKey.get(key);
			if (existing == null || prefer(issue, existing)) {
				bestByKey.put(key, issue);
			}
		}
		return bestByKey.values();
	}

	/** Issues with the same key are duplicates: same severity, same position, same concept. */
	private static String dedupeKey(ValidationIssueDto theIssue) {
		String position = severityOf(theIssue) + "|" + theIssue.getLine() + "|" + theIssue.getColumn() + "|";
		String message = theIssue.getMessage();
		String concept = extractConceptKey(message);
		if (concept != null) {
			return position + concept.toLowerCase(Locale.ROOT);
		}
		// No code in the message: pair core/remote twins with mismatched wording by position alone
		// (e.g. "Wrong Display Name" vs "Unknown code … Remote Terminology server").
		if (isRemoteTerminologyWrapper(message) || looksLikeTerminologyIssue(message)) {
			return position + "*term*";
		}
		return position + (message == null ? "" : message.toLowerCase(Locale.ROOT));
	}

	/** Between two duplicates: the remote terminology wrapper wins, then the shorter message. */
	private static boolean prefer(ValidationIssueDto theCandidate, ValidationIssueDto theExisting) {
		boolean candidateRemote = isRemoteTerminologyWrapper(theCandidate.getMessage());
		boolean existingRemote = isRemoteTerminologyWrapper(theExisting.getMessage());
		if (candidateRemote != existingRemote) {
			return candidateRemote;
		}
		int candidateLength = theCandidate.getMessage() == null ? 0 : theCandidate.getMessage().length();
		int existingLength = theExisting.getMessage() == null ? 0 : theExisting.getMessage().length();
		return candidateLength < existingLength;
	}

	/** The code the message is about ({@code system#code} or a bare code), or {@code null}. */
	private static String extractConceptKey(String theMessage) {
		if (theMessage == null) {
			return null;
		}
		Matcher unknown = UNKNOWN_CODE_PATTERN.matcher(theMessage);
		if (unknown.find()) {
			return normalizeConceptToken(unknown.group(1).trim());
		}
		Matcher systemCode = SYSTEM_CODE_PATTERN.matcher(theMessage);
		if (systemCode.find()) {
			return normalizeConceptToken(systemCode.group(1).trim());
		}
		return null;
	}

	/** Lower-cases the system of a {@code system#code} token; the code itself is left alone. */
	private static String normalizeConceptToken(String theRaw) {
		int hash = theRaw.lastIndexOf('#');
		if (hash >= 0 && hash < theRaw.length() - 1) {
			return theRaw.substring(0, hash).toLowerCase(Locale.ROOT) + "#" + theRaw.substring(hash + 1);
		}
		return theRaw;
	}

	private static boolean isRemoteTerminologyWrapper(String theMessage) {
		return theMessage != null && theMessage.contains("The Remote Terminology server");
	}

	private static boolean looksLikeTerminologyIssue(String theMessage) {
		if (theMessage == null) {
			return false;
		}
		String message = theMessage.toLowerCase(Locale.ROOT);
		return message.contains("unknown code")
				|| message.contains("wrong display")
				|| message.contains("codesystem")
				|| message.contains("value set")
				|| message.contains("valueset");
	}

	private static boolean isCircularEnableWhenError(ValidationIssueDto theIssue) {
		if (theIssue.getMessage() == null) {
			return false;
		}
		String severity = severityOf(theIssue);
		return ("error".equals(severity) || "fatal".equals(severity))
				&& theIssue.getMessage().contains(MonitoringExpressionUxValidator.MSG_CIRCULAR_ENABLE_WHEN);
	}

	private static boolean isEnableWhenForwardRefWarning(ValidationIssueDto theIssue) {
		if (theIssue.getMessage() == null || !"warning".equals(severityOf(theIssue))) {
			return false;
		}
		String message = theIssue.getMessage().toLowerCase(Locale.ROOT);
		return message.contains("comes after the question")
				|| (message.contains("enablewhen") && message.contains("comes after"));
	}

	private static boolean sameLocationAndSeverity(ValidationIssueDto theLeft, ValidationIssueDto theRight) {
		return severityOf(theLeft).equals(severityOf(theRight))
				&& Objects.equals(theLeft.getLine(), theRight.getLine())
				&& Objects.equals(theLeft.getColumn(), theRight.getColumn());
	}

	/** Lower-cased severity code; empty when the issue has none. */
	private static String severityOf(ValidationIssueDto theIssue) {
		return theIssue.getSeverity() == null ? "" : theIssue.getSeverity().toLowerCase(Locale.ROOT);
	}
}
