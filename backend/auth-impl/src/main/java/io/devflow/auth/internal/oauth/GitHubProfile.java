package io.devflow.auth.internal.oauth;

import java.util.List;

/**
 * What DevFlow keeps from one GitHub round trip: the numeric account id, login, display name, avatar and the
 * verified emails (normalised lower case). The GitHub access token is not part of it and is discarded.
 *
 * @param primaryVerifiedEmail GitHub's primary email if verified, else the first verified one; null when none
 */
public record GitHubProfile(
        long id,
        String login,
        String name,
        String avatarUrl,
        List<String> verifiedEmails,
        String primaryVerifiedEmail
) {

    public GitHubProfile {
        verifiedEmails = List.copyOf(verifiedEmails);
    }

    public String idAsString() {
        return Long.toString(id);
    }

    @Override
    public String toString() {
        // Emails and login are personal data: never in logs.
        return "GitHubProfile[id=***, verifiedEmails=" + verifiedEmails.size() + "]";
    }
}
