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

import com.intellij.execution.RunManager;
import com.intellij.execution.RunnerAndConfigurationSettings;
import com.intellij.openapi.components.*;
import com.intellij.openapi.project.Project;
import com.intellij.util.containers.HashMap;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Created by benwu on 4/10/15.
 */
@State(
  name = "CloudDebugProcessStateSerializer",
  storages = {
    @Storage(file = StoragePathMacros.WORKSPACE_FILE)
  }
)
public class CloudDebugProcessStateSerializer implements PersistentStateComponent<CloudDebugProcessStateSerializer.ProjectState> {
  private Project myProject;
  private Map<String, CloudDebugProcessState> myStateMap = new HashMap<String, CloudDebugProcessState>();

  public CloudDebugProcessStateSerializer(@NotNull Project project) {
    myProject = project;
  }

  @Nullable
  @Override
  public CloudDebugProcessStateSerializer.ProjectState getState() {
    ProjectState projectState = new ProjectState();
    RunManager manager = RunManager.getInstance(myProject);
    for (RunnerAndConfigurationSettings config : manager.getAllSettings()) {
      if (config.getConfiguration() == null) {
        continue;
      }

      if (config.getConfiguration() instanceof CloudDebugRunConfiguration) {
        final CloudDebugRunConfiguration cloudConfig = (CloudDebugRunConfiguration)config.getConfiguration();
        if (cloudConfig.isShowNotifications()) {
          final CloudDebugProcessState state = cloudConfig.getProcessState();
          if (state != null) {
            projectState.CONFIG_STATES.add(new RunConfigState(cloudConfig.getName(), state));
          }
        }
      }
    }

    return projectState;
  }

  @Override
  public void loadState(CloudDebugProcessStateSerializer.ProjectState state) {
    if (state.CONFIG_STATES != null) {
      for(RunConfigState configState : state.CONFIG_STATES) {
        myStateMap.put(configState.myConfigName, configState.myState);
      }
    }
  }

  public CloudDebugProcessState getState(String runConfig, String projectName) {
    CloudDebugProcessState state = myStateMap.get(runConfig);
    if (state != null && state.getProjectName() != null && state.getProjectName().equals(projectName)) {
      state.initialize(myProject);
      return state;
    }
    return null;
  }

  public static CloudDebugProcessStateSerializer getInstance(Project project) {
    return ServiceManager.getService(project, CloudDebugProcessStateSerializer.class);
  }

  public static class ProjectState {
    public List<RunConfigState> CONFIG_STATES = new ArrayList<RunConfigState>();

    public ProjectState() {
    }
  }

  public static class RunConfigState {
    public String myConfigName;
    public CloudDebugProcessState myState;

    public RunConfigState() {
    }

    public RunConfigState(String configName, CloudDebugProcessState state) {
      myConfigName = configName;
      myState = state;
    }
  }
}
