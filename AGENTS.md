# Agent guide

Start with [README](README.md) and the [documentation index](docs/README.md). This repository contains the native Android app, a Kotlin Multiplatform UI/shared layer, and its iOS host. Keep work inside this repository; sibling projects are reference material only.

## Before editing

- Inspect `git status --short --branch`, the target implementation, its callers, and relevant tests. Preserve unrelated changes.
- Follow existing contracts and make the smallest complete change. UI work must first read `.claude/skills/coui-app/SKILL.md` and its referenced guidance.
- Android application code lives in `app-shell/webnext/`; shared UI in `app-shell/composeApp/`; protocol and algorithms in `native-shared/`; the Apple host in `ios-shell/`.
- Vehicle settings changes start with [the maintenance guide](docs/架构与维护/车辆设置-维护指南.md) and its generated catalogue. Register settings in the production catalogue; do not maintain page-specific allowlists or handwritten totals.

## Contracts to preserve

- A fresh install starts without accounts or demo data. Permissions, root access, imports, monitoring, and vehicle writes require the existing explicit user actions.
- Capture account and vehicle identities separately and discard responses that arrive after either changes. Cancellation cannot undo a request already sent.
- Location visibility uses `zeeho.map-visibility.v1`. Hidden means no address/map rendering or reverse-geocoding request.
- Imports are preflighted, transactional, deduplicated, and reversible on failure. Preserve source data and never execute archived pending operations automatically.
- Keep missing battery measurements unknown; do not substitute SOC or server SOH for locally derived capacity. Preserve existing battery section ordering.
- Root authorization, a verified supervisor connection, scheduled work, and business heartbeat are distinct states. Preserve UID/package/process/challenge validation.
- Use `CouiOverlayLifetime` and `rememberCouiPullRefresh` for their existing lifecycle and gesture contracts. Keep test components and injected data out of standard packages.

## Build and verification

Read [build and configuration](docs/构建与配置.md) for local and CI commands and variable names. Secrets come from the environment or ignored local configuration; never commit credentials, signing material, account identifiers, VINs, locations, or private captures. Keep the existing Android signing identity.

Run checks relevant to changed behavior, using the matching scripts in `test/` and `tools/`, plus platform builds when build inputs change. Report the exact successful checks and what remains unverified. A static check or synthetic fixture is not device, account, vehicle, or vendor acceptance. Keep Chinese and English user resources consistent.

## Delivery

The version source is `app-shell/gradle.properties`. Ordinary source or documentation work does not increase it. Four GitHub workflows provide Android/iOS automatic CI prereleases on relevant main-branch pushes and manual regular releases. Each platform shares one build implementation. All assets stay in this repository; these workflows do not update the separate stable distribution channel. Stable Android publication uses the existing version reservation and release tools and needs explicit authorization. Do not change other applications' release assets.

Before finishing, inspect the diff, verify no secret or unintended generated output is staged, and summarize validation limits. Commit, push, and publication follow the current user's authorization.
