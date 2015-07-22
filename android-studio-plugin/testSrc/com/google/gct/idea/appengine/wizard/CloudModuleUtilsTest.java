/*
 * Copyright (C) 2015 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.google.gct.idea.appengine.wizard;

import com.android.tools.idea.gradle.parser.BuildFileKey;
import com.android.tools.idea.gradle.parser.BuildFileStatement;
import com.android.tools.idea.gradle.parser.Dependency;
import com.android.tools.idea.gradle.parser.GradleBuildFile;
import com.android.tools.idea.gradle.project.GradleProjectImporter;
import com.android.tools.idea.gradle.project.GradleSyncListener;
import com.android.tools.idea.templates.AndroidGradleTestCase;
import com.google.common.base.Predicate;
import com.google.common.collect.Iterables;
import com.google.gct.idea.appengine.run.AppEngineRunConfiguration;
import com.intellij.execution.RunManagerEx;
import com.intellij.execution.configurations.RunConfiguration;
import com.intellij.openapi.application.ex.PathManagerEx;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.module.ModuleManager;
import com.intellij.openapi.options.ConfigurationException;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.io.FileUtil;
import org.jetbrains.android.dom.manifest.Manifest;
import org.jetbrains.android.dom.manifest.Permission;
import org.jetbrains.android.dom.manifest.UsesPermission;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.io.IOException;

/**
 * Tests for new Cloud Module rendering.
 * Try to add each of the 3 cloud backend modules to an existing Android
 * project and checks if the server and client parts were generated correctly.
 */
public class CloudModuleUtilsTest extends AndroidGradleTestCase {

  private String getTestRepoPath() {
    String homePath = PathManagerEx.getHomePath(getClass());
    String homePathParent = homePath.substring(0, homePath.lastIndexOf('/'));
    return homePathParent + FileUtil.toSystemDependentName("/studio/google/cloud/tools/android-studio-plugin/testData/repository");
  }

  private Project myProject;

  private static final String MODULE_NAME = "testBackend";
  private static final String MODULE_PKG = "com.backend.testing";
  // this is the internal representation of the android-endpoints configuration dependency
  private static final String GRADLE_MODULE_DEPENDENCY = "{path=:" + MODULE_NAME + ", configuration=android-endpoints}";
  private static final String GRADLE_PLAY_DEPENDENCY = "com.google.android.gms:play-services:3.1.+";

  @Override
  public void setUp() throws Exception {
    super.setUp();

    loadProject("projects/projectWithAppandLib");
    myProject = myFixture.getProject();
  }

  @Override
  public void tearDown() throws Exception {
    super.tearDown();
  }

  protected void createAndSyncTemplate(String templateName) throws IOException, ConfigurationException {
    WriteCommandAction.runWriteCommandAction(myProject, new Runnable() {
      @Override
      public void run() {
        GradleBuildFile buildFile = GradleBuildFile.get(ModuleManager.getInstance(myProject).findModuleByName(myProject.getBaseDir().getName()));
        // remove jcenter, we want to force the test to resolve from our testRepo
        buildFile.setValue(BuildFileKey.ALLPROJECTS_LIBRARY_REPOSITORY,
                           "{\n" +
                           "    maven {\n" +
                           "      url '" + getTestRepoPath() + "'\n" +
                           "    }\n" +
                           "}\n");
      }
    });
    CloudTemplateUtils.TemplateInfo template = CloudTemplateUtils.getTemplate(templateName);
    CloudModuleUtils.createModule(myProject, template.getFile(), MODULE_NAME, MODULE_PKG, myAndroidFacet.getModule().getName());

    GradleSyncListener listener = new GradleSyncListener.Adapter() {
      @Override
      public void syncFailed(@NotNull Project project, @NotNull final String errorMessage) {
        fail(errorMessage);
      }
    };

    GradleProjectImporter.getInstance().importProject(myProject.getName(), new File(myProject.getBasePath()), false, listener, myProject,
                                                      null);
  }

  protected void assertRunConfigExists() {
    Module appengineModule = ModuleManager.getInstance(myProject).findModuleByName(MODULE_NAME);
    assertNotNull(appengineModule);
    final RunManagerEx runManager = RunManagerEx.getInstanceEx(myProject);
    AppEngineRunConfiguration foundRunConfig = null;
    for (RunConfiguration configuration : runManager.getAllConfigurationsList()) {
      if (configuration.getName().equals(appengineModule.getName())) {
        foundRunConfig = (AppEngineRunConfiguration) configuration;
        break;
      }
    }
    assertNotNull(foundRunConfig);
  }

  protected void assertDependencyExists(final String dependencyString) {
    GradleBuildFile buildFile = GradleBuildFile.get(myAndroidFacet.getModule());
    assertNotNull(buildFile);
    assertNotNull(Iterables.find(buildFile.getDependencies(), new Predicate<BuildFileStatement>() {
      @Override
      public boolean apply(@Nullable BuildFileStatement dependency) {
        return dependencyString.equals(((Dependency)dependency).getValueAsString());
      }
    }, null));
  }

  protected void assertManifestUsesPermission(final String permission) {
    Manifest manifest = myAndroidFacet.getManifest();
    assertNotNull(manifest);
    for (UsesPermission usedPermission : manifest.getUsesPermissions()) {
      if (usedPermission.getName().toString().equals(permission)) {
        return;
      }
    }
    fail("Did not find uses-permission : " + permission);
  }

  protected void assertManifestHasPermission(final String permission) {
    Manifest manifest = myAndroidFacet.getManifest();
    assertNotNull(manifest);
    for (Permission customPermission : manifest.getPermissions()) {
      if (customPermission.getName().toString().equals(permission)) {
        return;
      }
    }
    fail("Did not find permission : " + permission);
  }

  public void testAddServletModule() throws IOException, ConfigurationException {
    createAndSyncTemplate(CloudTemplateUtils.HELLO_WORLD);

    assertRunConfigExists();
    assertManifestUsesPermission("android.permission.INTERNET");
  }

  public void testAddEndpointsModule() throws IOException, ConfigurationException {
    createAndSyncTemplate(CloudTemplateUtils.HELLO_ENDPOINTS);

    assertRunConfigExists();
    assertDependencyExists(GRADLE_MODULE_DEPENDENCY);
    assertManifestUsesPermission("android.permission.INTERNET");
  }

  public void testAddGcmModule() throws IOException, ConfigurationException {
    createAndSyncTemplate(CloudTemplateUtils.GCM_ENDPOINTS);

    assertRunConfigExists();

    assertDependencyExists(GRADLE_PLAY_DEPENDENCY);
    assertDependencyExists(GRADLE_MODULE_DEPENDENCY);

    assertManifestUsesPermission("android.permission.INTERNET");
    assertManifestUsesPermission("android.permission.GET_ACCOUNTS");
    assertManifestUsesPermission("android.permission.WAKE_LOCK");
    assertManifestUsesPermission("com.google.android.c2dm.permission.RECEIVE");

    Manifest manifest = myAndroidFacet.getManifest();
    String clientPkg = manifest.getPackage().toString();
    assertManifestUsesPermission(clientPkg + ".permission.C2D_MESSAGE");
    assertManifestHasPermission(clientPkg + ".permission.C2D_MESSAGE");
  }
}
