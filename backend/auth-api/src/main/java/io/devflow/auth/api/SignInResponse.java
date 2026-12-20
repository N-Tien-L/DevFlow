package io.devflow.auth.api;

/** The token or second-factor response from a browser's primary sign-in. */
public sealed interface SignInResponse permits AuthResponse, MfaRequiredResponse {}
