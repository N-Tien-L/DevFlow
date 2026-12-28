package io.devflow.split.contract.auth;

/** Outcome of cryptographic + claim verification for a split JWT before live Auth state lookup. */
public record SplitJwtVerificationResult(
        boolean valid,
        int httpStatus,
        String problemCode,
        SplitJwtClaims claims
) {
    public static final String CODE_INVALID_TOKEN = "AUTH_INVALID_TOKEN";
    public static final String CODE_UNKNOWN_KEY = "AUTH_UNKNOWN_SIGNING_KEY";
    public static final String CODE_UNSUPPORTED_ALGORITHM = "AUTH_UNSUPPORTED_ALGORITHM";
    public static final String CODE_MISSING_SESSION_ID = "AUTH_REAUTH_REQUIRED_SID";
    public static final String CODE_TOKEN_EXPIRED = "AUTH_TOKEN_EXPIRED";

    public static SplitJwtVerificationResult accepted(SplitJwtClaims claims) {
        return new SplitJwtVerificationResult(true, 200, null, claims);
    }

    public static SplitJwtVerificationResult rejected(int httpStatus, String problemCode) {
        return new SplitJwtVerificationResult(false, httpStatus, problemCode, null);
    }
}
