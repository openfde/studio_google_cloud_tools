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
package com.google.gct.idea.appengine.gradle.notification;

import com.android.tools.idea.gradle.invoker.GradleInvoker;
import com.android.tools.idea.gradle.parser.GradleBuildFile;
import com.android.tools.idea.gradle.util.GradleUtil;
import com.android.tools.idea.gradle.util.Projects;
import com.android.tools.idea.templates.TemplateUtils;
import com.google.gct.idea.appengine.gradle.facet.AppEngineConfigurationProperties;
import com.google.gct.idea.appengine.gradle.facet.AppEngineGradleFacet;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.fileEditor.FileEditor;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.module.ModuleManager;
import com.intellij.openapi.module.ModuleUtil;
import com.intellij.openapi.module.ModuleUtilCore;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Key;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.ui.EditorNotificationPanel;
import com.intellij.ui.EditorNotifications;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.util.Collections;

public class AppEngineStatusNotificationProvider extends EditorNotifications.Provider<EditorNotificationPanel> {
  private static final Key<EditorNotificationPanel> KEY = Key.create("appengine.sdk.status");

  @NotNull private final Project myProject;

  public AppEngineStatusNotificationProvider(@NotNull Project project) {
    myProject = project;
  }

  @NotNull
  @Override
  public Key<EditorNotificationPanel> getKey() {
    return KEY;
  }

  @Nullable
  @Override
  public EditorNotificationPanel createNotificationPanel(@NotNull VirtualFile file, @NotNull FileEditor fileEditor) {
    if (!Projects.isBuildWithGradle(myProject)) {
      return null;
    }
    Module module = ModuleUtilCore.findModuleForFile(file, myProject);
    if (module == null) {
      return null;
    }
    AppEngineGradleFacet facet = AppEngineGradleFacet.getInstance(module);
    if(facet != null) {
      AppEngineConfigurationProperties state = facet.getConfiguration().getState();
      if (state != null && !(new File(state.APPENGINE_SDKROOT).exists())) {
        System.out.println("hello");
        return new DownloadSdkNotification(module);
      }
    }
    return null;
  }

  public class DownloadSdkNotification extends EditorNotificationPanel {

    DownloadSdkNotification(@NotNull Module module) {
      setText("A valid App Engine SDK was not found for module :" + module.getName() + ".");

      createActionLabel("Install using Gradle", new Runnable() {
        @Override
        public void run() {
          GradleInvoker.getInstance(myProject).executeTasks(Collections.singletonList("appengineDownloadSdk"));
        }
      });

      final VirtualFile buildFile = GradleUtil.getGradleBuildFile(module);
      if (buildFile != null && buildFile.exists()) {
        createActionLabel("Open build.gradle", new Runnable() {
          @Override
          public void run() {
            FileEditorManager.getInstance(myProject).openFile(buildFile, true);
          }
        });
      }
    }
  }
}
