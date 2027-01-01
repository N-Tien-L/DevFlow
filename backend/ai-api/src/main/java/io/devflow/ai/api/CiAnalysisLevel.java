package io.devflow.ai.api;

/** How far an analysis of a failed run got. Code sets it after checking the answer of the AI. */
public enum CiAnalysisLevel {
    /** A command that the log itself names repairs the run. Nobody has run it yet. */
    FIX,
    /** A cause with proof, and the places to look at. */
    LOCATE,
    /** A person has to go on from the evidence. */
    HANDOFF
}
