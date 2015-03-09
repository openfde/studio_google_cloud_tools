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
package com.google.gct.idea.debugger;

import com.intellij.execution.ExecutionException;
import com.intellij.execution.Executor;
import com.intellij.execution.configurations.*;
import com.intellij.execution.process.ProcessHandler;
import com.intellij.execution.runners.ExecutionEnvironment;
import com.intellij.execution.runners.RunConfigurationWithSuppressedDefaultRunAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.options.SettingsEditor;
import com.intellij.openapi.project.Project;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * Created by benwu on 2/9/15.
 */
public class CloudDebugRunConfiguration extends LocatableConfigurationBase
  implements ModuleRunConfiguration, RunConfigurationWithSuppressedDefaultDebugAction, RunConfigurationWithSuppressedDefaultRunAction, RemoteRunProfile {
  private static final String NAME = "Cloud Debug Configuration";

  protected CloudDebugRunConfiguration(Project project, @NotNull ConfigurationFactory factory) {
    super(project, factory, NAME);
  }

  @NotNull
  @Override
  public SettingsEditor<? extends RunConfiguration> getConfigurationEditor() {
    return new CloudDebugSettingsEditor();
  }

  @NotNull
  @Override
  public Module[] getModules() {
    return new Module[0];
  }

  @Nullable
  @Override
  public RunProfileState getState(@NotNull Executor executor, @NotNull ExecutionEnvironment environment) throws ExecutionException {
    return new CloudRunProfileState(getProject());
  }

  @Override
  public void createAdditionalTabComponents(AdditionalTabComponentManager manager, ProcessHandler startedProcess) {
    if (startedProcess instanceof  CloudDebugProcessHandler) {
      CloudDebugTimeline timeline = new CloudDebugTimeline((CloudDebugProcessHandler)startedProcess);
      manager.addAdditionalTabComponent(timeline, timeline.getTabTitle());
    }
  }
}
