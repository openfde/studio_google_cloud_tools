load("//tools/base/bazel:bazel.bzl", "iml_module")

# managed by go/iml_to_build
iml_module(
    name = "google-cloud-tools-as",
    # do not sort: must match IML order
    srcs = ["src"],
    iml_files = ["google-cloud-tools-as.iml"],
    lint_baseline = "lint_baseline.xml",
    resources = ["resources"],
    tags = ["manual"],
    test_class = "com.google.gct.idea.GctTestSuite",
    # keep sorted
    test_data = [
        "//prebuilts/studio/sdk:platforms/latest",
    ],
    test_srcs = ["testSrc"],
    visibility = ["//visibility:public"],
    # do not sort: must match IML order
    deps = [
        "@intellij//:intellij-sdk",
        "//prebuilts/studio/intellij-sdk:com.intellij.java",
        "//prebuilts/studio/intellij-sdk:com.intellij.gradle",
        "//tools/adt/idea/android:intellij.android.core",
        "//tools/adt/idea/.idea/libraries:junit4[test]",
        "//tools/adt/idea/android-test-framework:intellij.android.testFramework[test]",
        "//tools/adt/idea/.idea/libraries:mockito[test]",
        "//tools/studio/google/cloud/tools/android-studio-plugin/lib:gradle-appengine-builder-model-0.1.0",
        "//tools/studio/google/cloud/tools/google-login-plugin:google-login-as",
        "//tools/adt/idea/observable:intellij.android.observable",
        "//tools/adt/idea/adt-ui:intellij.android.adt.ui",
        "//tools/adt/idea/wizard:intellij.android.wizard",
        "//tools/adt/idea/wizard-model:intellij.android.wizard.model",
        "//tools/adt/idea/observable-ui:intellij.android.observable.ui",
        "//tools/adt/idea/.idea/libraries:studio-analytics-proto",
        "//tools/analytics-library/tracker:analytics-tracker",
        "//prebuilts/studio/intellij-sdk:org.jetbrains.kotlin",
        "//prebuilts/studio/intellij-sdk:org.intellij.groovy",
        "//prebuilts/studio/intellij-sdk:Git4Idea",
        "//tools/adt/idea/project-system-gradle:intellij.android.projectSystem.gradle",
        "//tools/adt/idea/.idea/libraries:google-api-client",
        "//tools/adt/idea/.idea/libraries:cloudresourcemanager",
        "//tools/adt/idea/adt-testutils:intellij.android.adt.testutils[test]",
        "//tools/base/testutils:studio.android.sdktools.testutils[test]",
        "//tools/analytics-library/testing:android.sdktools.analytics-testing[test]",
        "//tools/adt/idea/.idea/libraries:truth[test]",
        "//tools/studio/google/cloud/tools/android-studio-plugin/lib:google-api-services-appengine",
        "//prebuilts/tools/common/m2:google-api-services-sourcerepo",
        "//tools/adt/idea/android-common:intellij.android.common",
        "//tools/base/flags:studio.android.sdktools.flags",
        "//prebuilts/studio/intellij-sdk:intellij.platform.vcs.impl",
        "//prebuilts/studio/intellij-sdk:intellij.platform.vcs.dvcs.impl",
    ],
)
