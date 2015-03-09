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
import com.intellij.execution.configurations.RunProfile;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.project.ProjectManager;
import com.intellij.xdebugger.XDebugSession;
import com.intellij.xdebugger.XDebuggerManager;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Polls all states on all configurations that are not currently actively being debugged.
 */
public class CloudDebugStateGlobalPoller extends CloudDebugStatePollingController {

  @Override
  protected List<CloudDebugProcessState> getStates() {
    List<CloudDebugProcessState> states = new ArrayList<CloudDebugProcessState>();

    for (Project project : ProjectManager.getInstance().getOpenProjects()) {
      Set<RunProfile> debuggingProfiles = new HashSet<RunProfile>();
      XDebuggerManager debugManager = XDebuggerManager.getInstance(project);
      for (XDebugSession session : debugManager.getDebugSessions()) {
        if (!session.isStopped() && session.getRunProfile() != null) {
          debuggingProfiles.add(session.getRunProfile());
        }
      }

      RunManager manager = RunManager.getInstance(project);
      for (final RunnerAndConfigurationSettings config : manager.getAllSettings()) {
        if (config.getConfiguration() == null || debuggingProfiles.contains(config.getConfiguration())) {
          continue;
        }

        if (config.getConfiguration() instanceof CloudDebugRunConfiguration) {
          final CloudDebugRunConfiguration cloudConfig = (CloudDebugRunConfiguration)config.getConfiguration();
          if (cloudConfig.isShowNotifications()) {
            CloudDebugProcessState state = cloudConfig.getProcessState();
            if (state != null) {
              states.add(state);
            }
          }
        }
      }
    }
    return states;
  }
}
