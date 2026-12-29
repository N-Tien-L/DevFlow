package io.devflow.auth.internal.mfa;

/** Activation requires a bean backed by second-factor enforcement in both browser sign-in paths. */
@FunctionalInterface
public interface MfaSignInEnforcement {

    boolean isEnforced();
}
