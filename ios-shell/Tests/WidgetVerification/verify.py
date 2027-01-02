"""Create an isolated Xcode project and verify XCTest evidence (stdlib only)."""
import json
import plistlib
import re
import shutil
import struct
import sys
import tempfile
from pathlib import Path

HERE = Path(__file__).resolve().parent
IOS = HERE.parents[1]
NAME = "WidgetVerification"
PROBE = "WidgetChannelProbeTests/testIntentionalFailure"
MODEL_CASES = {
    "testUnknownIsNotZeroOrFalse",
    "testWidgetReloadDetectsLateFieldsWithoutClockOnlyChanges",
    "testOwnerEpochAndAccountIsolation",
    "testTTLAndFutureSourcesRejected",
    "testWrapperTimestampCannotRefreshCoreMeasurement",
    "testWidgetTodayMileageEndsAtBeijingMidnightBeforeSampleExpiry",
    "testWidgetCoreReadingsExpireIndependentlyAtDisplayDeadline",
    "testSettingsRejectDuplicatesAndRestoreLegacyHiddenSlots",
    "testSettingsCodableRoundTripPreservesEveryField",
    "testLegacySharedStatsListFillsTheMediumSlots",
    "testLegacyDesignPreservesSettingsWithoutRetiredDistances",
    "testOldStatisticsCannotExpireFreshSOCOrReviveOldSOC",
    "testVehicleActivityChangesDisplayWithoutSwitchingFamilies",
    "testLegacyActivityDecodesWithoutDisplayKind",
    "testChargeReceiptRequiresFreshContinuousStop",
    "testInPlaceReceiptDoesNotRestartOrCrossOwners",
    "testGaugeDeadlineAndSegmentBounds",
    "testCredentialTimeAndMaterialIsolation",
    "testIsolatedGroupNeverProbesLegacyContainer",
}
WIDGET_CASES = {
    "testFixedReadingsStayRequiredWithoutSettings",
    "testPartialGroupsWaitForFullFetchButDoNotLoseCoverage",
    "testLocalSelectionUsesWidgetClockAndLateReadings",
    "testAccountRedactionDoesNotRenewCachedCore",
    "testMissingSmallMetricOverridesFreshCoreAndRespectsCooldown",
    "testAccountDemandRequiresMatchingExplicitProjection",
    "testManualRefreshCannotBypassRateOrAuthorizationLimits",
    "testLegacySettingsDoNotOpenLockScreen",
    "testLegacyLayoutsYieldToIndependentSwitches",
    "testIndependentSmallSlotsSurviveEncoding",
    "testUnconfiguredChargingGroupInheritsEachDailyChoice",
    "testExpiredCoreDoesNotChooseChargingSlotsOrSupplyNumbers",
    "testDesktopRangeIsFixedOnlyOnSmallAndSelectableOnLargerFamilies",
    "testMediumFixedVoltageAndDurationFormatting",
    "testDesktopMatrix",
}
REQUIRED = {"SystemSurfaceModelTests/" + case for case in MODEL_CASES} | {
    "WidgetVerificationTests/" + case for case in WIDGET_CASES
}


def require(value, description):
    if not value:
        raise SystemExit("WidgetVerification: " + description)


def project(out):
    # Never edit the app project or import its local signing, bridging or Kotlin build settings.
    directory = out / (NAME + ".xcodeproj")
    schemes = directory / "xcshareddata/xcschemes"
    schemes.mkdir(parents=True)
    objects = {}
    sources = []
    products = []

    def add(isa, **values):
        key = f"{len(objects) + 1:024X}"
        objects[key] = dict(isa=isa, **values)
        return key

    def config(**settings):
        debug = add("XCBuildConfiguration", name="Debug", buildSettings=settings)
        return add("XCConfigurationList", buildConfigurations=[debug], defaultConfigurationName="Debug",
                   defaultConfigurationIsVisible="0")

    def product(name, kind):
        ref = add("PBXFileReference", path=name, explicitFileType=kind, sourceTree="BUILT_PRODUCTS_DIR")
        products.append(ref)
        return ref

    def phase(files, kind="PBXSourcesBuildPhase"):
        return add(kind, files=[add("PBXBuildFile", fileRef=f) for f in files],
                   buildActionMask="2147483647", runOnlyForDeploymentPostprocessing="0")

    def swift(paths):
        refs = [add("PBXFileReference", path=str(p.resolve(strict=True)),
                    lastKnownFileType="sourcecode.swift", sourceTree="<absolute>") for p in paths]
        sources.extend(refs)
        return phase(refs)

    shared = "ZeehoSystemShared"
    framework = product(shared + ".framework", "wrapper.framework")
    test_bundle = product(NAME + ".xctest", "wrapper.cfbundle")
    library = add("PBXNativeTarget", name=shared, productName=shared, productReference=framework,
                  productType="com.apple.product-type.framework", buildRules=[], dependencies=[],
                  buildPhases=[swift(sorted((IOS / "Shared").glob("*.swift")))],
                  buildConfigurationList=config(PRODUCT_BUNDLE_IDENTIFIER="synthetic.widget.shared",
                      MACH_O_TYPE="staticlib", ENABLE_TESTABILITY="YES", DEFINES_MODULE="YES", APPLICATION_EXTENSION_API_ONLY="YES",
                      CODE_SIGNING_ALLOWED="NO"))
    root = add("PBXProject", compatibilityVersion="Xcode 14.0", developmentRegion="en",
               knownRegions=["en", "Base"], projectDirPath="", projectRoot="",
               buildConfigurationList=config(SDKROOT="iphoneos", SUPPORTED_PLATFORMS="iphonesimulator",
                   ARCHS="arm64", IPHONEOS_DEPLOYMENT_TARGET="17.0", TARGETED_DEVICE_FAMILY="1,2",
                   PRODUCT_NAME="$(TARGET_NAME)", SKIP_INSTALL="YES", GENERATE_INFOPLIST_FILE="YES",
                   CLANG_ENABLE_MODULES="YES", SWIFT_VERSION="5.0", SWIFT_OPTIMIZATION_LEVEL="-Onone"))
    proxy = add("PBXContainerItemProxy", containerPortal=root, proxyType="1",
                remoteGlobalIDString=library, remoteInfo=shared)
    tests = [HERE.parent / "SystemSurfaceModelTests.swift", HERE / "WidgetVerificationTests.swift"]
    target = add("PBXNativeTarget", name=NAME, productName=NAME, productReference=test_bundle,
                 productType="com.apple.product-type.bundle.unit-test", buildRules=[],
                 dependencies=[add("PBXTargetDependency", target=library, targetProxy=proxy)],
                 buildPhases=[swift(sorted((IOS / "Widgets").glob("*.swift")) + tests),
                              phase([framework], "PBXFrameworksBuildPhase")],
                 buildConfigurationList=config(PRODUCT_BUNDLE_IDENTIFIER="synthetic.widget.tests",
                     SWIFT_ACTIVE_COMPILATION_CONDITIONS="DEBUG WIDGET_EXTENSION WIDGET_VERIFICATION",
                     ENABLE_APP_INTENTS_METADATA_GENERATION="NO",
                     FRAMEWORK_SEARCH_PATHS=["$(inherited)", "$(BUILT_PRODUCTS_DIR)"]))
    group = add("PBXGroup", name="Products", sourceTree="<group>", children=products)
    objects[root].update(targets=[library, target], productRefGroup=group,
                         mainGroup=add("PBXGroup", sourceTree="<group>", children=sources + [group]))
    with (directory / "project.pbxproj").open("wb") as file:
        plistlib.dump(dict(archiveVersion="1", classes={}, objectVersion="56", objects=objects, rootObject=root), file)
    scheme = (HERE / "WidgetVerification.xcscheme").read_text().replace("TEST_TARGET_ID", target)
    (schemes / "WidgetVerification.xcscheme").write_text(scheme)


def check_cases(data, probe=False):
    expected = {PROBE} if probe else REQUIRED
    seen = set()

    def visit(node):
        if node["nodeType"] == "Test Case":
            name = node["nodeIdentifier"].removesuffix("()")
            require(name not in seen, f"duplicate test {name}")
            require(node.get("result") == ("Failed" if probe else "Passed"), f"unexpected result: {name}")
            seen.add(name)
        for child in node.get("children", []):
            visit(child)

    for node in data["testNodes"]:
        visit(node)
    require(seen == expected, f"missing or unexpected tests: {sorted(expected ^ seen)}")
    if probe:
        require("WidgetVerification negative control" in json.dumps(data), "not the deliberate assertion")


def collect(out):
    attachments = out / "attachments"
    manifest = json.loads((attachments / "manifest.json").read_text())
    codes = {f"V{i:02}" for i in range(1, 41)}
    images = {}
    for test in manifest:
        if "testDesktopMatrix" not in test["testIdentifier"]:
            continue
        for item in test["attachments"]:
            match = re.match(r"(V[0-9]{2})(?![0-9])", item["suggestedHumanReadableName"])
            if not match:
                continue
            code = match[1]
            require(code in codes, f"unexpected attachment {code}")
            require(code not in images, f"duplicate attachment {code}")
            path = attachments / item["exportedFileName"]
            with path.open("rb") as png:
                head = png.read(24)
            require(head[:8] == bytes.fromhex("89504e470d0a1a0a") and head[12:16] == b"IHDR", f"invalid PNG {code}")
            number = int(code[1:])
            expected = (316, 316) if number <= 8 else (676, 316) if number <= 24 else (676, 708)
            require(struct.unpack(">II", head[16:]) == expected, f"wrong image dimensions: {code}")
            images[code] = path
    require(set(images) == codes, f"missing or unexpected attachments: {sorted(codes ^ images.keys())}")
    (out / "SwiftUI").mkdir()
    for code, path in images.items():
        shutil.copyfile(path, out / "SwiftUI" / (code + ".png"))


def self_test():
    from xml.etree import ElementTree
    with tempfile.TemporaryDirectory() as tmp:
        project(Path(tmp))
        directory = Path(tmp) / "WidgetVerification.xcodeproj"
        project_data = plistlib.loads((directory / "project.pbxproj").read_bytes())
        objects = project_data["objects"]
        scheme = ElementTree.parse(directory / "xcshareddata/xcschemes/WidgetVerification.xcscheme")
        test = scheme.find(".//TestableReference/BuildableReference")
        target = objects[test.attrib["BlueprintIdentifier"]]
        require(target["productType"] == "com.apple.product-type.bundle.unit-test", "invalid scheme")
        paths = {Path(obj["path"]) for obj in objects.values() if obj.get("lastKnownFileType") == "sourcecode.swift"}
        for path in [IOS / "Widgets/ZeehoWidgets.swift", HERE.parent / "SystemSurfaceModelTests.swift",
                     HERE / "WidgetVerificationTests.swift", IOS / "Shared/SystemWidgetSettings.swift"]:
            require(path in paths, f"missing source: {path}")
        methods = {m for p in paths if p.name.endswith("Tests.swift")
                   for m in re.findall(r"func (test[A-Z][A-Za-z0-9_]*)", p.read_text())}
        require(methods == MODEL_CASES | WIDGET_CASES | {PROBE.split("/")[1]}, "test source list changed")
    nodes = [dict(nodeType="Test Case", nodeIdentifier=name + "()", result="Passed") for name in REQUIRED]
    check_cases(dict(testNodes=[dict(nodeType="Test Plan", children=nodes)]))
    for invalid in ([], nodes[1:], nodes + nodes[:1], [dict(nodes[0], result="Skipped")] + nodes[1:]):
        try:
            check_cases(dict(testNodes=invalid))
        except SystemExit:
            continue
        raise SystemExit("invalid test results accepted")
    print(f"PASS: isolated project, {len(REQUIRED)} required names, empty/missing/duplicate/skipped rejection. Synthetic only; no XCTest run.")


if __name__ == "__main__":
    if sys.argv[1] == "--self-test":
        self_test()
        sys.exit()
    output = Path(sys.argv[2])
    if sys.argv[1] == "project":
        project(output)
        sys.exit()
    if sys.argv[1] == "probe":
        check_cases(json.loads((output / "probe.json").read_text()), probe=True)
        sys.exit()
    summary = json.loads((output / "summary.json").read_text())
    require(summary["totalTestCount"] == summary["passedTests"] == len(REQUIRED) and summary["skippedTests"] == 0,
            "unexpected run total, skip or failure in xcresult summary")
    check_cases(json.loads((output / "tests.json").read_text()))
    collect(output)
    print(f"PASS: {len(REQUIRED)} XCTest methods and 40 SwiftUI attachments; pending human visual and device review.")
