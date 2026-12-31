package io.devflow.gitci.api;

/**
 * The service checks all texts itself, because the length counts after a text is cleaned.
 *
 * @param sign      how the failure shows, at most 200 characters, optional
 * @param cause     why it happens, at most 500 characters, optional
 * @param summary   the fix, 10 to 1,000 characters without the secrets in it
 * @param reference a commit or pull request, at most 200 characters, optional
 * @param version   the version that the sender has read, or null for the first fix of a group
 */
public record CiFailureResolutionRequest(String sign, String cause, String summary, String reference,
                                         Integer version) {
}
