# ADR-0004: Jib container images on a digest-pinned Temurin 21 JRE

> **Status:** Accepted · **Date:** 2026-12-09 · **Product:** Rollingstone
> **Implements:** DEV-01; FEDRAMP §7, §9, §13, §14; ADR-0001 §5; docs/plan/PHASE-2-FOUNDATION.md §4.2 ("package"), §5.2 AC12, AC13
> **Affects:** `platform/rollingstone-parent/pom.xml` (`rollingstone.jre.image`, Jib configuration), every Spring Boot service image

## Context
- Services need OCI images for the CI `package` job (Trivy scan, GHCR push, Cosign keyless signature, SBOM and provenance
  attestations).
- DEV-01 fixes Java 21 LTS and BC-FIPS 2.0.0 (certificate #4743). The image must not bring a second crypto provider
  into use and must not need a Docker daemon in CI.

## Decision
1. Service images are built with **Jib** (`jib-maven-plugin`), configured once in `rollingstone-parent`. No Dockerfiles
   for Spring Boot services.
2. The base image is **`eclipse-temurin:21.0.13.1_2-jre-noble`, pinned by digest** in the parent's
   `rollingstone.jre.image` property. Tags are never used alone; Dependabot proposes digest updates through a merge request.
3. Images run as a **non-root user** (65532) and are built for `linux/amd64` and `linux/arm64`. The image creation time is the build time, so the signed digest and provenance attestation identify each build.
4. Cryptography in the image is BC-FIPS in approved-only mode, installed by `rollingstone-security-starter` at startup;
   the JDK's own providers stay only for entropy (`SUN`) as allowed by the security policy. The service refuses to start
   otherwise (Phase 2 AC9).

## Consequences
- The Temurin JRE is not itself a FIPS-validated module; that is acceptable because services use only BC-FIPS for
  cryptography. The operating-environment question (certificate #4743 lists Photon OS) is recorded in the plan §0.
- **Production:** a FIPS-enabled base image (for example a UBI 9 JRE 21 on FIPS-enabled RHEL nodes), built and stored in
  the internal registry inside the boundary, with Cosign signatures from a KMS-held key (DEV-07; ADR-0001 §5).
