package com.pharmacy.common

/**
 * API versioning: the major version is part of the URI (`/api/v1/...`).
 *
 * - Additive, backwards-compatible changes (new endpoint, new optional field) stay in v1.
 * - A breaking change gets `/api/v2/...` next to v1, with its own spec file, until clients have moved.
 *
 * Every controller builds its base path from these constants, so a version bump is one place to look.
 */
object ApiPaths {
    const val V1 = "/api/v1"
}
