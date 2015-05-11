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
package com.google.gct.idea.appengine.deploy;

import com.android.tools.idea.gradle.run.MakeBeforeRunTask;
import com.google.gct.idea.debugger.CloudDebugRunConfiguration;
import com.intellij.execution.BeforeRunTaskProvider;
import com.intellij.execution.configurations.RunConfiguration;
import com.intellij.execution.runners.ExecutionEnvironment;
import com.intellij.openapi.actionSystem.DataContext;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.util.Key;
import com.intellij.openapi.util.Ref;
import icons.GoogleCloudToolsIcons;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.*;
import java.lang.reflect.InvocationTargetException;

/**
 * Displays the deploy dialog and deploys before continuing with run.
 */
public class DeployBeforeRunTaskProvider extends BeforeRunTaskProvider<DeployBeforeRunTask> {
  @NotNull public static final Key<DeployBeforeRunTask> ID = Key.create("Google.AppEngine.DeployTask");
  private static final String TASK_NAME = "AppEngine Deploy";

  @Override
  public Key<DeployBeforeRunTask> getId() {
    return ID;
  }

  @Override
  public String getName() {
    return TASK_NAME;
  }

  @Override
  public String getDescription(DeployBeforeRunTask task) {
    return "Deploy to Google AppEngine";
  }

  @Override
  public boolean isConfigurable() {
    return false;
  }

  @Nullable
  @Override
  public Icon getTaskIcon(DeployBeforeRunTask task) {
    return GoogleCloudToolsIcons.APP_ENGINE;
  }

  @Nullable
  @Override
  public DeployBeforeRunTask createTask(RunConfiguration runConfiguration) {
    return new DeployBeforeRunTask();
  }

  @Override
  public boolean configureTask(RunConfiguration runConfiguration, DeployBeforeRunTask task) {
    return false;
  }

  @Override
  public boolean canExecuteTask(RunConfiguration configuration, DeployBeforeRunTask task) {
    return configuration instanceof CloudDebugRunConfiguration;
  }

  @Override
  public boolean executeTask(DataContext context, RunConfiguration configuration,
                             final ExecutionEnvironment env, DeployBeforeRunTask task) {
    final Ref<AppEngineUpdater> appEngineUpdaterRef = new Ref<AppEngineUpdater>();

    try {
      SwingUtilities.invokeAndWait(new Runnable() {
        @Override
        public void run() {
          appEngineUpdaterRef.set(AppEngineUpdateDialog.show(env.getProject(), null));
        }
      });
    }
    catch (InterruptedException e) {
      return false;
    }
    catch (InvocationTargetException e) {
      return false;
    }
    return !appEngineUpdaterRef.isNull();
  }
}
