package com.selfheal.orchestrator.model;

/** Why a replica was judged broken. Stored with every decision. */
public enum FailureType {
    /** The container exited with a non-zero code (or a web service exited at all). */
    CRASH,
    /** The kernel killed the container for using more memory than its limit (EC-31). */
    OUT_OF_MEMORY,
    /** Health checks got no answer, or no 2xx answer, several times in a row: a freeze. */
    NO_ANSWER,
    /** Answering, but too slowly or with too many errors on real requests. */
    DEGRADED,
    /** Never passed a single check after starting (EC-14), or a new version is failing (EC-36). */
    NEVER_HEALTHY
}
