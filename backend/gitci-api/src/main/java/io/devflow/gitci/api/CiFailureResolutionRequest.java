package io.devflow.gitci.api;

/**
 * The service checks both values itself, because the length counts after the text is cleaned.
 *
 * @param summary 10 to 1,000 characters without the secrets in it
 * @param version the version that the sender has read, or null for the first text of a failure
 */
public record CiFailureResolutionRequest(String summary, Integer version) {
}
